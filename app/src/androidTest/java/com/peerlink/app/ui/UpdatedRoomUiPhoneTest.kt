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
import com.peerlink.app.bot.BotMatchFlow
import com.peerlink.app.bot.BotMinter
import com.peerlink.app.bot.BotMode
import com.peerlink.app.bot.BotPacketCounts
import com.peerlink.app.bot.BotRoomService
import com.peerlink.app.bot.EngineHost
import com.peerlink.app.bot.GateProtocol
import com.peerlink.app.bot.GameDatabaseSchema
import com.peerlink.app.bot.GameDatabaseUpdate
import com.peerlink.app.bot.KgsGate
import com.peerlink.app.bot.RoomLabSession
import com.peerlink.app.core.AppState
import com.peerlink.app.play.PlayRoomController
import com.peerlink.app.play.RoomState
import java.io.File
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertEquals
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
            if (InstrumentationRegistry.getArguments().getString("roomUiGuest") == "true") {
                val owner = requireNotNull(RoomLabSession.gate) { "The isolated room handle was not recorded" }
                val roomId = RoomLabSession.roomId
                check(roomId > 0)
                val identity = requireNotNull(BotMinter.mint(GateProtocol.EFOOTBALL_11_2)) {
                    "The server did not create the disposable test guest"
                }
                check(identity.userId != owner.uid) { "The server reused the room owner's identity" }
                val guestNat = KgsGate.NatProfile("127.0.0.1", 1163, BotMode.GAME_FAB_IP, 1163,
                    KgsGate.NatProfile.NAT_P2P_A)
                val ownerNat = KgsGate.NatProfile("127.0.0.1", 1162, BotMode.BOT_FAB_IP, 1162,
                    KgsGate.NatProfile.NAT_P2P_A)
                val guest = KgsGate(identity, guestNat, GateProtocol.EFOOTBALL_11_2).apply { login() }
                val flow = BotMatchFlow(owner, guest, BotMatchFlow.SquadSource { emptyList() })
                assertEquals("The test guest could not join the app-created room", 2L,
                    flow.runJoinLadder(roomId, ownerNat, guestNat))
                Log.i("PeerlinkUpdatedRoomUiTest", "LAB_ROOM_BUTTON_GUEST_SEATED")
                val readyDeadline = SystemClock.elapsedRealtime() + 90_000
                while (SystemClock.elapsedRealtime() < readyDeadline) {
                    val logs = AppState.getLogs()
                    if (logs.contains("match_ready -> NOERR seats=2") ||
                        logs.contains("match_ready -> ERR_ALREADY_READY seats=2")) break
                    check(!logs.contains("DRIVER_EXCEPTION")) { "The bot stopped after the guest joined" }
                    check(EngineHost.isReady) { "The bot engine stopped after the guest joined" }
                    Thread.sleep(500)
                }
                val logs = AppState.getLogs()
                assertTrue("The bot did not become ready after the guest joined",
                    logs.contains("match_ready -> NOERR seats=2") ||
                        logs.contains("match_ready -> ERR_ALREADY_READY seats=2"))
                Log.i("PeerlinkUpdatedRoomUiTest", "LAB_ROOM_BUTTON_BOT_READY_WITH_GUEST")
            }
        } finally {
            RoomLabSession.clear()
            PlayRoomController.endSession()
        }
    }
}
