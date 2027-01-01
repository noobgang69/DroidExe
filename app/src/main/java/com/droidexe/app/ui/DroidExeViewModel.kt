package com.droidexe.app.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.droidexe.app.core.*
import com.droidexe.app.model.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.io.File

class DroidExeViewModel(app: Application) : AndroidViewModel(app) {
    val hardwareProfiler = HardwareProfiler(app)
    val gameScanner = GameScanner(app)
    val componentManager = ComponentManager(app)
    val orchestrator = LaunchOrchestrator(app, hardwareProfiler, gameScanner, componentManager)

    private val _themeMode = MutableStateFlow(ThemeMode.DARK_AMOLED)
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    private val _games = MutableStateFlow<List<GameEntry>>(emptyList())
    val games: StateFlow<List<GameEntry>> = _games.asStateFlow()

    private val _hardware = MutableStateFlow<HardwareSnapshot?>(null)
    val hardware: StateFlow<HardwareSnapshot?> = _hardware.asStateFlow()

    private val _releases = MutableStateFlow<List<UpstreamRelease>>(emptyList())
    val releases: StateFlow<List<UpstreamRelease>> = _releases.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _selectedProfilePreview = MutableStateFlow<ResolvedLaunchProfile?>(null)
    val selectedProfilePreview: StateFlow<ResolvedLaunchProfile?> = _selectedProfilePreview.asStateFlow()

    init {
        viewModelScope.launch {
            componentManager.ensureBundledRuntimesExtracted()
            _hardware.value = hardwareProfiler.profile()
            rescanLibrary()
        }
    }

    fun cycleTheme() {
        _themeMode.value = when (_themeMode.value) {
            ThemeMode.DARK_AMOLED -> ThemeMode.LIGHT
            ThemeMode.LIGHT -> ThemeMode.SYSTEM_DEFAULT
            ThemeMode.SYSTEM_DEFAULT -> ThemeMode.DARK_AMOLED
        }
    }

    fun rescanLibrary() {
        viewModelScope.launch {
            _isScanning.value = true
            val roots = listOf(
                File("/storage/emulated/0/DroidExe/Games"),
                File("/storage/emulated/0/Download/Games"),
                File(getApplication<Application>().getExternalFilesDir(null), "Games")
            )
            _games.value = gameScanner.scanLibrary(roots)
            _hardware.value = hardwareProfiler.profile()
            _isScanning.value = false
        }
    }

    fun previewProfileFor(game: GameEntry) {
        viewModelScope.launch {
            val snap = _hardware.value ?: hardwareProfiler.profile().also { _hardware.value = it }
            _selectedProfilePreview.value = orchestrator.resolveProfile(game, snap)
        }
    }

    fun updateGameOverrides(updated: GameEntry) {
        gameScanner.saveGameProfile(updated)
        _games.value = _games.value.map { if (it.id == updated.id) updated else it }
        previewProfileFor(updated)
    }

    fun provisionFolders(game: GameEntry) {
        viewModelScope.launch {
            val updated = gameScanner.provisionGameFolders(game)
            _games.value = _games.value.map { if (it.id == updated.id) updated else it }
        }
    }

    fun importVulkanReport(uri: Uri) {
        viewModelScope.launch {
            val dest = File(getApplication<Application>().filesDir, "droidexe/vulkan_report.json").apply {
                parentFile?.mkdirs()
            }
            getApplication<Application>().contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { out -> input.copyTo(out) }
            }
            _hardware.value = hardwareProfiler.profile(dest.absolutePath)
        }
    }

    fun fetchUpstreamReleases() {
        viewModelScope.launch { _releases.value = componentManager.fetchUpstreamReleases() }
    }

    fun installRelease(release: UpstreamRelease) {
        viewModelScope.launch { componentManager.downloadAndInstall(release) }
    }

    fun importLocalComponent(uri: Uri) {
        viewModelScope.launch { componentManager.importLocalComponent(uri) }
    }
}
