package com.droidexe.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.droidexe.app.model.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GameDetailSheet(
    game: GameEntry,
    resolvedProfile: ResolvedLaunchProfile?,
    onDismiss: () -> Unit,
    onUpdateOverrides: (GameEntry) -> Unit,
    onProvisionFolders: (GameEntry) -> Unit,
    onLaunchDirect: (GameEntry) -> Unit,
    onLaunchWineFallback: (GameEntry) -> Unit
) {
    var draft by remember(game) { mutableStateOf(game.overrides) }
    var showEnvJson by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
        dragHandle = { BottomSheetDefaults.DragHandle() }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(game.title, style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "${game.engine.name} · ${game.peMetadata?.arch?.name ?: game.renpyVersion ?: "N/A"}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                FilledTonalIconButton(
                    onClick = { onProvisionFolders(game) },
                    modifier = Modifier.testTag("provision_folders_button")
                ) {
                    Icon(Icons.Rounded.CreateNewFolder, contentDescription = "Auto-provision folders")
                }
            }

            if (game.hasWindowsNativeBlockers) {
                Surface(
                    color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f))
                ) {
                    Text(
                        "Native Windows blockers detected (${game.blockerFiles.joinToString(", ").take(90)}). Auto-routing to Wine direct launch.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            // Backend Selector
            OptionRow(
                title = "Execution Backend",
                options = LaunchBackend.entries,
                selected = draft.backend,
                label = { it.name.replace('_', ' ') },
                onSelect = { draft = draft.copy(backend = it); onUpdateOverrides(game.copy(overrides = draft)) }
            )

            // Driver Selector
            OptionRow(
                title = "Graphics Driver / ICD",
                options = GraphicsDriverMode.entries,
                selected = draft.driverMode,
                label = { it.name.replace('_', ' ') },
                onSelect = { draft = draft.copy(driverMode = it); onUpdateOverrides(game.copy(overrides = draft)) }
            )

            // D3D Wrapper
            OptionRow(
                title = "D3D → Vulkan Wrapper",
                options = D3dWrapperMode.entries,
                selected = draft.d3dWrapper,
                label = { it.name.replace('_', ' ') },
                onSelect = { draft = draft.copy(d3dWrapper = it); onUpdateOverrides(game.copy(overrides = draft)) }
            )

            // Box64 Preset
            OptionRow(
                title = "Box64 Dynarec Preset",
                options = Box64Preset.entries,
                selected = draft.box64Preset,
                label = { it.name.replace('_', ' ') },
                onSelect = { draft = draft.copy(box64Preset = it); onUpdateOverrides(game.copy(overrides = draft)) }
            )

            // Resolution quick chips
            val resolutions = listOf(960 to 540, 1280 to 720, 1600 to 900, 1920 to 1080)
            OptionRow(
                title = "Render Resolution",
                options = resolutions,
                selected = draft.width to draft.height,
                label = { "${it.first}×${it.second}" },
                onSelect = { (w, h) ->
                    draft = draft.copy(width = w, height = h)
                    onUpdateOverrides(game.copy(overrides = draft))
                }
            )

            // Desktop Shell Toggle (Off = GameHub direct launch)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Boot Windows Desktop Shell", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Off = GameHub instant fullscreen direct launch",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = draft.enableDesktopShell,
                    onCheckedChange = {
                        draft = draft.copy(enableDesktopShell = it)
                        onUpdateOverrides(game.copy(overrides = draft))
                    }
                )
            }

            // Custom Launch Args
            OutlinedTextField(
                value = draft.customArgs,
                onValueChange = {
                    draft = draft.copy(customArgs = it)
                    onUpdateOverrides(game.copy(overrides = draft))
                },
                label = { Text("Extra Launch Arguments") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            // Resolved Launch Env Preview
            TextButton(onClick = { showEnvJson = !showEnvJson }) {
                Icon(if (showEnvJson) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = null)
                Spacer(Modifier.width(4.dp))
                Text(if (showEnvJson) "Hide Resolved Environment" else "Inspect Resolved Environment")
            }

            if (showEnvJson && resolvedProfile != null) {
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            "CPU Mask: ${resolvedProfile.cpuAffinityMaskHex} · Backend: ${resolvedProfile.chosenBackend}",
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            "WINEDLLOVERRIDES=${resolvedProfile.wineDllOverrides}",
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.labelMedium
                        )
                        resolvedProfile.warnings.forEach { w ->
                            Text("⚠ $w", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }

            // Primary Launch Actions
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (game.engine == EngineType.RENPY_PY2 || game.engine == EngineType.RENPY_PY3) {
                    OutlinedButton(
                        onClick = { onLaunchWineFallback(game.copy(overrides = draft)) },
                        modifier = Modifier.weight(1f).heightIn(min = 50.dp).testTag("launch_wine_fallback_button")
                    ) { Text("WINE FALLBACK") }
                }
                Button(
                    onClick = { onLaunchDirect(game.copy(overrides = draft)) },
                    modifier = Modifier.weight(1f).heightIn(min = 50.dp).testTag("sheet_play_button")
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("LAUNCH", fontWeight = FontWeight.Black)
                }
            }
        }
    }
}

@Composable
private fun <T> OptionRow(
    title: String,
    options: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            options.forEach { opt ->
                FilterChip(
                    selected = opt == selected,
                    onClick = { onSelect(opt) },
                    label = { Text(label(opt), style = MaterialTheme.typography.labelMedium) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }
    }
}
