package com.droidexe.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.droidexe.app.model.GameEntry
import com.droidexe.app.runtime.RuntimeActivity
import com.droidexe.app.ui.*
import com.droidexe.app.ui.theme.DroidExeTheme
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class MainActivity : ComponentActivity() {
    private val vm by viewModels<DroidExeViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            val themeMode by vm.themeMode.collectAsStateWithLifecycle()
            val games by vm.games.collectAsStateWithLifecycle()
            val hardware by vm.hardware.collectAsStateWithLifecycle()
            val isScanning by vm.isScanning.collectAsStateWithLifecycle()
            val installed by vm.componentManager.components.collectAsStateWithLifecycle()
            val releases by vm.releases.collectAsStateWithLifecycle()
            val busyProgress by vm.componentManager.busyProgress.collectAsStateWithLifecycle()
            val profilePreview by vm.selectedProfilePreview.collectAsStateWithLifecycle()

            var selectedGame by remember { mutableStateOf<GameEntry?>(null) }
            var showComponents by remember { mutableStateOf(false) }

            val hasAllFiles = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Environment.isExternalStorageManager()
            } else true

            val vulkanPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) vm.importVulkanReport(uri)
            }
            val componentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) vm.importLocalComponent(uri)
            }

            DroidExeTheme(themeMode = themeMode) {
                MainScreen(
                    games = games,
                    hardware = hardware,
                    themeMode = themeMode,
                    hasStoragePermission = hasAllFiles,
                    isScanning = isScanning,
                    onRequestStoragePermission = { openAllFilesSettings() },
                    onCycleTheme = vm::cycleTheme,
                    onRescanLibrary = vm::rescanLibrary,
                    onOpenComponents = { showComponents = true },
                    onImportVulkanReport = { vulkanPicker.launch(arrayOf("application/json", "*/*")) },
                    onSelectGame = { g ->
                        selectedGame = g
                        vm.previewProfileFor(g)
                    },
                    onLaunchGame = { g -> startRuntimeActivity(g, forceFallbackWine = false) }
                )

                selectedGame?.let { g ->
                    GameDetailSheet(
                        game = g,
                        resolvedProfile = profilePreview,
                        onDismiss = { selectedGame = null },
                        onUpdateOverrides = { updated ->
                            selectedGame = updated
                            vm.updateGameOverrides(updated)
                        },
                        onProvisionFolders = vm::provisionFolders,
                        onLaunchDirect = { target ->
                            selectedGame = null
                            startRuntimeActivity(target, forceFallbackWine = false)
                        },
                        onLaunchWineFallback = { target ->
                            selectedGame = null
                            startRuntimeActivity(target, forceFallbackWine = true)
                        }
                    )
                }

                if (showComponents) {
                    ComponentManagerSheet(
                        installed = installed,
                        releases = releases,
                        busyProgress = busyProgress,
                        onDismiss = { showComponents = false },
                        onFetchUpdates = vm::fetchUpstreamReleases,
                        onInstallRelease = vm::installRelease,
                        onImportLocal = { componentPicker.launch(arrayOf("*/*")) },
                        onSetActive = vm.componentManager::setActiveComponent,
                        onDelete = vm.componentManager::deleteComponent
                    )
                }
            }
        }
    }

    private fun openAllFilesSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val intent = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }
    }

    private fun startRuntimeActivity(game: GameEntry, forceFallbackWine: Boolean) {
        val intent = Intent(this, RuntimeActivity::class.java).apply {
            putExtra(RuntimeActivity.EXTRA_GAME_JSON, Json.encodeToString(game))
            putExtra(RuntimeActivity.EXTRA_FORCE_WINE, forceFallbackWine)
        }
        startActivity(intent)
    }
}
