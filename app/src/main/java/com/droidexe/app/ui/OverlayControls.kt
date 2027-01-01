package com.droidexe.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.droidexe.app.model.TelemetrySnapshot

enum class OverlayInputMode { GAMEPAD, TRACKPAD, HIDDEN }

@Composable
fun OverlayControls(
    telemetry: TelemetrySnapshot,
    onVirtualKey: (keyName: String, isDown: Boolean) -> Unit,
    onTrackpadDelta: (dx: Float, dy: Float) -> Unit,
    onMouseButton: (button: Int, isDown: Boolean) -> Unit,
    onExitSession: () -> Unit,
    modifier: Modifier = Modifier
) {
    var inputMode by remember { mutableStateOf(OverlayInputMode.GAMEPAD) }
    var showKeyboard by remember { mutableStateOf(false) }
    var showHud by remember { mutableStateOf(true) }

    Box(modifier = modifier.fillMaxSize()) {
        // Trackpad full-screen gesture layer when enabled
        if (inputMode == OverlayInputMode.TRACKPAD) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            onTrackpadDelta(dragAmount.x, dragAmount.y)
                        }
                    }
            )
        }

        // Top-left live telemetry HUD pill
        if (showHud) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(12.dp),
                color = Color.Black.copy(alpha = 0.62f),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(
                    1.dp,
                    if (telemetry.oomWarning) Color(0xFFFF5A5F) else MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                )
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${telemetry.fps.toInt()} FPS",
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "RAM ${telemetry.ramUsedMiB}/${telemetry.ramTotalMiB}M",
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (telemetry.oomWarning) Color(0xFFFF5A5F) else Color.White
                    )
                    Text(
                        text = "${telemetry.thermalCelsius.toInt()}°C",
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White
                    )
                    Text(
                        text = telemetry.cpuMaskHex,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFF9AC2B3)
                    )
                }
            }
        }

        // Top-right quick utility bar
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            OverlayIconAction(Icons.Rounded.Analytics, "Toggle HUD") { showHud = !showHud }
            OverlayIconAction(
                if (inputMode == OverlayInputMode.TRACKPAD) Icons.Rounded.Mouse else Icons.Rounded.SportsEsports,
                "Switch Gamepad/Trackpad"
            ) {
                inputMode = when (inputMode) {
                    OverlayInputMode.GAMEPAD -> OverlayInputMode.TRACKPAD
                    OverlayInputMode.TRACKPAD -> OverlayInputMode.HIDDEN
                    OverlayInputMode.HIDDEN -> OverlayInputMode.GAMEPAD
                }
            }
            OverlayIconAction(Icons.Rounded.Keyboard, "Toggle Keyboard") { showKeyboard = !showKeyboard }
            OverlayIconAction(
                Icons.Rounded.Close,
                "Force Exit",
                tint = Color(0xFFFF5A5F),
                tag = "overlay_exit_button",
                onClick = onExitSession
            )
        }

        // Gamepad cluster
        if (inputMode == OverlayInputMode.GAMEPAD && !showKeyboard) {
            // Left: D-Pad
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 24.dp, bottom = 24.dp)
                    .size(148.dp)
            ) {
                PadButton("▲", Modifier.align(Alignment.TopCenter)) { down -> onVirtualKey("UP", down) }
                PadButton("▼", Modifier.align(Alignment.BottomCenter)) { down -> onVirtualKey("DOWN", down) }
                PadButton("◀", Modifier.align(Alignment.CenterStart)) { down -> onVirtualKey("LEFT", down) }
                PadButton("▶", Modifier.align(Alignment.CenterEnd)) { down -> onVirtualKey("RIGHT", down) }
            }

            // Right: ABXY Face Buttons
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 24.dp, bottom = 24.dp)
                    .size(148.dp)
            ) {
                PadButton("Y", Modifier.align(Alignment.TopCenter)) { down -> onVirtualKey("Y", down) }
                PadButton("A", Modifier.align(Alignment.BottomCenter), accent = true) { down -> onVirtualKey("ENTER", down) }
                PadButton("X", Modifier.align(Alignment.CenterStart)) { down -> onVirtualKey("X", down) }
                PadButton("B", Modifier.align(Alignment.CenterEnd)) { down -> onVirtualKey("ESC", down) }
            }

            // Bottom center: Select / Start
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                MiniKeyPill("SELECT") { onVirtualKey("TAB", true); onVirtualKey("TAB", false) }
                MiniKeyPill("START") { onVirtualKey("ENTER", true); onVirtualKey("ENTER", false) }
            }
        }

        // Trackpad L/R Click Buttons
        if (inputMode == OverlayInputMode.TRACKPAD && !showKeyboard) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Button(
                    onClick = { onMouseButton(1, true); onMouseButton(1, false) },
                    modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 120.dp)
                ) { Text("LEFT CLICK") }
                OutlinedButton(
                    onClick = { onMouseButton(3, true); onMouseButton(3, false) },
                    modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 120.dp)
                ) { Text("RIGHT CLICK", color = Color.White) }
            }
        }

        // Compact Virtual Keyboard Drawer
        if (showKeyboard) {
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(12.dp),
                color = Color.Black.copy(alpha = 0.88f),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    val row1 = listOf("ESC", "F1", "F2", "F3", "F4", "F5", "TAB", "SPACE")
                    val row2 = listOf("CTRL", "ALT", "SHIFT", "ENTER", "BKSP", "UP", "DOWN", "LEFT", "RIGHT")
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row1.forEach { k -> MiniKeyPill(k) { onVirtualKey(k, true); onVirtualKey(k, false) } }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row2.forEach { k -> MiniKeyPill(k) { onVirtualKey(k, true); onVirtualKey(k, false) } }
                    }
                }
            }
        }
    }
}

@Composable
private fun OverlayIconAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    tint: Color = Color.White,
    tag: String = "",
    onClick: () -> Unit
) {
    Surface(
        color = Color.Black.copy(alpha = 0.55f),
        shape = CircleShape,
        modifier = if (tag.isNotEmpty()) Modifier.testTag(tag) else Modifier
    ) {
        IconButton(onClick = onClick) {
            Icon(icon, contentDescription = description, tint = tint)
        }
    }
}

@Composable
private fun PadButton(
    label: String,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
    onEvent: (Boolean) -> Unit
) {
    Surface(
        modifier = modifier.size(52.dp),
        color = if (accent) MaterialTheme.colorScheme.primary.copy(alpha = 0.30f)
        else Color.Black.copy(alpha = 0.45f),
        shape = CircleShape,
        border = BorderStroke(
            1.dp,
            if (accent) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.32f)
        ),
        onClick = { onEvent(true); onEvent(false) }
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(label, color = Color.White, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun MiniKeyPill(label: String, onClick: () -> Unit) {
    Surface(
        color = Color.White.copy(alpha = 0.14f),
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
        modifier = Modifier.heightIn(min = 48.dp),
        onClick = onClick
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 10.dp)
        ) {
            Text(label, color = Color.White, style = MaterialTheme.typography.labelMedium)
        }
    }
}
