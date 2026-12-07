package com.peerlink.app.bot

import org.junit.Assert.assertEquals
import org.junit.Test

class EngineMemoryPolicyTest {
    private val fourGiB = 4L * 1024 * 1024 * 1024

    @Test fun lowRamFileCleanupWorksAcrossVersionsAndPrivateHeapCleanupIsLegacyOnly() {
        for (bytes in listOf(3_833_656L * 1024, fourGiB)) {
            for (version in listOf("11.1.1", "11.2.0", "11.3.0", null)) {
                val policy = EngineMemoryPolicy.select(true, bytes, version)
                assertEquals(true, policy.limitReadCache)
                assertEquals(version == "11.1.1", policy.trimLegacyHeap)
            }
        }
    }

    @Test fun visibleEngineLargeMemoryAndMissingMemoryUseNormalCleanup() {
        for (version in listOf("11.1.1", "11.2.0", null)) {
            assertEquals(EngineMemoryPolicy.DEFAULT, EngineMemoryPolicy.select(false, fourGiB, version))
            assertEquals(EngineMemoryPolicy.DEFAULT, EngineMemoryPolicy.select(true, fourGiB + 1, version))
            assertEquals(EngineMemoryPolicy.DEFAULT, EngineMemoryPolicy.select(true, 0, version))
        }
    }
}
