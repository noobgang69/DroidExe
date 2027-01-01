package com.droidexe.app.ui

import android.content.res.Configuration
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.droidexe.app.model.*
import kotlinx.coroutines.launch

@Composable
fun MainScreen(
    games: List<GameEntry>,
    hardware: HardwareSnapshot?,
    themeMode: ThemeMode,
    hasStoragePermission: Boolean,
    isScanning: Boolean,
    onRequestStoragePermission: () -> Unit,
    onCycleTheme: () -> Unit,
    onRescanLibrary: () -> Unit,
    onOpenComponents: () -> Unit,
    onImportVulkanReport: () -> Unit,
    onSelectGame: (GameEntry) -> Unit,
    onLaunchGame: (GameEntry) -> Unit
) {
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            DroidExeTopBar(
                hardware = hardware,
                themeMode = themeMode,
                isScanning = isScanning,
                onCycleTheme = onCycleTheme,
                onRescan = onRescanLibrary,
                onOpenComponents = onOpenComponents,
                onImportVulkanReport = onImportVulkanReport
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (!hasStoragePermission) {
                StoragePermissionBanner(onGrantClick = onRequestStoragePermission)
            }

            if (games.isEmpty()) {
                EmptyLibraryState(
                    isScanning = isScanning,
                    onRescan = onRescanLibrary,
                    onOpenComponents = onOpenComponents
                )
            } else if (isLandscape) {
                GameHubLandscapeCarousel(
                    games = games,
                    hardware = hardware,
                    onSelectGame = onSelectGame,
                    onLaunchGame = onLaunchGame
                )
            } else {
                PortraitLibraryGrid(
                    games = games,
                    onSelectGame = onSelectGame,
                    onLaunchGame = onLaunchGame,
                    onOpenComponents = onOpenComponents,
                    onImportVulkanReport = onImportVulkanReport,
                    onRescan = onRescanLibrary
                )
            }
        }
    }
}

@Composable
private fun DroidExeTopBar(
    hardware: HardwareSnapshot?,
    themeMode: ThemeMode,
    isScanning: Boolean,
    onCycleTheme: () -> Unit,
    onRescan: () -> Unit,
    onOpenComponents: () -> Unit,
    onImportVulkanReport: () -> Unit
) {
    val themeIcon = when (themeMode) {
        ThemeMode.DARK_AMOLED -> Icons.Rounded.DarkMode
        ThemeMode.LIGHT -> Icons.Rounded.LightMode
        ThemeMode.SYSTEM_DEFAULT -> Icons.Rounded.BrightnessAuto
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "DROID",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "EXE",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(10.dp))
                hardware?.let { hw ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Text(
                            text = "${hw.cpu.recommendedPerformanceMaskHex} · ${hw.memory.memAvailableMiB}MB",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }
            hardware?.let { hw ->
                Text(
                    text = "${hw.vulkan.deviceName} · VK ${hw.vulkan.apiVersion}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                onClick = onImportVulkanReport,
                modifier = Modifier.testTag("import_vulkan_button")
            ) {
                Icon(Icons.Outlined.Memory, contentDescription = "Import vulkan_report.json")
            }
            IconButton(
                onClick = onOpenComponents,
                modifier = Modifier.testTag("component_manager_button")
            ) {
                Icon(Icons.Outlined.Extension, contentDescription = "Component Manager")
            }
            IconButton(
                onClick = onRescan,
                modifier = Modifier.testTag("rescan_library_button")
            ) {
                if (isScanning) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Rescan library")
                }
            }
            IconButton(
                onClick = onCycleTheme,
                modifier = Modifier.testTag("theme_switcher_button")
            ) {
                Icon(themeIcon, contentDescription = "Switch theme ($themeMode)")
            }
        }
    }
}

@Composable
private fun PortraitLibraryGrid(
    games: List<GameEntry>,
    onSelectGame: (GameEntry) -> Unit,
    onLaunchGame: (GameEntry) -> Unit,
    onOpenComponents: () -> Unit,
    onImportVulkanReport: () -> Unit,
    onRescan: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        // Quick tools strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            QuickToolPill("Scan", Icons.Rounded.FolderOpen, Modifier.weight(1f), onRescan)
            QuickToolPill("Drivers", Icons.Rounded.Tune, Modifier.weight(1f), onOpenComponents)
            QuickToolPill("VK JSON", Icons.Rounded.DataObject, Modifier.weight(1f), onImportVulkanReport)
        }

        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 156.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            items(games, key = { it.id }) { game ->
                PortraitGameCard(
                    game = game,
                    onClick = { onSelectGame(game) },
                    onPlayClick = { onLaunchGame(game) }
                )
            }
        }
    }
}

@Composable
private fun PortraitGameCard(
    game: GameEntry,
    onClick: () -> Unit,
    onPlayClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag("game_card_${game.id}"),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 10f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(
                                MaterialTheme.colorScheme.primaryContainer,
                                MaterialTheme.colorScheme.surfaceContainer
                            )
                        )
                    )
            ) {
                EngineBadge(
                    engine = game.engine,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                )
                if (game.hasWindowsNativeBlockers) {
                    Icon(
                        imageVector = Icons.Rounded.SwapHoriz,
                        contentDescription = "Wine fallback flagged",
                        tint = Color(0xFFFFB547),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .size(18.dp)
                    )
                }
                Icon(
                    imageVector = engineIcon(game.engine),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.65f),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(36.dp)
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = game.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "${game.overrides.width}×${game.overrides.height} · ${if (game.provisioned) "Ready" else "Pending"}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = onPlayClick,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("play_button_${game.id}"),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("PLAY", fontWeight = FontWeight.Bold)
            }
        }
    }
}

/**
 * GameHub-style Landscape Horizontal Cover-Flow Carousel with D-pad & Gamepad Focus Navigation.
 */
@Composable
private fun GameHubLandscapeCarousel(
    games: List<GameEntry>,
    hardware: HardwareSnapshot?,
    onSelectGame: (GameEntry) -> Unit,
    onLaunchGame: (GameEntry) -> Unit
) {
    var selectedIndex by remember(games.size) { mutableIntStateOf(0) }
    val clampedIndex = selectedIndex.coerceIn(0, (games.size - 1).coerceAtLeast(0))
    val activeGame = games[clampedIndex]
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val rootFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) { rootFocus.requestFocus() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .focusRequester(rootFocus)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionRight, Key.ButtonR1 -> {
                        if (clampedIndex < games.lastIndex) {
                            selectedIndex = clampedIndex + 1
                            coroutineScope.launch { listState.animateScrollToItem(selectedIndex) }
                        }
                        true
                    }
                    Key.DirectionLeft, Key.ButtonL1 -> {
                        if (clampedIndex > 0) {
                            selectedIndex = clampedIndex - 1
                            coroutineScope.launch { listState.animateScrollToItem(selectedIndex) }
                        }
                        true
                    }
                    Key.Enter, Key.DirectionCenter, Key.ButtonA -> {
                        onLaunchGame(activeGame)
                        true
                    }
                    Key.ButtonX, Key.ButtonY -> {
                        onSelectGame(activeGame)
                        true
                    }
                    else -> false
                }
            }
            .padding(horizontal = 24.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        // Hero Info Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                EngineBadge(engine = activeGame.engine)
                Spacer(Modifier.height(8.dp))
                Text(
                    text = activeGame.title,
                    style = MaterialTheme.typography.displaySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = buildString {
                        append("${activeGame.overrides.width}×${activeGame.overrides.height} @ ${activeGame.overrides.fpsCap} FPS")
                        hardware?.let { append("  ·  Cores ${it.cpu.recommendedPerformanceMaskHex}") }
                        if (activeGame.hasWindowsNativeBlockers) append("  ·  Auto Wine Fallback")
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(
                    onClick = { onSelectGame(activeGame) },
                    modifier = Modifier
                        .heightIn(min = 52.dp)
                        .testTag("hero_profile_button"),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Icon(Icons.Outlined.Tune, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("PROFILE")
                }
                Button(
                    onClick = { onLaunchGame(activeGame) },
                    modifier = Modifier
                        .heightIn(min = 52.dp)
                        .widthIn(min = 148.dp)
                        .testTag("hero_play_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("PLAY", fontWeight = FontWeight.Black)
                }
            }
        }

        // Cover-flow Carousel
        LazyRow(
            state = listState,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(vertical = 12.dp, horizontal = 4.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            itemsIndexed(games, key = { _, g -> g.id }) { idx, game ->
                val isSelected = idx == clampedIndex
                val scale by animateFloatAsState(if (isSelected) 1.06f else 0.94f, label = "cardScale")
                val borderColor by animateColorAsState(
                    if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                    label = "cardBorder"
                )
                Surface(
                    modifier = Modifier
                        .width(220.dp)
                        .height(132.dp)
                        .scale(scale)
                        .border(if (isSelected) 2.dp else 1.dp, borderColor, MaterialTheme.shapes.medium)
                        .clickable {
                            if (isSelected) onLaunchGame(game) else selectedIndex = idx
                        }
                        .testTag("carousel_card_${game.id}"),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.medium
                ) {
                    Box(modifier = Modifier.fillMaxSize().padding(14.dp)) {
                        Icon(
                            imageVector = engineIcon(game.engine),
                            contentDescription = null,
                            tint = if (isSelected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .size(28.dp)
                        )
                        Column(modifier = Modifier.align(Alignment.BottomStart)) {
                            Text(
                                text = game.title,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = game.engine.name.replace('_', ' '),
                                style = MaterialTheme.typography.labelMedium,
                                color = if (isSelected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EngineBadge(engine: EngineType, modifier: Modifier = Modifier) {
    val label = when (engine) {
        EngineType.UNITY_IL2CPP -> "UNITY IL2CPP"
        EngineType.UNITY_MONO -> "UNITY MONO"
        EngineType.RENPY_PY2 -> "REN'PY PY2"
        EngineType.RENPY_PY3 -> "REN'PY PY3"
        EngineType.WIN64_EXE -> "WIN64"
        EngineType.WIN32_EXE -> "WIN32"
        EngineType.UNKNOWN -> "EXE"
    }
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.background.copy(alpha = 0.85f),
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f))
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun QuickToolPill(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

@Composable
private fun StoragePermissionBanner(onGrantClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = MaterialTheme.shapes.medium
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(Icons.Rounded.FolderSpecial, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
            Column(modifier = Modifier.weight(1f)) {
                Text("All-Files Access Required", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Needed for auto-provisioning saves, symlinks, and scanning /DroidExe.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Button(
                onClick = onGrantClick,
                modifier = Modifier.heightIn(min = 48.dp).testTag("grant_storage_button")
            ) {
                Text("GRANT")
            }
        }
    }
}

@Composable
private fun EmptyLibraryState(
    isScanning: Boolean,
    onRescan: () -> Unit,
    onOpenComponents: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(84.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Rounded.SportsEsports,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(44.dp)
            )
        }
        Spacer(Modifier.height(16.dp))
        Text("No Titles Found", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(6.dp))
        Text(
            "Place Windows .exe, Unity, or Ren'Py folders inside /storage/emulated/0/DroidExe/Games and rescan.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = onRescan,
                enabled = !isScanning,
                modifier = Modifier.heightIn(min = 48.dp)
            ) { Text(if (isScanning) "SCANNING..." else "SCAN LIBRARY") }
            OutlinedButton(
                onClick = onOpenComponents,
                modifier = Modifier.heightIn(min = 48.dp)
            ) { Text("DRIVERS") }
        }
    }
}

private fun engineIcon(engine: EngineType) = when (engine) {
    EngineType.UNITY_MONO, EngineType.UNITY_IL2CPP -> Icons.Rounded.ViewInAr
    EngineType.RENPY_PY2, EngineType.RENPY_PY3 -> Icons.Rounded.MenuBook
    EngineType.WIN64_EXE, EngineType.WIN32_EXE, EngineType.UNKNOWN -> Icons.Rounded.DesktopWindows
}
