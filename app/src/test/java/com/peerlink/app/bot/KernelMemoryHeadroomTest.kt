package com.peerlink.app.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
        assertTrue(reading.belowReserve(221184))
    }

    @Test fun usesTheAndroidReserveAndHandlesIncompleteKernelReads() {
        val reading = requireNotNull(KernelMemoryHeadroom.parse(sequenceOf("MemAvailable: 421888 kB")))
        assertNull(reading.swapFreeKiB)
        assertFalse(reading.belowReserve(221184))
        assertTrue(reading.belowReserve(421888))
        assertFalse(reading.belowReserve(0))
        assertNull(KernelMemoryHeadroom.parse(sequenceOf("MemFree: 25272 kB")))
    }
}
