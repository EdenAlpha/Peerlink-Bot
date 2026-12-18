package com.peerlink.app.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KernelMemoryHeadroomTest {
    @Test fun recognizesTheLowKernelHeadroomRecordedDuringTheMatch() {
        val reading = requireNotNull(KernelMemoryHeadroom.parse(sequenceOf(
            "MemTotal:      3833656 kB",
            "MemFree:         25272 kB",
            "MemAvailable:   153112 kB",
            "SwapFree:           152 kB",
        )))

        assertEquals(153112L, reading.availableKiB)
        assertEquals(152L, reading.swapFreeKiB)
        assertEquals("kernel_memory_pressure", reading.reuseBlockReason(221184))
    }

    @Test fun usesTheAndroidReserveAndHandlesIncompleteKernelReads() {
        val reading = requireNotNull(KernelMemoryHeadroom.parse(sequenceOf("MemAvailable: 421888 kB")))
        assertNull(reading.swapFreeKiB)
        assertNull(reading.reuseBlockReason(221184))
        assertEquals("kernel_memory_pressure", reading.reuseBlockReason(421888))
        assertNull(reading.reuseBlockReason(0))
        assertNull(KernelMemoryHeadroom.parse(sequenceOf("MemFree: 25272 kB")))
    }

    @Test fun declinesRetentionWithTheSwapAndRamReadingsAroundTheElevenSecondSlowdown() {
        val reserve = 221184L
        for ((available, free) in listOf(356096L to 8L, 292696L to 1320L, 349336L to 36L)) {
            val reading = requireNotNull(KernelMemoryHeadroom.parse(sequenceOf(
                "MemAvailable: $available kB", "SwapTotal: 2875236 kB", "SwapFree: $free kB",
            )))
            assertEquals("near_full_swap", reading.reuseBlockReason(reserve))
            assertNull(reading.copy(availableKiB = reserve * 3).reuseBlockReason(reserve))
            assertNull(reading.copy(swapFreeKiB = 28753).reuseBlockReason(reserve))
            assertNull(reading.copy(swapTotalKiB = 0, swapFreeKiB = 0).reuseBlockReason(reserve))
            assertNull(reading.copy(swapFreeKiB = null).reuseBlockReason(reserve))
        }
    }
}
