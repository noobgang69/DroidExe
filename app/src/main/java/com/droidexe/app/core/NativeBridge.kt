package com.droidexe.app.core

import android.view.Surface
import java.nio.ByteBuffer

object NativeBridge {
    private var loaded: Boolean = false

    init {
        runCatching {
            System.loadLibrary("droidexe_native")
            loaded = true
        }
    }

    val isLoaded: Boolean get() = loaded

    fun setPidAffinity(pid: Int, cpuMask: Long): Int =
        if (loaded) nativeSetPidAffinity(pid, cpuMask) else -1

    fun setSelfAffinity(cpuMask: Long): Int =
        if (loaded) nativeSetSelfAffinity(cpuMask) else -1

    fun chmodExec(path: String): Int =
        if (loaded) nativeChmodExec(path) else -1

    fun createSymlink(target: String, linkPath: String): Int =
        if (loaded) nativeCreateSymlink(target, linkPath) else -1

    fun killProcessGroup(pgid: Int, graceMs: Int = 1500): Int =
        if (loaded) nativeKillProcessGroup(pgid, graceMs) else -1

    fun hasKgsl(): Boolean =
        if (loaded) nativeHasKgsl() else false

    fun bindSurface(surface: Surface?, width: Int, height: Int) {
        if (loaded) nativeBindSurface(surface, width, height)
    }

    fun blitFrame(rgbaBuffer: ByteBuffer, srcWidth: Int, srcHeight: Int) {
        if (loaded) nativeBlitFrame(rgbaBuffer, srcWidth, srcHeight)
    }

    private external fun nativeSetPidAffinity(pid: Int, cpuMask: Long): Int
    private external fun nativeSetSelfAffinity(cpuMask: Long): Int
    private external fun nativeChmodExec(path: String): Int
    private external fun nativeCreateSymlink(target: String, linkPath: String): Int
    private external fun nativeKillProcessGroup(pgid: Int, graceMs: Int): Int
    private external fun nativeHasKgsl(): Boolean
    private external fun nativeBindSurface(surface: Surface?, width: Int, height: Int)
    private external fun nativeBlitFrame(rgbaBuffer: ByteBuffer, srcWidth: Int, srcHeight: Int)
}
