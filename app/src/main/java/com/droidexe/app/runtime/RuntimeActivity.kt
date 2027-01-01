package com.droidexe.app.runtime

import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.droidexe.app.core.*
import com.droidexe.app.model.GameEntry
import com.droidexe.app.ui.OverlayControls
import com.droidexe.app.ui.theme.DroidExeTheme
import kotlinx.serialization.json.Json

class RuntimeActivity : ComponentActivity() {
    companion object {
        const val EXTRA_GAME_JSON = "extra_game_json"
        const val EXTRA_FORCE_WINE = "extra_force_wine"
    }

    private lateinit var orchestrator: LaunchOrchestrator

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enterImmersiveFullscreen()

        val profiler = HardwareProfiler(this)
        val scanner = GameScanner(this)
        val components = ComponentManager(this)
        orchestrator = LaunchOrchestrator(this, profiler, scanner, components)

        val gameJson = intent.getStringExtra(EXTRA_GAME_JSON) ?: run { finish(); return }
        val game = Json.decodeFromString<GameEntry>(gameJson)
        val forceWine = intent.getBooleanExtra(EXTRA_FORCE_WINE, false)

        orchestrator.launch(game, forceFallbackWine = forceWine)

        setContent {
            val telemetry by orchestrator.telemetry.collectAsStateWithLifecycle()
            DroidExeTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            SurfaceView(ctx).apply {
                                holder.addCallback(object : SurfaceHolder.Callback {
                                    override fun surfaceCreated(holder: SurfaceHolder) {
                                        NativeBridge.bindSurface(
                                            holder.surface,
                                            game.overrides.width,
                                            game.overrides.height
                                        )
                                    }
                                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
                                        NativeBridge.bindSurface(holder.surface, w, h)
                                    }
                                    override fun surfaceDestroyed(holder: SurfaceHolder) {
                                        NativeBridge.bindSurface(null, 0, 0)
                                    }
                                })
                            }
                        }
                    )
                    OverlayControls(
                        telemetry = telemetry,
                        onVirtualKey = { _, _ -> /* Forward to X11/evdev/Ren'Py input FIFO */ },
                        onTrackpadDelta = { _, _ -> /* Forward relative pointer motion */ },
                        onMouseButton = { _, _ -> /* Forward pointer button event */ },
                        onExitSession = {
                            orchestrator.stop("User exited fullscreen")
                            finish()
                        }
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        orchestrator.stop("RuntimeActivity destroyed")
        super.onDestroy()
    }

    private fun enterImmersiveFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }
}
