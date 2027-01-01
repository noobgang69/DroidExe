package com.droidexe.app.core

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.droidexe.app.model.ComponentCategory
import com.droidexe.app.model.InstalledComponent
import com.droidexe.app.model.UpstreamRelease
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

class ComponentManager(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val baseDir = File(context.filesDir, "droidexe/components").apply { mkdirs() }
    private val registryFile = File(context.filesDir, "droidexe/components_registry.json")

    private val _components = MutableStateFlow<List<InstalledComponent>>(loadRegistry())
    val components: StateFlow<List<InstalledComponent>> = _components.asStateFlow()

    private val _busyProgress = MutableStateFlow<Pair<String, Float>?>(null)
    val busyProgress: StateFlow<Pair<String, Float>?> = _busyProgress.asStateFlow()

    private val upstreamRepos = listOf(
        "K11MCH1/AdrenoToolsDrivers" to ComponentCategory.TURNIP_ICD,
        "doitsujin/dxvk" to ComponentCategory.DXVK,
        "HansKristian-Work/vkd3d-proton" to ComponentCategory.VKD3D,
        "ptitSeb/box64" to ComponentCategory.WINE_EXTRAS
    )

    fun getActiveComponent(category: ComponentCategory): InstalledComponent? =
        _components.value.firstOrNull { it.category == category && it.isActive }
            ?: _components.value.firstOrNull { it.category == category }

    fun setActiveComponent(componentId: String) {
        val current = _components.value
        val target = current.firstOrNull { it.id == componentId } ?: return
        val updated = current.map { item ->
            if (item.category == target.category) item.copy(isActive = item.id == componentId) else item
        }
        saveRegistry(updated)
    }

    fun deleteComponent(componentId: String) {
        val current = _components.value
        val target = current.firstOrNull { it.id == componentId } ?: return
        File(target.installPath).deleteRecursively()
        saveRegistry(current.filterNot { it.id == componentId })
    }

    /**
     * Extracts pre-built core runtimes packaged inside APK assets/runtimes/.
     * Safe to call repeatedly — skips already-installed IDs.
     */
    suspend fun ensureBundledRuntimesExtracted() = withContext(Dispatchers.IO) {
        val manifestText = runCatching {
            context.assets.open("runtimes/manifest.json").bufferedReader().use { it.readText() }
        }.getOrNull() ?: return@withContext

        val items = runCatching { json.parseToJsonElement(manifestText).jsonArray }.getOrNull() ?: return@withContext
        val existingIds = _components.value.map { it.id }.toSet()

        items.forEachIndexed { idx, element ->
            val obj = element.jsonObject
            val id = obj["id"]?.jsonPrimitive?.content ?: return@forEachIndexed
            if (id in existingIds) return@forEachIndexed

            val assetName = obj["file"]?.jsonPrimitive?.content ?: return@forEachIndexed
            val displayName = obj["name"]?.jsonPrimitive?.content ?: id
            val version = obj["version"]?.jsonPrimitive?.content ?: "bundled"
            val category = runCatching {
                ComponentCategory.valueOf(obj["category"]?.jsonPrimitive?.content ?: "WINE_EXTRAS")
            }.getOrDefault(ComponentCategory.WINE_EXTRAS)

            _busyProgress.value = "Extracting $displayName" to (idx.toFloat() / items.size.coerceAtLeast(1))

            val tempFile = File(context.cacheDir, "asset_$assetName")
            val extracted = runCatching {
                context.assets.open("runtimes/$assetName").use { input ->
                    FileOutputStream(tempFile).use { output -> input.copyTo(output) }
                }
                installArchiveOrBinary(
                    sourceFile = tempFile,
                    originalFileName = assetName,
                    displayName = displayName,
                    category = category,
                    version = version,
                    sourceLabel = "bundled",
                    customId = id
                )
            }
            tempFile.delete()
            extracted.onFailure { it.printStackTrace() }
        }
        _busyProgress.value = null
    }

    /**
     * Queries GitHub Releases API for latest upstream drivers and runtimes.
     */
    suspend fun fetchUpstreamReleases(): List<UpstreamRelease> = withContext(Dispatchers.IO) {
        val releases = mutableListOf<UpstreamRelease>()
        for ((repo, category) in upstreamRepos) {
            val req = Request.Builder()
                .url("https://api.github.com/repos/$repo/releases/latest")
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "DroidExe-Android/1.0")
                .build()

            runCatching {
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val body = resp.body?.string().orEmpty()
                    val obj = json.parseToJsonElement(body).jsonObject
                    val tag = obj["tag_name"]?.jsonPrimitive?.content ?: "latest"
                    val publishedAt = obj["published_at"]?.jsonPrimitive?.content ?: ""
                    val assets = obj["assets"]?.jsonArray ?: return@use
                    val match = assets.map { it.jsonObject }.firstOrNull { a ->
                        val n = a["name"]?.jsonPrimitive?.content?.lowercase(Locale.US).orEmpty()
                        n.endsWith(".zip") || n.endsWith(".tar.xz") || n.endsWith(".tar.gz") || n.endsWith(".wcp")
                    } ?: return@use
                    releases += UpstreamRelease(
                        repo = repo,
                        tagName = tag,
                        assetName = match["name"]!!.jsonPrimitive.content,
                        downloadUrl = match["browser_download_url"]!!.jsonPrimitive.content,
                        sizeBytes = match["size"]?.jsonPrimitive?.longOrNull ?: 0L,
                        category = category,
                        publishedAt = publishedAt
                    )
                }
            }
        }
        releases
    }

    /**
     * Downloads a GitHub release asset with live progress and installs it into the component store.
     */
    suspend fun downloadAndInstall(release: UpstreamRelease): Result<InstalledComponent> =
        withContext(Dispatchers.IO) {
            runCatching {
                val tempFile = File(context.cacheDir, "gh_${release.assetName}")
                val req = Request.Builder()
                    .url(release.downloadUrl)
                    .header("User-Agent", "DroidExe-Android/1.0")
                    .build()

                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code} downloading ${release.assetName}")
                    val total = resp.body?.contentLength()?.takeIf { it > 0 } ?: release.sizeBytes.coerceAtLeast(1L)
                    resp.body!!.byteStream().use { input ->
                        FileOutputStream(tempFile).use { output ->
                            val buf = ByteArray(16 * 1024)
                            var copied = 0L
                            var read: Int
                            while (input.read(buf).also { read = it } != -1) {
                                output.write(buf, 0, read)
                                copied += read
                                _busyProgress.value = "Downloading ${release.assetName}" to (copied.toFloat() / total)
                            }
                        }
                    }
                }
                val installed = installArchiveOrBinary(
                    sourceFile = tempFile,
                    originalFileName = release.assetName,
                    displayName = "${release.repo.substringAfter('/')} ${release.tagName}",
                    category = release.category,
                    version = release.tagName,
                    sourceLabel = "github"
                )
                tempFile.delete()
                _busyProgress.value = null
                installed
            }.onFailure { _busyProgress.value = null }
        }

    /**
     * Unrestricted local importer for .wcp, .tar.xz, .zip, or standalone .so drivers/runtimes.
     * Intentionally applies NO signature, developer-key, or allowlist restrictions.
     */
    suspend fun importLocalComponent(uri: Uri, categoryOverride: ComponentCategory? = null): Result<InstalledComponent> =
        withContext(Dispatchers.IO) {
            runCatching {
                val displayName = queryDisplayName(uri) ?: "custom_component_${System.currentTimeMillis()}"
                val tempFile = File(context.cacheDir, "import_${displayName.replace('/', '_')}")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(tempFile).use { output -> input.copyTo(output) }
                } ?: error("Cannot open selected URI")

                val inferredCategory = categoryOverride ?: inferCategoryFromName(displayName)
                _busyProgress.value = "Importing $displayName" to 0.5f

                val installed = installArchiveOrBinary(
                    sourceFile = tempFile,
                    originalFileName = displayName,
                    displayName = displayName.substringBeforeLast('.'),
                    category = inferredCategory,
                    version = "local-${System.currentTimeMillis() / 1000}",
                    sourceLabel = "local_import"
                )
                tempFile.delete()
                _busyProgress.value = null
                installed
            }.onFailure { _busyProgress.value = null }
        }

    private fun installArchiveOrBinary(
        sourceFile: File,
        originalFileName: String,
        displayName: String,
        category: ComponentCategory,
        version: String,
        sourceLabel: String,
        customId: String? = null
    ): InstalledComponent {
        val sha256 = computeSha256(sourceFile)
        val id = customId ?: "${category.name.lowercase(Locale.US)}_${sha256.take(10)}"
        val destDir = File(baseDir, id).apply {
            if (exists()) deleteRecursively()
            mkdirs()
        }

        val lower = originalFileName.lowercase(Locale.US)
        when {
            lower.endsWith(".tar.xz") || lower.endsWith(".wcp") && isXzStream(sourceFile) ->
                extractTarXz(sourceFile, destDir)
            lower.endsWith(".zip") || lower.endsWith(".wcp") ->
                extractZip(sourceFile, destDir)
            lower.endsWith(".so") -> {
                val outSo = File(destDir, originalFileName)
                sourceFile.copyTo(outSo, overwrite = true)
                NativeBridge.chmodExec(outSo.absolutePath)
                generateTurnipIcdJsonIfNeeded(destDir, outSo)
            }
            else -> {
                // Unknown extension: store directly without rejecting user's sideloaded file
                val rawOut = File(destDir, originalFileName)
                sourceFile.copyTo(rawOut, overwrite = true)
                NativeBridge.chmodExec(rawOut.absolutePath)
            }
        }

        // Auto-generate Vulkan ICD manifest if an extracted .so looks like Turnip/Freedreno
        destDir.walkTopDown().firstOrNull {
            it.isFile && it.name.contains("freedreno", ignoreCase = true) && it.extension == "so"
        }?.let { generateTurnipIcdJsonIfNeeded(destDir, it) }

        val shouldActivate = getActiveComponent(category) == null || sourceLabel == "local_import"
        val installed = InstalledComponent(
            id = id,
            name = displayName,
            category = category,
            version = version,
            installPath = destDir.absolutePath,
            source = sourceLabel,
            sizeBytes = sourceFile.length(),
            sha256 = sha256,
            isActive = shouldActivate
        )

        val nextList = _components.value.map {
            if (shouldActivate && it.category == category) it.copy(isActive = false) else it
        }.filterNot { it.id == id } + installed
        saveRegistry(nextList)
        return installed
    }

    private fun extractZip(zipFile: File, destDir: File) {
        val canonicalRoot = destDir.canonicalPath
        ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val outFile = File(destDir, entry.name)
                if (outFile.canonicalPath.startsWith(canonicalRoot + File.separator)) {
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { zis.copyTo(it) }
                        if (outFile.extension == "so" || outFile.parentFile?.name == "bin") {
                            NativeBridge.chmodExec(outFile.absolutePath)
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    private fun extractTarXz(archiveFile: File, destDir: File) {
        val canonicalRoot = destDir.canonicalPath
        TarArchiveInputStream(
            XZCompressorInputStream(BufferedInputStream(FileInputStream(archiveFile)))
        ).use { tis ->
            var entry = tis.nextTarEntry
            while (entry != null) {
                val outFile = File(destDir, entry.name)
                if (outFile.canonicalPath.startsWith(canonicalRoot + File.separator)) {
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else if (entry.isSymbolicLink && entry.linkName.isNotBlank()) {
                        outFile.parentFile?.mkdirs()
                        NativeBridge.createSymlink(entry.linkName, outFile.absolutePath)
                    } else {
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { tis.copyTo(it) }
                        if ((entry.mode and 0b001000000) != 0 || outFile.extension == "so") {
                            NativeBridge.chmodExec(outFile.absolutePath)
                        }
                    }
                }
                entry = tis.nextTarEntry
            }
        }
    }

    private fun generateTurnipIcdJsonIfNeeded(destDir: File, soFile: File) {
        val icdFile = File(destDir, "freedreno_icd.aarch64.json")
        if (icdFile.exists()) return
        icdFile.writeText(
            """
            {
              "file_format_version": "1.0.0",
              "ICD": {
                "library_path": "${soFile.absolutePath}",
                "api_version": "1.3.296"
              }
            }
            """.trimIndent()
        )
    }

    private fun isXzStream(file: File): Boolean = runCatching {
        FileInputStream(file).use { input ->
            val magic = ByteArray(6)
            input.read(magic) == 6 &&
                magic[0] == 0xFD.toByte() && magic[1] == '7'.code.toByte() &&
                magic[2] == 'z'.code.toByte() && magic[3] == 'X'.code.toByte() &&
                magic[4] == 'Z'.code.toByte() && magic[5] == 0x00.toByte()
        }
    }.getOrDefault(false)

    private fun inferCategoryFromName(name: String): ComponentCategory {
        val n = name.lowercase(Locale.US)
        return when {
            "turnip" in n || "freedreno" in n || "adreno" in n -> ComponentCategory.TURNIP_ICD
            "vkd3d" in n -> ComponentCategory.VKD3D
            "dxvk" in n -> ComponentCategory.DXVK
            "d8vk" in n || "ddraw" in n -> ComponentCategory.D8VK_DDRAW
            "zink" in n || "virgl" in n -> ComponentCategory.ZINK_VIRGL
            "py2" in n || "renpy7" in n -> ComponentCategory.RENPY_PY2
            "py3" in n || "renpy8" in n -> ComponentCategory.RENPY_PY3
            "rootfs" in n -> ComponentCategory.ROOTFS
            n.endsWith(".so") -> ComponentCategory.CUSTOM_SO
            else -> ComponentCategory.WINE_EXTRAS
        }
    }

    private fun computeSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        DigestInputStream(FileInputStream(file), md).use { dis ->
            val buf = ByteArray(16 * 1024)
            while (dis.read(buf) != -1) { /* digest stream */ }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    private fun loadRegistry(): List<InstalledComponent> {
        if (!registryFile.isFile) return emptyList()
        return runCatching {
            json.decodeFromString<List<InstalledComponent>>(registryFile.readText())
        }.getOrDefault(emptyList())
    }

    private fun saveRegistry(list: List<InstalledComponent>) {
        _components.value = list
        runCatching {
            registryFile.parentFile?.mkdirs()
            registryFile.writeText(json.encodeToString(list))
        }
    }
}
