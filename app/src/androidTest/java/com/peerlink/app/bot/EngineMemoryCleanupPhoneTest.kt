package com.peerlink.app.bot

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EngineMemoryCleanupPhoneTest {
    @Test fun smallDeviceUsesAndroidCleanupAtRoomAndMatchBoundaries() {
        val messages = mutableListOf<String>()
        val originalAudit = EngineRuntime.audit
        EngineRuntime.audit = { messages.add(it) }
        try {
            EngineRuntime.configureMemoryPolicy(true, 3_833_656L * 1024, "11.2.0")
            assertTrue(messages.single().contains("limitReadCache=true trimLegacyHeap=false"))
            for (stage in listOf("engine_prepared", "match_loading", "round_end")) {
                EngineRuntime.releaseUnusedMemory(stage)
                val result = messages.last()
                assertTrue(result, result.contains("trigger=$stage "))
                assertTrue(result, result.contains("purgeAccepted=true "))
                assertTrue(result, result.contains("engineCacheDroppedBytes=-3"))
            }
            EngineRuntime.reclaimMatchPool()
        } finally {
            EngineRuntime.configureMemoryPolicy(false, 0L, null)
            EngineRuntime.audit = originalAudit
        }
    }
}
