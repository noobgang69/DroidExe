package com.droidexe.app.model

import kotlinx.serialization.Serializable

@Serializable
enum class EngineType {
    UNITY_MONO,
    UNITY_IL2CPP,
    RENPY_PY2,
    RENPY_PY3,
    WIN32_EXE,
    WIN64_EXE,
    UNKNOWN
}

@Serializable
enum class PeArchitecture { X86_32, X86_64, ARM64, UNKNOWN }

@Serializable
enum class LaunchBackend {
    AUTO,
    RENPY_NATIVE,
    WINE_BOX64,
    WINE_BOX86,
    WINE_WOW64
}

@Serializable
enum class GraphicsDriverMode {
    AUTO_TURNIP_PREFERRED,
    TURNIP_FORCE,
    SYSTEM_VULKAN,
    ZINK_GL,
    VIRGL_GL
}

@Serializable
enum class D3dWrapperMode {
    AUTO,
    DXVK_LATEST,
    DXVK_LEGACY_ASYNC,
    VKD3D_PROTON,
    D8VK,
    CNC_DDRAW,
    WINED3D_GL
}

@Serializable
enum class Box64Preset {
    STABILITY,
    COMPATIBILITY,
    PERFORMANCE,
    UNITY_TUNED
}

@Serializable
enum class ThemeMode {
    DARK_AMOLED,
    LIGHT,
    SYSTEM_DEFAULT
}

@Serializable
data class CpuCoreSpec(
    val id: Int,
    val partHex: String,
    val maxFreqKhz: Long,
    val clusterName: String
)

@Serializable
data class CpuTopology(
    val hardwareName: String,
    val coreCount: Int,
    val littleCores: List<Int>,
    val bigCores: List<Int>,
    val primeCores: List<Int>,
    val recommendedPerformanceMaskHex: String,
    val recommendedIoCores: List<Int>,
    val cores: List<CpuCoreSpec>
) {
    val recommendedPerformanceMask: Long
        get() = recommendedPerformanceMaskHex.removePrefix("0x").toLongOrNull(16) ?: 0xF0L
}

@Serializable
data class MemoryProfile(
    val memTotalMiB: Long,
    val memAvailableMiB: Long,
    val swapTotalMiB: Long,
    val swapFreeMiB: Long,
    val isLowRamClass: Boolean,
    val recommendedShaderCacheCapMiB: Int,
    val oomKillGuardMiB: Int
)

@Serializable
data class VulkanCapabilities(
    val source: String,
    val deviceName: String,
    val vendorId: String,
    val deviceId: String,
    val apiVersion: String,
    val apiMajor: Int,
    val apiMinor: Int,
    val driverVersion: String,
    val driverName: String,
    val timelineSemaphores: Boolean,
    val transformFeedback: Boolean,
    val textureCompressionBC: Boolean,
    val graphicsPipelineLibrary: Boolean,
    val descriptorIndexing: Boolean,
    val dynamicRendering: Boolean,
    val subgroupOps: Boolean,
    val extensions: List<String>,
    val hasKgslNode: Boolean
)

@Serializable
data class HardwareSnapshot(
    val deviceModel: String,
    val board: String,
    val abi: String,
    val sdkInt: Int,
    val cpu: CpuTopology,
    val memory: MemoryProfile,
    val vulkan: VulkanCapabilities,
    val thermalCelsius: Float,
    val timestampEpochMs: Long
)

@Serializable
data class PeMetadata(
    val arch: PeArchitecture,
    val isGuiSubsystem: Boolean,
    val isDotNetClr: Boolean,
    val sectionCount: Int
)

@Serializable
data class GameEntry(
    val id: String,
    val title: String,
    val rootDir: String,
    val entryExecutable: String,
    val engine: EngineType,
    val peMetadata: PeMetadata? = null,
    val renpyVersion: String? = null,
    val hasWindowsNativeBlockers: Boolean = false,
    val blockerFiles: List<String> = emptyList(),
    val provisioned: Boolean = false,
    val symlinksCreated: Int = 0,
    val coverImagePath: String? = null,
    val lastPlayedEpochMs: Long = 0L,
    val overrides: GameOverrides = GameOverrides()
)

@Serializable
data class GameOverrides(
    val backend: LaunchBackend = LaunchBackend.AUTO,
    val driverMode: GraphicsDriverMode = GraphicsDriverMode.AUTO_TURNIP_PREFERRED,
    val d3dWrapper: D3dWrapperMode = D3dWrapperMode.AUTO,
    val box64Preset: Box64Preset = Box64Preset.COMPATIBILITY,
    val width: Int = 1280,
    val height: Int = 720,
    val fpsCap: Int = 60,
    val cpuAffinityMaskHex: String? = null,
    val enableDesktopShell: Boolean = false, // GameHub direct launch by default
    val customArgs: String = "",
    val customEnv: Map<String, String> = emptyMap()
)

@Serializable
data class ResolvedLaunchProfile(
    val gameId: String,
    val chosenBackend: LaunchBackend,
    val fallbackBackend: LaunchBackend?,
    val chosenDriver: GraphicsDriverMode,
    val chosenD3dWrapper: D3dWrapperMode,
    val resolutionWidth: Int,
    val resolutionHeight: Int,
    val fpsCap: Int,
    val cpuAffinityMaskHex: String,
    val commandArgs: List<String>,
    val env: Map<String, String>,
    val warnings: List<String>,
    val wineDllOverrides: String,
    val generatedAtEpochMs: Long
)

@Serializable
enum class ComponentCategory {
    TURNIP_ICD,
    DXVK,
    VKD3D,
    D8VK_DDRAW,
    ZINK_VIRGL,
    WINE_EXTRAS,
    RENPY_PY2,
    RENPY_PY3,
    ROOTFS,
    CUSTOM_SO
}

@Serializable
data class InstalledComponent(
    val id: String,
    val name: String,
    val category: ComponentCategory,
    val version: String,
    val installPath: String,
    val source: String, // "bundled", "github", "local_import"
    val sizeBytes: Long,
    val sha256: String,
    val isActive: Boolean = false,
    val installedAtEpochMs: Long = System.currentTimeMillis()
)

@Serializable
data class UpstreamRelease(
    val repo: String,
    val tagName: String,
    val assetName: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val category: ComponentCategory,
    val publishedAt: String
)

@Serializable
data class TelemetrySnapshot(
    val fps: Float = 0f,
    val ramUsedMiB: Long = 0L,
    val ramTotalMiB: Long = 0L,
    val ramAvailableMiB: Long = 0L,
    val thermalCelsius: Float = 0f,
    val activeBackendLabel: String = "",
    val activeDriverLabel: String = "",
    val cpuMaskHex: String = "0xF0",
    val oomWarning: Boolean = false
)
