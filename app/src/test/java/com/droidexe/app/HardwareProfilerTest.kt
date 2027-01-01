package com.droidexe.app

import com.droidexe.app.core.HardwareProfiler
import com.droidexe.app.model.D3dWrapperMode
import com.droidexe.app.model.GraphicsDriverMode
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.RuntimeEnvironment

class HardwareProfilerTest {
    @Test
    fun parseSnapdragon855TopologyPinsCores4To7() {
        val profiler = HardwareProfiler(RuntimeEnvironment.getApplication())
        val fakeCpuInfo = buildString {
            repeat(8) { i ->
                val part = when (i) {
                    in 0..3 -> "0x805"
                    else -> "0x804"
                }
                append("processor\t: $i\nCPU part\t: $part\n\n")
            }
            append("Hardware\t: Qualcomm Technologies, Inc SM8150\n")
        }
        val freqs = mapOf(
            0 to 1_785_600L, 1 to 1_785_600L, 2 to 1_785_600L, 3 to 1_785_600L,
            4 to 2_419_200L, 5 to 2_419_200L, 6 to 2_419_200L, 7 to 2_841_600L
        )
        val topo = profiler.parseCpuTopology(fakeCpuInfo, freqs)
        assertEquals(listOf(0, 1, 2, 3), topo.littleCores)
        assertEquals(listOf(4, 5, 6), topo.bigCores)
        assertEquals(listOf(7), topo.primeCores)
        assertEquals("0xF0", topo.recommendedPerformanceMaskHex)
    }

    @Test
    fun parseMemoryProfileFlags6GbAsLowRam() {
        val profiler = HardwareProfiler(RuntimeEnvironment.getApplication())
        val memInfo = """
            MemTotal:       5662310 kB
            MemAvailable:   1228800 kB
            SwapTotal:      1048576 kB
            SwapFree:        900000 kB
        """.trimIndent()
        val mem = profiler.parseMemoryProfile(memInfo)
        assertTrue(mem.isLowRamClass)
        assertEquals(256, mem.recommendedShaderCacheCapMiB)
        assertEquals(320, mem.oomKillGuardMiB)
    }

    @Test
    fun parseVulkanReportDowngradesVkd3dWhenTimelineMissing() {
        val profiler = HardwareProfiler(RuntimeEnvironment.getApplication())
        val json = """
            {
              "properties": {
                "deviceName": "Adreno (TM) 640",
                "vendorID": "0x5143",
                "apiVersion": "1.1.128",
                "driverVersion": "512.415.0"
              },
              "features": { "textureCompressionBC": true, "transformFeedback": false },
              "extensions": ["VK_KHR_swapchain"]
            }
        """.trimIndent()
        val caps = profiler.parseVulkanReportJson(json, "test")
        assertFalse(caps.timelineSemaphores)
        assertFalse(profiler.canRunVkd3d(caps, GraphicsDriverMode.SYSTEM_VULKAN))
        assertEquals(
            D3dWrapperMode.DXVK_LEGACY_ASYNC,
            profiler.recommendD3dWrapper(caps, GraphicsDriverMode.SYSTEM_VULKAN, D3dWrapperMode.AUTO)
        )
    }
}
