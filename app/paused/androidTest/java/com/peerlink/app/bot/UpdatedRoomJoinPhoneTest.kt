package com.peerlink.app.bot

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Two disposable bot identities test the server's room seating flow. */
@RunWith(AndroidJUnit4::class)
class UpdatedRoomJoinPhoneTest {
    @Test(timeout = 120_000)
    fun secondDisposableBotCanJoin() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName == "com.peerlink.app.enginetest")
        assumeTrue(InstrumentationRegistry.getArguments().getString("roomJoinLab") == "true")
        val (ownerIdentity, owner) = UpdatedRoomLab.login(context)
        val roomId = UpdatedRoomLab.create(owner)
        val guestIdentity = requireNotNull(BotMinter.mint(GateProtocol.EFOOTBALL_11_2)) {
            "The server did not create the disposable guest"
        }
        check(guestIdentity.userId != ownerIdentity.userId) { "The server reused the owner's identity" }
        val guestNat = KgsGate.NatProfile(
            hostAddress = "127.0.0.1", hostPort = 1163,
            reflexiveAddress = BotMode.GAME_FAB_IP, reflexivePort = 1163,
            natType = KgsGate.NatProfile.NAT_P2P_A,
        )
        val ownerNat = KgsGate.NatProfile(
            hostAddress = "127.0.0.1", hostPort = 1162,
            reflexiveAddress = BotMode.BOT_FAB_IP, reflexivePort = 1162,
            natType = KgsGate.NatProfile.NAT_P2P_A,
        )
        val guest = KgsGate(guestIdentity, guestNat, GateProtocol.EFOOTBALL_11_2)
        guest.login()
        val flow = BotMatchFlow(owner, guest, BotMatchFlow.SquadSource { emptyList() })
        val count = flow.runJoinLadder(roomId, ownerNat, guestNat)
        Log.i("PeerlinkUpdatedRoomJoinTest", "LAB_ROOM_JOIN seats=$count")
        assertEquals("The server did not seat both disposable bots", 2L, count)
    }
}
