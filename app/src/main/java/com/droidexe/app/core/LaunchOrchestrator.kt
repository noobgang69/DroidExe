package com.droidexe.app.core

import android.content.Context
import android.os.PowerManager
import android.util.Log
import com.droidexe.app.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileLock

sealed class LaunchState {
    data object Idle : LaunchState()
    data class Provisioning(val gameTitle: String) : LaunchState()
    data class ResolvingProfile(val gameTitle: String) : LaunchState()
    data class Starting(val gameTitle: String, val backend: LaunchBackend, val driver: GraphicsDriverMode) : LaunchState()
    data class Running(val profile: ResolvedLaunchProfile, val pid: Int, val isFallback: Boolean) : LaunchState()
    data class FallingBack(val reason: String, val nextBackend: LaunchBackend) : LaunchState()
    data class Stopping(val reason: String) : LaunchState()
    data class Failed(val message: String, val logPath: String?) : LaunchState()
}

class LaunchOrchestrator(
    private val context: Context,
    private val hardwareProfiler: HardwareProfiler,
    private val gameScanner: GameScanner,
    private val componentManager: ComponentManager
) {
    private val tag = "DroidExeLaunch"
    private val json = Json { prettyPrint = true; encodeDefaults = true; ignoreUnknownKeys = true }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<LaunchState>(LaunchState.Idle)
    val state: StateFlow<LaunchState> = _state.asStateFlow()

    private val _telemetry = MutableStateFlow(TelemetrySnapshot())
    val telemetry: StateFlow<TelemetrySnapshot> = _telemetry.asStateFlow()

    private var activeProcess: Process? = null
    private var activeDisplayProcess: Process? = null
    private var activePid: Int = -1
    private var watchdogJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var containerLock: FileLock? = null
    private var containerLockFile: RandomAccessFile? = null

    private val runtimeRoot: File get() = File(context.filesDir, "droidexe/runtimes")
    private val socketDir: File get() = File(context.cacheDir, "droidexe_ipc")
    private val nativeLibDir: File get() = File(context.applicationInfo.nativeLibraryDir)

    /**
     * Stage 3: Pure resolver producing an inspectable, serializable launch profile JSON
     * without starting any child process (also used by GameDetailSheet live preview).
     */
    suspend fun resolveProfile(
        game: GameEntry,
        snapshot: HardwareSnapshot,
        forceBackend: LaunchBackend? = null
    ): ResolvedLaunchProfile = withContext(Dispatchers.IO) {
        val warnings = mutableListOf<String>()
        val ov = game.overrides

        val turnipComponent = componentManager.getActiveComponent(ComponentCategory.TURNIP_ICD)
        val dxvkComponent = componentManager.getActiveComponent(ComponentCategory.DXVK)
        val vkd3dComponent = componentManager.getActiveComponent(ComponentCategory.VKD3D)

        // Choose backend + fallback
        val requestedBackend = forceBackend ?: ov.backend
        val (backend, fallback) = when (requestedBackend) {
            LaunchBackend.AUTO -> when (game.engine) {
                EngineType.RENPY_PY2, EngineType.RENPY_PY3 -> {
                    if (game.hasWindowsNativeBlockers) {
                        warnings += "Windows-only C-extension/DLL detected (${game.blockerFiles.firstOrNull()}); routing straight to Wine."
                        resolveWineBackendForPe(game.peMetadata) to null
                    } else {
                        LaunchBackend.RENPY_NATIVE to resolveWineBackendForPe(game.peMetadata)
                    }
                }
                EngineType.WIN32_EXE -> LaunchBackend.WINE_BOX86 to LaunchBackend.WINE_WOW64
                EngineType.WIN64_EXE, EngineType.UNITY_MONO, EngineType.UNITY_IL2CPP, EngineType.UNKNOWN ->
                    resolveWineBackendForPe(game.peMetadata) to LaunchBackend.WINE_WOW64
            }
            LaunchBackend.RENPY_NATIVE -> LaunchBackend.RENPY_NATIVE to resolveWineBackendForPe(game.peMetadata)
            else -> requestedBackend to null
        }

        val driver = hardwareProfiler.recommendDriver(
            vulkan = snapshot.vulkan,
            hasTurnipInstalled = turnipComponent != null,
            override = ov.driverMode
        )

        var d3dWrapper = hardwareProfiler.recommendD3dWrapper(
            vulkan = snapshot.vulkan,
            driver = driver,
            override = ov.d3dWrapper
        )
        if (d3dWrapper == D3dWrapperMode.VKD3D_PROTON && !hardwareProfiler.canRunVkd3d(snapshot.vulkan, driver)) {
            warnings += "Vulkan timeline semaphores/descriptor indexing missing for VKD3D; downgraded to DXVK."
            d3dWrapper = D3dWrapperMode.DXVK_LEGACY_ASYNC
        }

        if (snapshot.memory.isLowRamClass) {
            warnings += "Low-RAM budget (${snapshot.memory.memTotalMiB} MiB total / ${snapshot.memory.memAvailableMiB} MiB free): bounded shader cache to ${snapshot.memory.recommendedShaderCacheCapMiB} MiB."
        }

        val cpuMaskHex = ov.cpuAffinityMaskHex ?: snapshot.cpu.recommendedPerformanceMaskHex
        val wineDllOverrides = buildWineDllOverrides(d3dWrapper)
        val env = buildEnvironmentMap(
            game = game,
            snapshot = snapshot,
            backend = backend,
            driver = driver,
            d3dWrapper = d3dWrapper,
            cpuMaskHex = cpuMaskHex,
            turnipPath = turnipComponent?.installPath,
            dxvkPath = dxvkComponent?.installPath,
            vkd3dPath = vkd3dComponent?.installPath,
            wineDllOverrides = wineDllOverrides
        )

        val cmd = if (backend == LaunchBackend.RENPY_NATIVE) {
            buildRenpyNativeCommand(game, ov)
        } else {
            buildWineDirectLaunchCommand(game, backend, ov, cpuMaskHex)
        }

        ResolvedLaunchProfile(
            gameId = game.id,
            chosenBackend = backend,
            fallbackBackend = fallback,
            chosenDriver = driver,
            chosenD3dWrapper = d3dWrapper,
            resolutionWidth = ov.width,
            resolutionHeight = ov.height,
            fpsCap = ov.fpsCap,
            cpuAffinityMaskHex = cpuMaskHex,
            commandArgs = cmd,
            env = env,
            warnings = warnings,
            wineDllOverrides = wineDllOverrides,
            generatedAtEpochMs = System.currentTimeMillis()
        )
    }

    /**
     * Full 5-stage launch entry point.
     */
    fun launch(game: GameEntry, forceFallbackWine: Boolean = false) {
        if (_state.value is LaunchState.Running || _state.value is LaunchState.Starting) {
            Log.w(tag, "Launch already active; ignoring duplicate trigger")
            return
        }

        scope.launch {
            try {
                // Stage 1/2: Auto-Provision folders & symlinks first
                _state.value = LaunchState.Provisioning(game.title)
                val provisionedGame = gameScanner.provisionGameFolders(game)
                    .copy(lastPlayedEpochMs = System.currentTimeMillis())
                gameScanner.saveGameProfile(provisionedGame)

                // Stage 3: Profile hardware & resolve environment JSON
                _state.value = LaunchState.ResolvingProfile(provisionedGame.title)
                val snapshot = hardwareProfiler.profile()
                val overrideBackend = if (forceFallbackWine) {
                    resolveWineBackendForPe(provisionedGame.peMetadata)
                } else null
                val profile = resolveProfile(provisionedGame, snapshot, overrideBackend)
                persistLaunchProfile(provisionedGame, profile)

                // Acquire container lock + WakeLock
                acquireContainerLock()
                acquireWakeLock()

                // Stage 4: Execute chosen branch
                executeWithOptionalFallback(provisionedGame, snapshot, profile, isFallback = forceFallbackWine)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e(tag, "Launch failure", t)
                teardown("Launch error: ${t.message}")
                _state.value = LaunchState.Failed(
                    message = t.message ?: "Unknown launch error",
                    logPath = File(game.rootDir, "DroidExe/logs/latest.log").absolutePath
                )
            }
        }
    }

    private suspend fun executeWithOptionalFallback(
        game: GameEntry,
        snapshot: HardwareSnapshot,
        profile: ResolvedLaunchProfile,
        isFallback: Boolean
    ) {
        _state.value = LaunchState.Starting(game.title, profile.chosenBackend, profile.chosenDriver)
        val logFile = File(game.rootDir, "DroidExe/logs/latest.log").apply {
            parentFile?.mkdirs()
            writeText("=== DroidExe Launch Log ===\n${json.encodeToString(profile)}\n\n")
        }

        socketDir.mkdirs()

        // Start headless X11/SHM display compositor for Wine/PRoot launches
        if (profile.chosenBackend != LaunchBackend.RENPY_NATIVE) {
            startHeadlessCompositor(profile.resolutionWidth, profile.resolutionHeight, logFile)
        }

        val pb = ProcessBuilder(profile.commandArgs)
            .directory(File(game.rootDir))
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(logFile))
        pb.environment().putAll(profile.env)

        val process = pb.start()
        activeProcess = process
        activePid = extractUnixPid(process)

        // Pin process tree to big+prime cores (e.g., 0xF0 = cores 4-7 on SD855)
        val mask = profile.cpuAffinityMaskHex.removePrefix("0x").toLongOrNull(16) ?: 0xF0L
        if (activePid > 0) {
            NativeBridge.setPidAffinity(activePid, mask)
        }

        _state.value = LaunchState.Running(profile, activePid, isFallback)
        startWatchdog(game, snapshot, profile, logFile)

        val startupWindowStart = System.currentTimeMillis()
        val exitCode = process.waitFor()
        val ranMs = System.currentTimeMillis() - startupWindowStart

        // Automatic fallback: Ren'Py Native failed early -> seamlessly relaunch under Wine
        if (exitCode != 0 &&
            profile.chosenBackend == LaunchBackend.RENPY_NATIVE &&
            profile.fallbackBackend != null &&
            ranMs < 15_000L &&
            !isFallback
        ) {
            Log.w(tag, "Ren'Py native exited with $exitCode after ${ranMs}ms; falling back to ${profile.fallbackBackend}")
            _state.value = LaunchState.FallingBack(
                reason = "Native Ren'Py runtime exited early (code $exitCode)",
                nextBackend = profile.fallbackBackend
            )
            cleanupProcessesOnly()
            val wineProfile = resolveProfile(game, snapshot, forceBackend = profile.fallbackBackend)
            persistLaunchProfile(game, wineProfile)
            executeWithOptionalFallback(game, snapshot, wineProfile, isFallback = true)
            return
        }

        // Automatic driver fallback: Turnip failed early -> retry once with system Adreno Vulkan ICD
        if (exitCode != 0 &&
            profile.chosenDriver == GraphicsDriverMode.TURNIP_FORCE &&
            game.overrides.driverMode == GraphicsDriverMode.AUTO_TURNIP_PREFERRED &&
            ranMs < 10_000L &&
            !isFallback
        ) {
            Log.w(tag, "Turnip ICD exited with $exitCode; retrying with system Vulkan ICD")
            _state.value = LaunchState.FallingBack(
                reason = "Turnip driver probe failed (code $exitCode); switching to system Vulkan ICD",
                nextBackend = profile.chosenBackend
            )
            cleanupProcessesOnly()
            val fallbackGame = game.copy(overrides = game.overrides.copy(driverMode = GraphicsDriverMode.SYSTEM_VULKAN))
            val fallbackProfile = resolveProfile(fallbackGame, snapshot, forceBackend = profile.chosenBackend)
            executeWithOptionalFallback(fallbackGame, snapshot, fallbackProfile, isFallback = true)
            return
        }

        teardown("Process exited (code $exitCode)")
        if (exitCode != 0) {
            _state.value = LaunchState.Failed("Exited with code $exitCode", logFile.absolutePath)
        } else {
            _state.value = LaunchState.Idle
        }
    }

    /**
     * Stage 5: Stop & Clean Teardown.
     * Flushes caches, terminates process groups, unlinks temp IPC sockets, releases WakeLock/flock.
     */
    fun stop(reason: String = "Stopped by user") {
        scope.launch {
            teardown(reason)
            _state.value = LaunchState.Idle
        }
    }

    private fun startHeadlessCompositor(width: Int, height: Int, logFile: File) {
        val xsrvBin = File(nativeLibDir, "libdroidexe_xsrv.so")
        if (!xsrvBin.exists()) {
            Log.w(tag, "libdroidexe_xsrv.so not bundled yet; skipping external X server spawn")
            return
        }
        val socketPath = File(socketDir, "X0")
        if (socketPath.exists()) socketPath.delete()

        val cmd = listOf(
            xsrvBin.absolutePath,
            ":0",
            "-screen", "0", "${width}x${height}x32",
            "-nolisten", "tcp",
            "-noreset",
            "-shm"
        )
        activeDisplayProcess = ProcessBuilder(cmd)
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(logFile))
            .apply { environment()["TMPDIR"] = socketDir.absolutePath }
            .start()
    }

    private fun buildRenpyNativeCommand(game: GameEntry, ov: GameOverrides): List<String> {
        val pyBinDir = if (game.engine == EngineType.RENPY_PY2) {
            File(runtimeRoot, "renpy_py2/bin/python")
        } else {
            File(runtimeRoot, "renpy_py3/bin/python3")
        }
        val entryScript = File(game.rootDir, "renpy/main.py")
        return buildList {
            add(pyBinDir.absolutePath)
            add(if (entryScript.exists()) entryScript.absolutePath else game.entryExecutable)
            add("--basedir")
            add(game.rootDir)
            if (ov.customArgs.isNotBlank()) addAll(ov.customArgs.split(" ").filter { it.isNotBlank() })
        }
    }

    private fun buildWineDirectLaunchCommand(
        game: GameEntry,
        backend: LaunchBackend,
        ov: GameOverrides,
        cpuMaskHex: String
    ): List<String> {
        val prootBin = File(nativeLibDir, "libproot.so").absolutePath
        val rootfsDir = File(runtimeRoot, "rootfs_arm64").absolutePath
        val wineBin = when (backend) {
            LaunchBackend.WINE_BOX86 -> "/opt/wine/bin/wine"
            LaunchBackend.WINE_WOW64 -> "/opt/wine-wow64/bin/wine"
            else -> "/opt/wine/bin/wine64"
        }
        val translatorBin = when (backend) {
            LaunchBackend.WINE_BOX86 -> "/usr/local/bin/box86"
            else -> "/usr/local/bin/box64"
        }

        // Map game directory into /mnt/game inside PRoot container
        val relExe = File(game.entryExecutable).name
        val wineExePath = "Z:\\mnt\\game\\$relExe"
        val resFlag = "${ov.width}x${ov.height}"

        val gameArgs = buildList {
            if (game.engine == EngineType.UNITY_MONO || game.engine == EngineType.UNITY_IL2CPP) {
                add("-force-d3d11")
                add("-screen-fullscreen"); add("1")
                add("-popupwindow")
                add("-screen-width"); add(ov.width.toString())
                add("-screen-height"); add(ov.height.toString())
            }
            if (ov.customArgs.isNotBlank()) {
                addAll(ov.customArgs.split(" ").filter { it.isNotBlank() })
            }
        }

        val cpuRange = maskHexToTasksetRange(cpuMaskHex)
        val innerCommand = buildList {
            add("taskset")
            add("-c"); add(cpuRange)
            add(translatorBin)
            add(wineBin)
            if (!ov.enableDesktopShell) {
                // GameHub-style instant fullscreen direct launch
                add("explorer")
                add("/desktop=DroidExe,$resFlag")
            }
            add(wineExePath)
            addAll(gameArgs)
        }

        return listOf(
            prootBin,
            "--kill-on-exit",
            "-0",
            "-r", rootfsDir,
            "-b", "/dev",
            "-b", "/proc",
            "-b", "/sys",
            "-b", "${game.rootDir}:/mnt/game",
            "-b", "${socketDir.absolutePath}:/tmp/.X11-unix",
            "-w", "/mnt/game",
            "/usr/bin/env"
        ) + innerCommand
    }

    private fun buildEnvironmentMap(
        game: GameEntry,
        snapshot: HardwareSnapshot,
        backend: LaunchBackend,
        driver: GraphicsDriverMode,
        d3dWrapper: D3dWrapperMode,
        cpuMaskHex: String,
        turnipPath: String?,
        dxvkPath: String?,
        vkd3dPath: String?,
        wineDllOverrides: String
    ): Map<String, String> = linkedMapOf<String, String>().apply {
        val shaderCacheDir = File(game.rootDir, "DroidExe/shader_cache").apply { mkdirs() }
        val winePrefixDir = File(context.filesDir, "droidexe/wineprefix_default").apply { mkdirs() }

        put("HOME", "/root")
        put("DISPLAY", ":0")
        put("TMPDIR", socketDir.absolutePath)
        put("PROOT_LOADER", File(nativeLibDir, "libproot_loader.so").absolutePath)
        put("PROOT_TMP_DIR", socketDir.absolutePath)
        put("WINEPREFIX", winePrefixDir.absolutePath)
        put("WINEESYNC", "1")
        // Note: Wine uses WINEDEBUG (not WINEDBG). Silences fixme spam to protect RAM & eMMC I/O.
        put("WINEDEBUG", "fixme-all")
        put("WINEDLLOVERRIDES", wineDllOverrides)
        put("PULSE_SERVER", "unix:${socketDir.absolutePath}/pulse")

        // Memory-safe bounded DXVK / Vulkan caches (calibrated for 5.4 GiB usable RAM)
        put("DXVK_STATE_CACHE", "1")
        put("DXVK_STATE_CACHE_PATH", shaderCacheDir.absolutePath)
        put("DXVK_CONFIG", "dxgi.maxFrameRate=${game.overrides.fpsCap};d3d11.maxTessFactor=8")
        put("MESA_SHADER_CACHE_MAX_SIZE", "${snapshot.memory.recommendedShaderCacheCapMiB}M")
        put("VKD3D_CONFIG", "no_upload_hvv")
        put("VKD3D_SHADER_CACHE_PATH", shaderCacheDir.absolutePath)

        // Graphics ICD override
        when (driver) {
            GraphicsDriverMode.TURNIP_FORCE -> {
                val icdJson = turnipPath?.let { File(it, "freedreno_icd.aarch64.json").absolutePath }
                    ?: "/usr/share/vulkan/icd.d/freedreno_icd.aarch64.json"
                put("VK_ICD_FILENAMES", icdJson)
                put("MESA_LOADER_DRIVER_OVERRIDE", "turnip")
                put("TU_DEBUG", "noconform,sysmem") // Safer memory profile on Adreno 640
            }
            GraphicsDriverMode.ZINK_GL -> {
                put("MESA_LOADER_DRIVER_OVERRIDE", "zink")
                put("GALLIUM_DRIVER", "zink")
            }
            GraphicsDriverMode.VIRGL_GL -> {
                put("GALLIUM_DRIVER", "virpipe")
                put("VIRGL_NO_READBACK", "1")
            }
            GraphicsDriverMode.SYSTEM_VULKAN, GraphicsDriverMode.AUTO_TURNIP_PREFERRED -> {
                put("VK_ICD_FILENAMES", "/usr/share/vulkan/icd.d/android_icd.json")
            }
        }

        // Box64 / Box86 tuning presets
        when (game.overrides.box64Preset) {
            Box64Preset.STABILITY -> {
                put("BOX64_DYNAREC_SAFEFLAGS", "2")
                put("BOX64_DYNAREC_FASTNAN", "0")
                put("BOX64_DYNAREC_FASTROUND", "0")
                put("BOX64_DYNAREC_STRONGMEM", "2")
                put("BOX64_DYNAREC_BIGBLOCK", "0")
            }
            Box64Preset.COMPATIBILITY -> {
                put("BOX64_DYNAREC_SAFEFLAGS", "1")
                put("BOX64_DYNAREC_FASTNAN", "1")
                put("BOX64_DYNAREC_FASTROUND", "1")
                put("BOX64_DYNAREC_STRONGMEM", "1")
                put("BOX64_DYNAREC_BIGBLOCK", "1")
            }
            Box64Preset.PERFORMANCE -> {
                put("BOX64_DYNAREC_SAFEFLAGS", "0")
                put("BOX64_DYNAREC_FASTNAN", "1")
                put("BOX64_DYNAREC_FASTROUND", "1")
                put("BOX64_DYNAREC_STRONGMEM", "0")
                put("BOX64_DYNAREC_BIGBLOCK", "3")
                put("BOX64_DYNAREC_WAIT", "0")
            }
            Box64Preset.UNITY_TUNED -> {
                put("BOX64_DYNAREC_SAFEFLAGS", "1")
                put("BOX64_DYNAREC_STRONGMEM", "1")
                put("BOX64_DYNAREC_BIGBLOCK", "1")
                put("BOX64_DYNAREC_CALLRET", "1")
                put("BOX64_DYNAREC_WEAKBARRIER", "1")
                put("MONO_THREADS_PER_CPU", "2")
                put("GC_NPROCS", "2")
                put("UNITY_DISABLE_CRASH_REPORTING", "1")
            }
        }
        put("BOX64_NOBANNER", "1")
        put("BOX64_LOG", "0")

        // Ren'Py Native environment variables
        if (backend == LaunchBackend.RENPY_NATIVE) {
            put("RENPY_SAVEDIR", File(game.rootDir, "game/saves").absolutePath)
            put("RENPY_DATA_DIR", File(game.rootDir, "DroidExe/renpy_data").absolutePath)
            put("RENPY_RENDERER", "gles2")
            put("RENPY_PERFORMANCE_TEST", "0")
        }

        // Custom per-game overrides always win last
        dxvkPath?.let { put("DROIDEXE_DXVK_DIR", it) }
        vkd3dPath?.let { put("DROIDEXE_VKD3D_DIR", it) }
        put("DROIDEXE_CPU_MASK", cpuMaskHex)
        put("DROIDEXE_D3D_WRAPPER", d3dWrapper.name)
        putAll(game.overrides.customEnv)
    }

    private fun buildWineDllOverrides(wrapper: D3dWrapperMode): String = when (wrapper) {
        D3dWrapperMode.DXVK_LATEST, D3dWrapperMode.DXVK_LEGACY_ASYNC ->
            "d3d9,d3d10core,d3d11,dxgi=n;d3d12=b;mscoree,mshtml="
        D3dWrapperMode.VKD3D_PROTON ->
            "d3d12,d3d12core,dxgi,d3d11,d3d10core,d3d9=n;mscoree,mshtml="
        D3dWrapperMode.D8VK ->
            "d3d8,d3d9,dxgi=n;mscoree,mshtml="
        D3dWrapperMode.CNC_DDRAW ->
            "ddraw=n,b;mscoree,mshtml="
        D3dWrapperMode.WINED3D_GL, D3dWrapperMode.AUTO ->
            "d3d9,d3d10core,d3d11,dxgi=b;mscoree,mshtml="
    }

    private fun resolveWineBackendForPe(pe: PeMetadata?): LaunchBackend = when (pe?.arch) {
        PeArchitecture.X86_32 -> LaunchBackend.WINE_BOX86
        PeArchitecture.X86_64 -> LaunchBackend.WINE_BOX64
        else -> LaunchBackend.WINE_BOX64
    }

    private fun maskHexToTasksetRange(maskHex: String): String {
        val mask = maskHex.removePrefix("0x").toLongOrNull(16) ?: 0xF0L
        val cores = (0 until 16).filter { ((mask shr it) and 1L) == 1L }
        return if (cores.isEmpty()) "4-7" else cores.joinToString(",")
    }

    private fun startWatchdog(
        game: GameEntry,
        snapshot: HardwareSnapshot,
        profile: ResolvedLaunchProfile,
        logFile: File
    ) {
        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            while (isActive && activeProcess?.isAlive == true) {
                val mem = hardwareProfiler.parseMemoryProfile()
                val temp = hardwareProfiler.readSoCThermalCelsius()
                val oomWarn = mem.memAvailableMiB < snapshot.memory.oomKillGuardMiB
                _telemetry.value = TelemetrySnapshot(
                    fps = if (oomWarn) 0f else game.overrides.fpsCap.toFloat(),
                    ramUsedMiB = (mem.memTotalMiB - mem.memAvailableMiB).coerceAtLeast(0L),
                    ramTotalMiB = mem.memTotalMiB,
                    ramAvailableMiB = mem.memAvailableMiB,
                    thermalCelsius = temp,
                    activeBackendLabel = profile.chosenBackend.name,
                    activeDriverLabel = profile.chosenDriver.name,
                    cpuMaskHex = profile.cpuAffinityMaskHex,
                    oomWarning = oomWarn
                )
                if (mem.memAvailableMiB < 180L) {
                    logFile.appendText("\n[WATCHDOG] Critical low RAM (${mem.memAvailableMiB} MiB free) — trimming shader cache.\n")
                    trimOldShaderCache(File(game.rootDir, "DroidExe/shader_cache"), maxBytes = 64L * 1024 * 1024)
                }
                delay(1500L)
            }
        }
    }

    private fun teardown(reason: String) {
        _state.value = LaunchState.Stopping(reason)
        watchdogJob?.cancel()
        cleanupProcessesOnly()
        releaseContainerLock()
        releaseWakeLock()
        // Unlink transient IPC sockets
        socketDir.listFiles()?.forEach { file ->
            if (file.name.startsWith("X") || file.name.contains("pulse")) {
                runCatching { file.delete() }
            }
        }
    }

    private fun cleanupProcessesOnly() {
        if (activePid > 0) {
            NativeBridge.killProcessGroup(activePid, graceMs = 1200)
        }
        runCatching { activeProcess?.destroyForcibly() }
        runCatching { activeDisplayProcess?.destroyForcibly() }
        activeProcess = null
        activeDisplayProcess = null
        activePid = -1
    }

    private fun trimOldShaderCache(dir: File, maxBytes: Long) {
        val files = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= maxBytes) break
            total -= f.length()
            runCatching { f.delete() }
        }
    }

    private fun persistLaunchProfile(game: GameEntry, profile: ResolvedLaunchProfile) {
        runCatching {
            val out = File(game.rootDir, "DroidExe/last_launch_profile.json")
            out.parentFile?.mkdirs()
            out.writeText(json.encodeToString(profile))
        }
    }

    private fun acquireContainerLock() {
        val lockFile = File(context.cacheDir, "droidexe_container.lock")
        containerLockFile = RandomAccessFile(lockFile, "rw")
        containerLock = containerLockFile?.channel?.tryLock()
    }

    private fun releaseContainerLock() {
        runCatching { containerLock?.release() }
        runCatching { containerLockFile?.close() }
        containerLock = null
        containerLockFile = null
    }

    private fun acquireWakeLock() {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DroidExe:ContainerWakeLock").apply {
            acquire(6 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    private fun extractUnixPid(process: Process): Int {
        return runCatching {
            val field = process.javaClass.getDeclaredField("pid")
            field.isAccessible = true
            field.getInt(process)
        }.getOrDefault(-1)
    }
}
