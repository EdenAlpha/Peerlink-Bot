package com.peerlink.app.ui

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.peerlink.app.BuildConfig
import com.peerlink.app.bot.BotIdentity
import com.peerlink.app.bot.BotPacketCounts
import com.peerlink.app.bot.BotRoomService
import com.peerlink.app.bot.EngineHost
import com.peerlink.app.bot.GameDatabaseSchema
import com.peerlink.app.bot.GameDatabaseUpdate
import com.peerlink.app.core.AppState
import com.peerlink.app.play.PlayRoomController
import com.peerlink.app.play.RoomState
import java.io.File
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Presses PeerLink's own Create Room button in the isolated test app. */
@RunWith(AndroidJUnit4::class)
class UpdatedRoomUiPhoneTest {
    @get:Rule val compose = createComposeRule()

    @Test(timeout = 300_000)
    fun createRoomButtonShowsRoomAndBotWaits() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(BuildConfig.UPDATED_ENGINE_ROOM_LAB && context.packageName == "com.peerlink.app.enginetest")
        assumeTrue(InstrumentationRegistry.getArguments().getString("roomUiLab") == "true")
        assertNotNull("The disposable bot identity is required", BotIdentity.load(context))
        val source = File(checkNotNull(context.getExternalFilesDir(null)), "dt870-1120.cpk")
        source.inputStream().use {
            GameDatabaseUpdate.save(it, GameDatabaseUpdate.source(context.filesDir, GameDatabaseSchema.CURRENT_VERSION),
                listOf(GameDatabaseUpdate.updated))
        }
        PlayRoomController.attach(BotRoomService, context)
        BotDataSelection.load(context)
        AppState.clearLogs()
        try {
            compose.setContent {
                val data by BotDataSelection.state.collectAsStateWithLifecycle()
                PeerLinkTheme {
                    PlayPeerLinkPage(context, primeReady = false, primeActive = false, botSession = false,
                        traffic = BotPacketCounts(), onExportLogs = {}, data = data,
                        onChooseUpdate = {}, onUseInstalled = {}, onOpenPrime = {})
                }
            }
            compose.waitUntil(30_000) { BotDataSelection.state.value.pack == GameDatabaseUpdate.updated }
            compose.onNodeWithTag("bot-create-room").assertIsDisplayed().performClick()
            compose.waitUntil(180_000) {
                val state = PlayRoomController.state.value
                state is RoomState.Ready || state is RoomState.Failed || state is RoomState.FilesNeeded
            }
            val state = PlayRoomController.state.value
            check(state is RoomState.Ready) { "Create Room did not reach ready: $state" }
            assertTrue("The app showed an empty room number", state.number.isNotBlank())
            compose.onNodeWithTag("bot-match-page").performScrollToNode(hasTestTag("bot-room-code"))
            compose.onNodeWithTag("bot-room-code").assertIsDisplayed().assertTextEquals(state.number)
            Log.i("PeerlinkUpdatedRoomUiTest", "LAB_ROOM_BUTTON_SHOWED_NUMBER")
            val deadline = SystemClock.elapsedRealtime() + 75_000
            while (SystemClock.elapsedRealtime() < deadline &&
                !AppState.getLogs().contains("waiting for your game to join the room")) {
                check(!AppState.getLogs().contains("DRIVER_EXCEPTION")) { "Room driver stopped before waiting for opponent" }
                check(EngineHost.isReady) { "Bot engine stopped before waiting for opponent" }
                Thread.sleep(500)
            }
            assertTrue("Bot did not reach the waiting-for-opponent step",
                AppState.getLogs().contains("waiting for your game to join the room"))
            assertTrue("Bot engine stopped while waiting for an opponent", EngineHost.isReady)
            Log.i("PeerlinkUpdatedRoomUiTest", "LAB_ROOM_BUTTON_BOT_WAITING")
        } finally {
            PlayRoomController.endSession()
        }
    }
}
