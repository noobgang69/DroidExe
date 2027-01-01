package com.droidexe.app.core

import android.content.Context
import android.os.Build
import com.droidexe.app.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.io.File
import java.util.Locale

class HardwareProfiler(private val context: Context) {

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    /**
     * Collects a complete hardware profile snapshot, preferring an imported
     * vulkan_report.json in app files or external DroidExe folder.
     */
    suspend fun profile(customVulkanReportPath: String? = null): HardwareSnapshot =
        withContext(Dispatchers.IO) {
            val cpu = parseCpuTopology()
            val memory = parseMemoryProfile()
            val vulkan = loadVulkanCapabilities(customVulkanReportPath)
            val tempC = readSoCThermalCelsius()

            HardwareSnapshot(
                deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                board = Build.BOARD.ifBlank { "unknown" },
                abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a",
                sdkInt = Build.VERSION.SDK_INT,
                cpu = cpu,
                memory = memory,
                vulkan = vulkan,
                thermalCelsius = tempC,
                timestampEpochMs = System.currentTimeMillis()
            )
        }

    fun snapshotToJson(snapshot: HardwareSnapshot): String =
        json.encodeToString(snapshot)

    /**
     * Parses /proc/cpuinfo + cpufreq sysfs to distinguish Little, Big, and Prime clusters.
     * Calibrated example (Snapdragon 855 / K20 Pro):
     *   0-3: Kryo-4XX-Silver (<= 1.78 GHz) -> I/O & Audio
     *   4-6: Kryo-4XX-Gold   (<= 2.42 GHz) -> Box64/Wine workers
     *   7  : Kryo-4XX-Prime  (<= 2.84 GHz) -> Box64/Wine/Unity main thread
     * Resulting affinity mask: 0xF0 (cores 4..7).
     */
    fun parseCpuTopology(
        cpuInfoText: String? = readFileOrNull("/proc/cpuinfo"),
        freqOverrideKhz: Map<Int, Long>? = null
    ): CpuTopology {
        val text = cpuInfoText.orEmpty()
        var hardwareName = Build.HARDWARE.ifBlank { "qcom" }
        val corePartMap = linkedMapOf<Int, String>()
        var currentProc = -1

        text.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEach
            val sep = line.indexOf(':')
            if (sep <= 0) return@forEach
            val key = line.substring(0, sep).trim().lowercase(Locale.US)
            val value = line.substring(sep + 1).trim()
            when (key) {
                "processor" -> currentProc = value.toIntOrNull() ?: -1
                "cpu part" -> if (currentProc >= 0) corePartMap[currentProc] = value.lowercase(Locale.US)
                "hardware" -> if (value.isNotBlank()) hardwareName = value
            }
        }

        val coreCount = maxOf(corePartMap.size, Runtime.getRuntime().availableProcessors(), 1)
        val specs = (0 until coreCount).map { cpuId ->
            val maxFreq = freqOverrideKhz?.get(cpuId)
                ?: readMaxFreqKhz(cpuId)
                ?: inferBaselineFreqKhz(cpuId, coreCount)
            val part = corePartMap[cpuId] ?: "unknown"
            CpuCoreSpec(
                id = cpuId,
                partHex = part,
                maxFreqKhz = maxFreq,
                clusterName = "pending"
            )
        }

        val distinctFreqs = specs.map { it.maxFreqKhz }.distinct().sorted()
        val littleThreshold = distinctFreqs.firstOrNull() ?: 1_800_000L
        val primeThreshold = distinctFreqs.lastOrNull() ?: 2_841_600L

        val classified = specs.map { spec ->
            val cluster = when {
                distinctFreqs.size >= 3 && spec.maxFreqKhz >= primeThreshold -> "prime"
                distinctFreqs.size >= 2 && spec.maxFreqKhz > littleThreshold -> "big"
                else -> "little"
            }
            spec.copy(clusterName = cluster)
        }

        val little = classified.filter { it.clusterName == "little" }.map { it.id }
        val big = classified.filter { it.clusterName == "big" }.map { it.id }
        val prime = classified.filter { it.clusterName == "prime" }.map { it.id }

        val perfCores = (big + prime).ifEmpty { classified.map { it.id } }
        var perfMask = 0L
        perfCores.forEach { id -> if (id in 0..63) perfMask = perfMask or (1L shl id) }
        if (perfMask == 0L) perfMask = 0xF0L

        val ioCores = little.ifEmpty { listOf(0) }

        return CpuTopology(
            hardwareName = hardwareName,
            coreCount = coreCount,
            littleCores = little,
            bigCores = big,
            primeCores = prime,
            recommendedPerformanceMaskHex = "0x${perfMask.toString(16).uppercase(Locale.US)}",
            recommendedIoCores = ioCores,
            cores = classified
        )
    }

    /**
     * Parses /proc/meminfo for real RAM + Swap budgets and low-RAM tuning thresholds.
     */
    fun parseMemoryProfile(memInfoText: String? = readFileOrNull("/proc/meminfo")): MemoryProfile {
        val valuesKiB = mutableMapOf<String, Long>()
        memInfoText.orEmpty().lineSequence().forEach { line ->
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size >= 2) {
                val key = parts[0].removeSuffix(":")
                val value = parts[1].toLongOrNull() ?: 0L
                valuesKiB[key] = value
            }
        }

        // Baseline fallback reflects Redmi K20 Pro 6 GiB (5.4 GiB usable + 1.0 GiB Swap)
        val totalMiB = (valuesKiB["MemTotal"] ?: (5_662_310L)) / 1024L
        val availableMiB = (valuesKiB["MemAvailable"] ?: valuesKiB["MemFree"] ?: (1_228_800L)) / 1024L
        val swapTotalMiB = (valuesKiB["SwapTotal"] ?: (1_048_576L)) / 1024L
        val swapFreeMiB = (valuesKiB["SwapFree"] ?: (786_432L)) / 1024L

        val isLowRam = totalMiB <= 6_144L
        val shaderCacheCapMiB = when {
            totalMiB <= 4_200L -> 128
            totalMiB <= 6_144L -> 256
            totalMiB <= 8_400L -> 512
            else -> 1024
        }
        val oomGuardMiB = if (isLowRam) 320 else 480

        return MemoryProfile(
            memTotalMiB = totalMiB,
            memAvailableMiB = availableMiB,
            swapTotalMiB = swapTotalMiB,
            swapFreeMiB = swapFreeMiB,
            isLowRamClass = isLowRam,
            recommendedShaderCacheCapMiB = shaderCacheCapMiB,
            oomKillGuardMiB = oomGuardMiB
        )
    }

    /**
     * Resolves vulkan_report.json from custom path, external DroidExe folder, app files,
     * bundled sample asset, or built-in Adreno 640 reference baseline.
     */
    fun loadVulkanCapabilities(customPath: String? = null): VulkanCapabilities {
        val candidateFiles = buildList {
            if (!customPath.isNullOrBlank()) add(File(customPath))
            add(File(context.filesDir, "droidexe/vulkan_report.json"))
            add(File("/storage/emulated/0/DroidExe/vulkan_report.json"))
        }

        for (file in candidateFiles) {
            if (file.isFile && file.canRead()) {
                val parsed = runCatching {
                    parseVulkanReportJson(file.readText(), file.absolutePath)
                }.getOrNull()
                if (parsed != null) return parsed
            }
        }

        // Check bundled asset report if supplied in APK packaging
        val assetParsed = runCatching {
            context.assets.open("profiles/baseline_adreno640_vulkan_report.json").bufferedReader().use {
                parseVulkanReportJson(it.readText(), "asset://baseline_adreno640_vulkan_report.json")
            }
        }.getOrNull()
        if (assetParsed != null) return assetParsed

        return baselineAdreno640Capabilities()
    }

    /**
     * Universal parser supporting:
     * 1) Vulkan Caps Viewer JSON (properties/features/extensions arrays)
     * 2) vulkaninfo --json (capabilities.device.properties / features)
     * 3) Flat custom JSON
     */
    fun parseVulkanReportJson(rawJson: String, sourceLabel: String): VulkanCapabilities {
        val root = json.parseToJsonElement(rawJson).jsonObject

        // Properties block lookup across known schemas
        val propsObj = root["properties"]?.jsonObject
            ?: root["capabilities"]?.jsonObject?.get("device")?.jsonObject?.get("properties")?.jsonObject?.get("VkPhysicalDeviceProperties")?.jsonObject
            ?: root["deviceInfo"]?.jsonObject
            ?: root

        val deviceName = propsObj.stringOrNull("deviceName")
            ?: propsObj.stringOrNull("name")
            ?: "Adreno (TM) 640"
        val vendorId = propsObj.stringOrNull("vendorID")
            ?: propsObj.stringOrNull("vendorId")
            ?: "0x5143"
        val deviceId = propsObj.stringOrNull("deviceID")
            ?: propsObj.stringOrNull("deviceId")
            ?: "0x06040001"

        val apiVersionRaw = propsObj["apiVersion"]
        val (apiStr, apiMajor, apiMinor) = decodeVulkanApiVersion(apiVersionRaw)
        val driverVersion = propsObj.stringOrNull("driverVersion")
            ?: root.stringOrNull("driverVersion")
            ?: "512.415.0"
        val driverName = propsObj.stringOrNull("driverName")
            ?: root["driverProperties"]?.jsonObject?.stringOrNull("driverName")
            ?: if (deviceName.contains("turnip", ignoreCase = true)) "turnip Mesa driver" else "Qualcomm Adreno"

        // Extension list collection
        val extensions = collectExtensionNames(root)
        val extSet = extensions.map { it.lowercase(Locale.US) }.toSet()

        // Feature blocks lookup
        val featuresObj = root["features"]?.jsonObject
            ?: root["VkPhysicalDeviceFeatures"]?.jsonObject
            ?: root["capabilities"]?.jsonObject?.get("device")?.jsonObject?.get("features")?.jsonObject?.get("VkPhysicalDeviceFeatures")?.jsonObject
        val vk12Obj = root["features12"]?.jsonObject
            ?: root["VkPhysicalDeviceVulkan12Features"]?.jsonObject
            ?: root["core12"]?.jsonObject?.get("features")?.jsonObject
        val vk13Obj = root["features13"]?.jsonObject
            ?: root["VkPhysicalDeviceVulkan13Features"]?.jsonObject
            ?: root["core13"]?.jsonObject?.get("features")?.jsonObject

        val timelineSemaphores = vk12Obj.boolOrNull("timelineSemaphore")
            ?: ("vk_khr_timeline_semaphore" in extSet)
            ?: (apiMajor > 1 || apiMinor >= 2)
        val transformFeedback = featuresObj.boolOrNull("transformFeedback")
            ?: ("vk_ext_transform_feedback" in extSet)
        val textureCompressionBC = featuresObj.boolOrNull("textureCompressionBC") ?: true
        val graphicsPipelineLibrary = ("vk_ext_graphics_pipeline_library" in extSet)
        val descriptorIndexing = vk12Obj.boolOrNull("descriptorIndexing")
            ?: ("vk_ext_descriptor_indexing" in extSet)
        val dynamicRendering = vk13Obj.boolOrNull("dynamicRendering")
            ?: ("vk_khr_dynamic_rendering" in extSet)
        val subgroupOps = (apiMajor > 1 || apiMinor >= 1)

        return VulkanCapabilities(
            source = sourceLabel,
            deviceName = deviceName,
            vendorId = vendorId,
            deviceId = deviceId,
            apiVersion = apiStr,
            apiMajor = apiMajor,
            apiMinor = apiMinor,
            driverVersion = driverVersion,
            driverName = driverName,
            timelineSemaphores = timelineSemaphores,
            transformFeedback = transformFeedback,
            textureCompressionBC = textureCompressionBC,
            graphicsPipelineLibrary = graphicsPipelineLibrary,
            descriptorIndexing = descriptorIndexing,
            dynamicRendering = dynamicRendering,
            subgroupOps = subgroupOps,
            extensions = extensions,
            hasKgslNode = NativeBridge.hasKgsl() || File("/dev/kgsl-3d0").exists()
        )
    }

    /**
     * Resolves an immutable launch-environment recommendation from HardwareSnapshot + GameEntry.
     */
    fun recommendDriver(
        vulkan: VulkanCapabilities,
        hasTurnipInstalled: Boolean,
        override: GraphicsDriverMode
    ): GraphicsDriverMode {
        return when (override) {
            GraphicsDriverMode.TURNIP_FORCE -> GraphicsDriverMode.TURNIP_FORCE
            GraphicsDriverMode.SYSTEM_VULKAN -> GraphicsDriverMode.SYSTEM_VULKAN
            GraphicsDriverMode.ZINK_GL -> GraphicsDriverMode.ZINK_GL
            GraphicsDriverMode.VIRGL_GL -> GraphicsDriverMode.VIRGL_GL
            GraphicsDriverMode.AUTO_TURNIP_PREFERRED -> {
                val isAdreno = vulkan.deviceName.contains("adreno", ignoreCase = true) ||
                    vulkan.vendorId.equals("0x5143", ignoreCase = true)
                when {
                    isAdreno && vulkan.hasKgslNode && hasTurnipInstalled -> GraphicsDriverMode.TURNIP_FORCE
                    else -> GraphicsDriverMode.SYSTEM_VULKAN
                }
            }
        }
    }

    fun recommendD3dWrapper(
        vulkan: VulkanCapabilities,
        driver: GraphicsDriverMode,
        override: D3dWrapperMode
    ): D3dWrapperMode {
        if (override != D3dWrapperMode.AUTO) return override
        if (driver == GraphicsDriverMode.ZINK_GL || driver == GraphicsDriverMode.VIRGL_GL) {
            return D3dWrapperMode.WINED3D_GL
        }
        val usingTurnip = driver == GraphicsDriverMode.TURNIP_FORCE
        return when {
            usingTurnip || (vulkan.apiMajor >= 1 && vulkan.apiMinor >= 3 && vulkan.graphicsPipelineLibrary) ->
                D3dWrapperMode.DXVK_LATEST
            vulkan.apiMajor >= 1 && vulkan.apiMinor >= 1 ->
                D3dWrapperMode.DXVK_LEGACY_ASYNC
            else -> D3dWrapperMode.WINED3D_GL
        }
    }

    fun canRunVkd3d(vulkan: VulkanCapabilities, driver: GraphicsDriverMode): Boolean {
        val modernDriver = driver == GraphicsDriverMode.TURNIP_FORCE ||
            (vulkan.apiMajor >= 1 && vulkan.apiMinor >= 2)
        return modernDriver && vulkan.timelineSemaphores && vulkan.descriptorIndexing && vulkan.textureCompressionBC
    }

    fun readSoCThermalCelsius(): Float {
        val zones = File("/sys/class/thermal").listFiles { f -> f.name.startsWith("thermal_zone") }
            ?: return 36.0f
        var maxTemp = 0f
        for (zone in zones) {
            val type = runCatching { File(zone, "type").readText().trim().lowercase(Locale.US) }.getOrDefault("")
            if (type.contains("cpu") || type.contains("gpu") || type.contains("soc") || type.contains("tsens")) {
                val raw = runCatching { File(zone, "temp").readText().trim().toFloat() }.getOrNull() ?: continue
                val celsius = if (raw > 1000f) raw / 1000f else raw
                if (celsius in 10f..120f && celsius > maxTemp) maxTemp = celsius
            }
        }
        return if (maxTemp > 0f) maxTemp else 36.0f
    }

    /**
     * Reference baseline for Xiaomi Redmi K20 Pro (msmnile, Adreno 640, stock Android 11)
     * used only when no vulkan_report.json file exists on disk.
     */
    private fun baselineAdreno640Capabilities(): VulkanCapabilities = VulkanCapabilities(
        source = "baseline://redmi_k20_pro_adreno640_reference",
        deviceName = "Adreno (TM) 640 (Reference Baseline)",
        vendorId = "0x5143",
        deviceId = "0x06040001",
        apiVersion = "1.1.128",
        apiMajor = 1,
        apiMinor = 1,
        driverVersion = "512.415.0 (stock) / Turnip 24.x (recommended)",
        driverName = "Qualcomm Adreno / Turnip Override Ready",
        timelineSemaphores = false, // Stock 1.1 lacks core timeline semaphores; Turnip enables VK 1.3
        transformFeedback = false,
        textureCompressionBC = true,
        graphicsPipelineLibrary = false,
        descriptorIndexing = false,
        dynamicRendering = false,
        subgroupOps = true,
        extensions = listOf(
            "VK_KHR_swapchain",
            "VK_KHR_external_memory",
            "VK_KHR_external_semaphore",
            "VK_KHR_sampler_ycbcr_conversion",
            "VK_EXT_queue_family_foreign"
        ),
        hasKgslNode = NativeBridge.hasKgsl() || File("/dev/kgsl-3d0").exists()
    )

    private fun decodeVulkanApiVersion(element: JsonElement?): Triple<String, Int, Int> {
        val rawStr = (element as? JsonPrimitive)?.contentOrNull ?: return Triple("1.1.0", 1, 1)
        // Handles dotted string ("1.3.296") or packed uint32 (e.g., 4198528 for 1.1.128)
        if ('.' in rawStr) {
            val parts = rawStr.split(".")
            val maj = parts.getOrNull(0)?.toIntOrNull() ?: 1
            val min = parts.getOrNull(1)?.toIntOrNull() ?: 1
            return Triple(rawStr, maj, min)
        }
        val packed = rawStr.toLongOrNull() ?: return Triple("1.1.0", 1, 1)
        val major = ((packed shr 22) and 0x7FL).toInt()
        val minor = ((packed shr 12) and 0x3FFL).toInt()
        val patch = (packed and 0xFFFL).toInt()
        return Triple("$major.$minor.$patch", major, minor)
    }

    private fun collectExtensionNames(root: JsonObject): List<String> {
        val found = linkedSetOf<String>()
        val extArray = root["extensions"] as? JsonArray
            ?: root["deviceExtensions"] as? JsonArray
            ?: root["capabilities"]?.jsonObject?.get("device")?.jsonObject?.get("extensions") as? JsonArray
        extArray?.forEach { elem ->
            when (elem) {
                is JsonPrimitive -> found += elem.content
                is JsonObject -> elem.stringOrNull("extensionName")?.let { found += it }
                else -> Unit
            }
        }
        return found.toList()
    }

    private fun readMaxFreqKhz(cpuId: Int): Long? =
        readFileOrNull("/sys/devices/system/cpu/cpu$cpuId/cpufreq/cpuinfo_max_freq")
            ?.trim()?.toLongOrNull()

    private fun inferBaselineFreqKhz(cpuId: Int, totalCores: Int): Long {
        if (totalCores == 8) {
            return when (cpuId) {
                in 0..3 -> 1_785_600L // Kryo-4XX-Silver
                in 4..6 -> 2_419_200L // Kryo-4XX-Gold
                else -> 2_841_600L    // Kryo-4XX-Prime
            }
        }
        return 2_000_000L
    }

    private fun readFileOrNull(path: String): String? =
        runCatching { File(path).takeIf { it.isFile && it.canRead() }?.readText() }.getOrNull()

    private fun JsonObject?.stringOrNull(key: String): String? =
        (this?.get(key) as? JsonPrimitive)?.contentOrNull

    private fun JsonObject?.boolOrNull(key: String): Boolean? {
        val p = this?.get(key) as? JsonPrimitive ?: return null
        return p.booleanOrNull ?: p.intOrNull?.let { it != 0 }
    }
}
