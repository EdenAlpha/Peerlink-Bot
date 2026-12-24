package com.peerlink.app.bot

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Requires the real 11.2.1 game; this checks host startup, not login or a room. */
@RunWith(AndroidJUnit4::class)
class PreAccountEngineStartupPhoneTest {
    @Test(timeout = 600_000L)
    fun originalEngineHostStartsBeforeAnAccountIsProvided() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue("Use the isolated engine test build", EngineBridge.updatedRoomLab(context))
        val installed = checkNotNull(EngineBridge.installedGame(context)) {
            "Install the real eFootball 11.2.1 game first"
        }
        assertEquals(GameDatabaseSchema.CURRENT_VERSION, installed.versionName)
        assertEquals(GameDatabaseSchema.CURRENT_CODE, installed.versionCode)
        try {
            val started = EngineHost.bootBeforeAccountLab(context, originalLifecycle = true)
            assertTrue(EngineHost.lastError, started)
            assertTrue("The engine must run in its own process", EngineHost.enginePid > 0)
            assertFalse("Host startup must not be reported as a ready match", EngineHost.isReady)
        } finally {
            EngineHost.finishRound("pre_account_host_test")
        }
    }
}
