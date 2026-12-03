package com.peerlink.app.bot

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.peerlink.app.BuildConfig
import com.peerlink.app.core.AppState
import com.peerlink.app.service.PeerBotService
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the app's real room backend only in the isolated engine-test app. */
@RunWith(AndroidJUnit4::class)
class UpdatedRoomServicePhoneTest {
    @Test(timeout = 300_000)
    fun normalRoomBackendWaitsForOpponent() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(BuildConfig.UPDATED_ENGINE_ROOM_LAB && context.packageName == "com.peerlink.app.enginetest")
        assumeTrue(InstrumentationRegistry.getArguments().getString("roomBackendLab") == "true")
        assertNotNull("The disposable bot identity is required", BotIdentity.load(context))
        val source = File(checkNotNull(context.getExternalFilesDir(null)), "dt870-1120.cpk")
        source.inputStream().use {
            GameDatabaseUpdate.save(it, GameDatabaseUpdate.source(context.filesDir, GameDatabaseSchema.CURRENT_VERSION),
                listOf(GameDatabaseUpdate.updated))
        }
        AppState.clearLogs()
        try {
            val room = runBlocking { BotRoomService.createRoom(context, false, null, null) }
            assertTrue("The normal room backend returned no room number", room.isNotBlank())
            Log.i("PeerlinkUpdatedRoomServiceTest", "LAB_ROOM_BACKEND_CREATED")
            val deadline = SystemClock.elapsedRealtime() + 75_000
            while (SystemClock.elapsedRealtime() < deadline) {
                val logs = AppState.getLogs()
                if (logs.contains("original match transport configured from the authenticated server response")) break
                check(!logs.contains("DRIVER_EXCEPTION")) { "Room driver stopped before transport setup" }
                check(EngineHost.isReady) { "Bot engine stopped before transport setup" }
                Thread.sleep(500)
            }
            val logs = AppState.getLogs()
            assertTrue("Room driver did not finish transport setup",
                logs.contains("original match transport configured from the authenticated server response"))
            assertTrue("Bot engine stopped after room creation", EngineHost.isReady)
            Log.i("PeerlinkUpdatedRoomServiceTest", "LAB_ROOM_BACKEND_TRANSPORT_READY")
            if (InstrumentationRegistry.getArguments().getString("inspectMatchContext") == "true") {
                val flags = EngineHost.contextProbeLab()
                assertTrue("The bot engine's context could not be inspected", flags >= 0)
                Log.i("PeerlinkUpdatedRoomServiceTest", "LAB_ROOM_BACKEND_CONTEXT_FLAGS flags=$flags")
                if (InstrumentationRegistry.getArguments().getString("expectAutoLoginUid") == "true")
                    assertEquals("The native login did not receive the bot ID during startup", 7, flags)
                if (InstrumentationRegistry.getArguments().getString("bindLoginUid") == "true") {
                    val bound = EngineHost.bindLoginUidLab()
                    assertTrue("The bot's native login ID could not be bound safely", bound == 1 || bound == 2)
                    assertEquals(7, EngineHost.contextProbeLab())
                    assertEquals("Binding the same ID must be idempotent", 2, EngineHost.bindLoginUidLab())
                    Log.i("PeerlinkUpdatedRoomServiceTest", "LAB_ROOM_BACKEND_LOGIN_ID_BOUND previousEmpty=${bound == 1}")
                }
            }
        } finally {
            BotMatchDriver.stop("test_complete")
            EngineHost.stop("test_complete")
            BotMode.stop()
            PeerBotService.stop(context)
        }
    }
}
