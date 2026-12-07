package com.peerlink.app.bot

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EngineMemoryCleanupPhoneTest {
    @Test fun smallDeviceUsesAndroidCleanupAtRoomAndMatchBoundaries() {
        if (InstrumentationRegistry.getArguments().getString("loadInstalled1120") == "true") {
            val app = InstrumentationRegistry.getInstrumentation().targetContext
            val game = app.packageManager.getApplicationInfo("jp.konami.pesam", 0)
            val engine = File(game.nativeLibraryDir, "libUE4.so")
            assertEquals(EngineRuntime.UPDATED_ENGINE_LAB_SHA256, GameFileIntegrity.fingerprintFile(engine).sha256)
            // Exercise the normal verified loader in this disposable process without opening an online room.
            val load = EngineRuntime::class.java.getDeclaredMethod("load",
                File::class.java, File::class.java, Boolean::class.javaPrimitiveType)
            load.isAccessible = true
            assertEquals(engine, load.invoke(EngineRuntime, engine, engine, true))
            assertTrue("The updated engine must be mapped for this test", EngineRuntime.base != 0L)
        }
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
