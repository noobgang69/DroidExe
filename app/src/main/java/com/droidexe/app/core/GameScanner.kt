package com.droidexe.app.core

import android.content.Context
import com.droidexe.app.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale

class GameScanner(private val context: Context) {

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    /**
     * Scans a root directory containing one or more game/app folders, classifies each title,
     * auto-provisions missing directories and symlinks, and merges any existing profile.json.
     */
    suspend fun scanLibrary(searchRoots: List<File>): List<GameEntry> = withContext(Dispatchers.IO) {
        val discovered = mutableListOf<GameEntry>()
        val seenIds = mutableSetOf<String>()

        fun record(entry: GameEntry?) {
            if (entry != null && seenIds.add(entry.id)) discovered.add(entry)
        }

        for (root in searchRoots) {
            if (!root.exists() || !root.isDirectory) continue

            // Check if the root itself is a single game folder
            val rootEntry = classifyDirectory(root)
            if (rootEntry != null) {
                record(rootEntry)
                continue
            }

            // Otherwise scan direct child directories (depth 1..2)
            val children = root.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") } ?: emptyList()
            for (child in children) {
                val direct = classifyDirectory(child)
                if (direct != null) {
                    record(direct)
                    continue
                }
                val grandChildren = child.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") } ?: emptyList()
                for (grandChild in grandChildren) {
                    record(classifyDirectory(grandChild))
                }
            }
        }

        discovered.sortedBy { it.title.lowercase(Locale.US) }
    }

    /**
     * Classifies a single candidate directory using the exact Stage 1 priority:
     *   1) Unity (UnityPlayer.dll / GameAssembly.dll / *_Data/)
     *   2) Ren'Py (renpy/ folder plus game/ .rpyc or .rpy files)
     *   3) Win32 / Win64 .exe (PE header inspection)
     */
    fun classifyDirectory(dir: File): GameEntry? {
        if (!dir.isDirectory) return null
        val files: Array<File> = dir.listFiles() ?: emptyArray()
        if (files.isEmpty()) return null

        val lowerMap = files.associateBy { it.name.lowercase(Locale.US) }
        val exeCandidates = files
            .filter { it.isFile && it.extension.equals("exe", ignoreCase = true) }
            .filterNot { isInstallerOrCrashHelper(it.name) }

        // --- 1. Check Unity ---
        val unityDataDir = files.firstOrNull {
            it.isDirectory && it.name.endsWith("_Data", ignoreCase = true)
        }
        val hasUnityPlayer = lowerMap.containsKey("unityplayer.dll")
        val hasGameAssembly = lowerMap.containsKey("gameassembly.dll")
        if (hasUnityPlayer || hasGameAssembly || unityDataDir != null) {
            val mainExe = selectBestExecutable(exeCandidates, dir.name, unityDataDir)
            if (mainExe != null) {
                val pe = parsePeHeader(mainExe)
                val engine = if (hasGameAssembly) EngineType.UNITY_IL2CPP else EngineType.UNITY_MONO
                val baseEntry = buildEntry(
                    dir = dir,
                    entryExe = mainExe,
                    engine = engine,
                    peMetadata = pe
                )
                return mergeSavedProfile(baseEntry)
            }
        }

        // --- 2. Check Ren'Py ---
        val renpyDir = lowerMap["renpy"]?.takeIf { it.isDirectory }
        val gameDir = lowerMap["game"]?.takeIf { it.isDirectory }
        val hasRenpyScripts = gameDir?.listFiles()?.any { f ->
            f.isFile && (f.extension.equals("rpyc", true) ||
                f.extension.equals("rpy", true) ||
                f.extension.equals("rpa", true))
        } == true

        if (renpyDir != null && hasRenpyScripts) {
            val (engine, versionStr) = detectRenpyPythonVersion(renpyDir, files)
            val blockers = detectRenpyWindowsBlockers(dir, gameDir)
            val mainExe = selectBestExecutable(exeCandidates, dir.name, null)
                ?: File(dir, "${dir.name}.py")
            val pe = if (mainExe.isFile && mainExe.extension.equals("exe", true)) {
                parsePeHeader(mainExe)
            } else null

            val baseEntry = buildEntry(
                dir = dir,
                entryExe = mainExe,
                engine = engine,
                peMetadata = pe,
                renpyVersion = versionStr,
                blockers = blockers
            )
            return mergeSavedProfile(baseEntry)
        }

        // --- 3. Generic Win32 / Win64 .exe ---
        val mainExe = selectBestExecutable(exeCandidates, dir.name, null) ?: return null
        val pe = parsePeHeader(mainExe)
        val engine = when (pe.arch) {
            PeArchitecture.X86_64 -> EngineType.WIN64_EXE
            PeArchitecture.X86_32 -> EngineType.WIN32_EXE
            else -> EngineType.UNKNOWN
        }
        return mergeSavedProfile(
            buildEntry(
                dir = dir,
                entryExe = mainExe,
                engine = engine,
                peMetadata = pe
            )
        )
    }

    /**
     * Parses DOS + COFF + Optional Header of a Windows PE binary without loading it into memory.
     *   0x00: 'M','Z' (0x5A4D)
     *   0x3C: e_lfanew (uint32 LE)
     *   e_lfanew: 'P','E',0,0 (0x00004550)
     *   COFF Machine: 0x014C = i386 (PE32), 0x8664 = AMD64 (PE32+), 0xAA64 = ARM64
     */
    fun parsePeHeader(file: File): PeMetadata {
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                if (raf.length() < 0x40) return PeMetadata(PeArchitecture.UNKNOWN, false, false, 0)

                val dos = ByteArray(0x40)
                raf.readFully(dos)
                val dosBuf = ByteBuffer.wrap(dos).order(ByteOrder.LITTLE_ENDIAN)
                if (dosBuf.getShort(0).toInt() and 0xFFFF != 0x5A4D) {
                    return PeMetadata(PeArchitecture.UNKNOWN, false, false, 0)
                }

                val eLfanew = dosBuf.getInt(0x3C).toLong()
                if (eLfanew <= 0 || eLfanew + 24 > raf.length()) {
                    return PeMetadata(PeArchitecture.UNKNOWN, false, false, 0)
                }

                raf.seek(eLfanew)
                val peHeader = ByteArray(24)
                raf.readFully(peHeader)
                val peBuf = ByteBuffer.wrap(peHeader).order(ByteOrder.LITTLE_ENDIAN)
                if (peBuf.getInt(0) != 0x00004550) {
                    return PeMetadata(PeArchitecture.UNKNOWN, false, false, 0)
                }

                val machine = peBuf.getShort(4).toInt() and 0xFFFF
                val sectionCount = peBuf.getShort(6).toInt() and 0xFFFF
                val optSize = peBuf.getShort(20).toInt() and 0xFFFF

                val arch = when (machine) {
                    0x014C -> PeArchitecture.X86_32
                    0x8664 -> PeArchitecture.X86_64
                    0xAA64 -> PeArchitecture.ARM64
                    else -> PeArchitecture.UNKNOWN
                }

                var isGui = false
                var isDotNet = false
                if (optSize >= 96 && eLfanew + 24 + optSize <= raf.length()) {
                    val optBytes = ByteArray(minOf(optSize, 240))
                    raf.readFully(optBytes)
                    val optBuf = ByteBuffer.wrap(optBytes).order(ByteOrder.LITTLE_ENDIAN)
                    val magic = optBuf.getShort(0).toInt() and 0xFFFF
                    val subsystem = if (optBytes.size >= 70) optBuf.getShort(68).toInt() and 0xFFFF else 0
                    isGui = (subsystem == 2) // IMAGE_SUBSYSTEM_WINDOWS_GUI

                    // CLR Runtime Header is DataDirectory[14]
                    val ddOffset = when (magic) {
                        0x010B -> 96  // PE32
                        0x020B -> 112 // PE32+
                        else -> -1
                    }
                    if (ddOffset >= 0 && optBytes.size >= ddOffset + 14 * 8 + 8) {
                        val clrRva = optBuf.getInt(ddOffset + 14 * 8)
                        val clrSize = optBuf.getInt(ddOffset + 14 * 8 + 4)
                        isDotNet = (clrRva != 0 && clrSize != 0)
                    }
                }

                PeMetadata(arch, isGui, isDotNet, sectionCount)
            }
        }.getOrElse { PeMetadata(PeArchitecture.UNKNOWN, false, false, 0) }
    }

    /**
     * Stage 2: Auto-Provision Folders First.
     * Creates required game/save/AppData/StreamingAssets/Ren'Py dirs and resolves
     * Android/Linux case-sensitivity mismatches via symlinks.
     */
    suspend fun provisionGameFolders(entry: GameEntry): GameEntry = withContext(Dispatchers.IO) {
        val root = File(entry.rootDir)
        if (!root.exists()) root.mkdirs()

        val requiredDirs = buildList {
            add(File(root, "DroidExe"))
            add(File(root, "DroidExe/logs"))
            add(File(root, "DroidExe/shader_cache"))
            add(File(root, "DroidExe/renpy_data"))
            add(File(root, "game"))
            add(File(root, "game/saves"))
            add(File(root, "AppData/LocalLow"))

            if (entry.engine == EngineType.UNITY_MONO || entry.engine == EngineType.UNITY_IL2CPP) {
                val dataDir = root.listFiles()
                    ?.firstOrNull { it.isDirectory && it.name.endsWith("_Data", ignoreCase = true) }
                    ?: File(root, "${File(entry.entryExecutable).nameWithoutExtension}_Data")
                add(dataDir)
                add(File(dataDir, "StreamingAssets"))
                add(File(root, "StreamingAssets"))
            }
        }

        requiredDirs.forEach { dir -> if (!dir.exists()) dir.mkdirs() }

        // Link top-level StreamingAssets <-> <Title>_Data/StreamingAssets when mismatched
        var symlinkCount = 0
        if (entry.engine == EngineType.UNITY_MONO || entry.engine == EngineType.UNITY_IL2CPP) {
            val dataDir = root.listFiles()
                ?.firstOrNull { it.isDirectory && it.name.endsWith("_Data", ignoreCase = true) }
            if (dataDir != null) {
                val innerSa = File(dataDir, "StreamingAssets")
                val outerSa = File(root, "StreamingAssets")
                if (outerSa.isDirectory && innerSa.list().isNullOrEmpty() && !outerSa.list().isNullOrEmpty()) {
                    if (NativeBridge.createSymlink(outerSa.absolutePath, innerSa.absolutePath) == 0) {
                        symlinkCount++
                    }
                }
            }
        }

        // Defeat case-sensitivity on key directories (Game/ -> game/, Renpy/ -> renpy/, Saves/ -> saves/)
        symlinkCount += buildCaseInsensitiveSymlinks(root)

        val updated = entry.copy(provisioned = true, symlinksCreated = symlinkCount)
        saveGameProfile(updated)
        updated
    }

    fun saveGameProfile(entry: GameEntry) {
        runCatching {
            val profileFile = File(entry.rootDir, "DroidExe/profile.json")
            profileFile.parentFile?.mkdirs()
            profileFile.writeText(json.encodeToString(entry))
        }
    }

    private fun mergeSavedProfile(fresh: GameEntry): GameEntry {
        val profileFile = File(fresh.rootDir, "DroidExe/profile.json")
        if (!profileFile.isFile) return fresh
        val saved = runCatching {
            json.decodeFromString<GameEntry>(profileFile.readText())
        }.getOrNull() ?: return fresh
        return fresh.copy(
            title = saved.title.ifBlank { fresh.title },
            coverImagePath = saved.coverImagePath ?: fresh.coverImagePath,
            lastPlayedEpochMs = saved.lastPlayedEpochMs,
            provisioned = saved.provisioned,
            symlinksCreated = saved.symlinksCreated,
            overrides = saved.overrides
        )
    }

    private fun buildCaseInsensitiveSymlinks(root: File): Int {
        var created = 0
        val targets = listOf(
            "game" to listOf("Game", "GAME"),
            "game/saves" to listOf("game/Saves", "game/SAVES", "saves", "Saves"),
            "renpy" to listOf("Renpy", "RenPy", "RENPY"),
            "AppData/LocalLow" to listOf("appdata/locallow")
        )
        for ((canonicalRel, aliases) in targets) {
            val canonicalFile = File(root, canonicalRel)
            if (!canonicalFile.exists()) continue
            for (aliasRel in aliases) {
                val aliasFile = File(root, aliasRel)
                if (!aliasFile.exists()) {
                    aliasFile.parentFile?.mkdirs()
                    if (NativeBridge.createSymlink(canonicalFile.absolutePath, aliasFile.absolutePath) == 0) {
                        created++
                    }
                }
            }
        }
        return created
    }

    private fun detectRenpyPythonVersion(renpyDir: File, topFiles: Array<File>): Pair<EngineType, String> {
        val libDir = topFiles.firstOrNull { it.isDirectory && it.name.equals("lib", true) }
        val libNames = libDir?.list().orEmpty().map { it.lowercase(Locale.US) }

        val vcVersionFile = File(renpyDir, "vc_version.py")
        val initFile = File(renpyDir, "__init__.py")
        val rawVersionText = when {
            vcVersionFile.isFile -> runCatching { vcVersionFile.readText() }.getOrDefault("")
            initFile.isFile -> runCatching { initFile.readText().take(4096) }.getOrDefault("")
            else -> ""
        }

        val versionRegex = Regex("""version_tuple\s*=\s*\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)""")
        val match = versionRegex.find(rawVersionText)
        val major = match?.groupValues?.get(1)?.toIntOrNull()
        val versionStr = if (match != null) {
            "${match.groupValues[1]}.${match.groupValues[2]}.${match.groupValues[3]}"
        } else {
            "unknown"
        }

        val hasPy3 = libNames.any { it.contains("py3") || it.contains("python3") } || (major != null && major >= 8)
        val hasPy2 = libNames.any { it.contains("py2") || it.contains("python2") } || (major != null && major in 6..7)

        val engine = when {
            hasPy3 -> EngineType.RENPY_PY3
            hasPy2 -> EngineType.RENPY_PY2
            else -> EngineType.RENPY_PY3
        }
        return engine to versionStr
    }

    /**
     * Scans Ren'Py game/ and lib/ for Windows-only native C extensions (.pyd / custom .dll)
     * that cannot load in the native Android Python runtime, flagging automatic Wine fallback.
     */
    private fun detectRenpyWindowsBlockers(root: File, gameDir: File?): List<String> {
        val blockers = mutableListOf<String>()
        val scanDirs = listOfNotNull(gameDir, File(root, "lib/windows-x86_64"), File(root, "lib/windows-i686"))
        for (dir in scanDirs) {
            if (!dir.isDirectory) continue
            dir.walkTopDown().maxDepth(3).forEach { file ->
                if (file.isFile) {
                    val ext = file.extension.lowercase(Locale.US)
                    if (ext == "pyd" || (dir == gameDir && ext == "dll")) {
                        blockers += file.relativeTo(root).path
                    }
                }
            }
        }
        return blockers.take(25)
    }

    private fun selectBestExecutable(
        candidates: List<File>,
        dirName: String,
        unityDataDir: File?
    ): File? {
        if (candidates.isEmpty()) return null
        // 1. Exact match with Unity <Title>_Data prefix
        unityDataDir?.let { data ->
            val prefix = data.name.removeSuffix("_Data").removeSuffix("_data")
            candidates.firstOrNull { it.nameWithoutExtension.equals(prefix, ignoreCase = true) }
                ?.let { return it }
        }
        // 2. Exact match with folder name
        candidates.firstOrNull { it.nameWithoutExtension.equals(dirName, ignoreCase = true) }
            ?.let { return it }
        // 3. Largest GUI PE binary (avoids small launchers/updaters)
        return candidates.maxByOrNull { f ->
            val peBoost = if (parsePeHeader(f).isGuiSubsystem) 1_000_000_000L else 0L
            peBoost + f.length()
        }
    }

    private fun isInstallerOrCrashHelper(name: String): Boolean {
        val n = name.lowercase(Locale.US)
        return n.contains("unitycrashhandler") ||
            n.startsWith("unins") ||
            n.contains("vcredist") ||
            n.contains("dxsetup") ||
            n.contains("crashreport") ||
            n.contains("setup.exe")
    }

    private fun buildEntry(
        dir: File,
        entryExe: File,
        engine: EngineType,
        peMetadata: PeMetadata? = null,
        renpyVersion: String? = null,
        blockers: List<String> = emptyList()
    ): GameEntry {
        val cover = findCoverImage(dir)
        val idHash = sha256Short(dir.absolutePath)
        val defaultOverrides = when (engine) {
            EngineType.UNITY_MONO, EngineType.UNITY_IL2CPP ->
                GameOverrides(box64Preset = Box64Preset.UNITY_TUNED)
            else -> GameOverrides()
        }
        return GameEntry(
            id = idHash,
            title = prettifyTitle(dir.name),
            rootDir = dir.absolutePath,
            entryExecutable = entryExe.absolutePath,
            engine = engine,
            peMetadata = peMetadata,
            renpyVersion = renpyVersion,
            hasWindowsNativeBlockers = blockers.isNotEmpty(),
            blockerFiles = blockers,
            coverImagePath = cover,
            overrides = defaultOverrides
        )
    }

    private fun findCoverImage(dir: File): String? {
        val preferredNames = listOf("cover.png", "cover.jpg", "poster.png", "icon.png", "header.jpg", "logo.png")
        for (name in preferredNames) {
            val f = File(dir, name)
            if (f.isFile) return f.absolutePath
            val inGame = File(dir, "game/$name")
            if (inGame.isFile) return inGame.absolutePath
            val inGui = File(dir, "game/gui/window_icon.png")
            if (inGui.isFile) return inGui.absolutePath
        }
        return null
    }

    private fun prettifyTitle(raw: String): String =
        raw.replace('_', ' ').replace('-', ' ').trim()

    private fun sha256Short(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return bytes.take(8).joinToString("") { "%02x".format(it) }
    }
}
