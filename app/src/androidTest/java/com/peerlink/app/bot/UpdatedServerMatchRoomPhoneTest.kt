package com.peerlink.app.bot

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Starts only a disposable server room; it does not transfer a game account. */
@RunWith(AndroidJUnit4::class)
class UpdatedServerMatchRoomPhoneTest {
    @Test(timeout = 180_000)
    fun twoDisposableBotsRequestRealMatchSession() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName == "com.peerlink.app.enginetest")
        assumeTrue(InstrumentationRegistry.getArguments().getString("serverMatchRoomLab") == "true")
        val (ownerIdentity, owner) = UpdatedRoomLab.login(context)
        val roomId = UpdatedRoomLab.create(owner)
        val guestIdentity = requireNotNull(BotMinter.mint(GateProtocol.EFOOTBALL_11_2))
        check(guestIdentity.userId != ownerIdentity.userId)
        val ownerNat = KgsGate.NatProfile("127.0.0.1", 1162, BotMode.BOT_FAB_IP, 1162,
            KgsGate.NatProfile.NAT_P2P_A)
        val guestNat = KgsGate.NatProfile("127.0.0.1", 1163, BotMode.GAME_FAB_IP, 1163,
            KgsGate.NatProfile.NAT_P2P_A)
        val guest = KgsGate(guestIdentity, guestNat, GateProtocol.EFOOTBALL_11_2)
        guest.login()
        assertTrue("The disposable guest's starter squad was unavailable",
            BotSquad.ensure(guest, guestIdentity.entryInfoJson))
        val flow = BotMatchFlow(owner, guest, BotMatchFlow.SquadSource { emptyList() })
        assertEquals(2L, flow.runJoinLadder(roomId, ownerNat, guestNat))
        fun status(label: String, reply: Map<*, *>): String {
            val value = (reply["result"] as? String)?.takeIf { it.matches(Regex("[A-Z0-9_]{1,64}")) }
                ?: "UNAVAILABLE"
            Log.i("PeerlinkUpdatedRoomTest", "LAB_SERVER_MATCH_$label result=$value")
            return value
        }
        assertEquals("NOERR", status("OWNER_SIDE", flow.entrySide(owner, roomId, "HOME", true)))
        // The previous working room flow makes the creator the sole leader.
        assertEquals("NOERR", status("GUEST_SIDE", flow.entrySide(guest, roomId, "AWAY", false)))
        for ((label, gate) in listOf("OWNER" to owner, "GUEST" to guest)) {
            val quality = BotRelayQuality.roomReport(gate)
            Log.i("PeerlinkUpdatedRoomTest", "LAB_SERVER_MATCH_${label}_QUALITY " +
                "measured=${quality.measured} skipped=${quality.skipped}")
            assertFalse("A relay-quality report was not available for $label", quality.skipped)
            assertTrue("No relay endpoint responded for $label", quality.measured > 0)
            assertEquals("The relay-quality report was refused for $label", "NOERR", quality.result)
            status("${label}_ENABLE", flow.checkMatchEnable(gate))
        }
        assertEquals("NOERR", status("OWNER_READY", flow.matchReady(owner, roomId, ownerNat)))
        assertEquals("NOERR", status("GUEST_READY", flow.matchReady(guest, roomId, guestNat)))
        val deadline = SystemClock.elapsedRealtime() + 30_000
        var ownerSession: Map<*, *> = emptyMap<String, Any?>()
        var guestSession: Map<*, *> = emptyMap<String, Any?>()
        var ownerPeer: Map<*, *>? = null
        var guestPeer: Map<*, *>? = null
        var goState = "UNKNOWN"
        var lastGo = ""
        var nextReady = SystemClock.elapsedRealtime() + 20_000
        while (SystemClock.elapsedRealtime() < deadline) {
            val room = flow.roomReply(owner, roomId)["room_info"] as? Map<*, *>
            val go = (room?.get("is_go_match") as? String)?.takeIf { it == "YES" || it == "NO" } ?: "UNKNOWN"
            goState = go
            val seats = (room?.get("num_users") as? Number)?.toInt() ?: -1
            if (go != lastGo) {
                Log.i("PeerlinkUpdatedRoomTest", "LAB_SERVER_MATCH_ROOM seats=$seats go=$go")
                lastGo = go
            }
            if (SystemClock.elapsedRealtime() >= nextReady) {
                status("OWNER_READY_RETRY", flow.matchReady(owner, roomId, ownerNat))
                status("GUEST_READY_RETRY", flow.matchReady(guest, roomId, guestNat))
                nextReady = SystemClock.elapsedRealtime() + 20_000
            }
            ownerSession = flow.gameSession(owner, roomId)
            guestSession = flow.gameSession(guest, roomId)
            ownerPeer = flow.opponentAddress(ownerSession, owner.uid)
            guestPeer = flow.opponentAddress(guestSession, guest.uid)
            if (go == "YES" && ownerSession["result"] == "NOERR" && guestSession["result"] == "NOERR" &&
                ownerPeer != null && guestPeer != null) break
            Thread.sleep(1_000)
        }
        val ownerResult = status("OWNER_SESSION", ownerSession)
        val guestResult = status("GUEST_SESSION", guestSession)
        assertEquals("The owner did not receive a server session", "NOERR", ownerResult)
        assertEquals("The guest did not receive a server session", "NOERR", guestResult)
        Log.i("PeerlinkUpdatedRoomTest", "LAB_SERVER_MATCH_SESSION_SHAPE " +
            "ownerAddresses=${(ownerSession["ntl_address_list"] as? List<*>)?.size ?: -1} " +
            "guestAddresses=${(guestSession["ntl_address_list"] as? List<*>)?.size ?: -1} " +
            "ownerStartValid=${((ownerSession["connecting_start_time"] as? Number)?.toLong() ?: 0L) > 0L} " +
            "guestStartValid=${((guestSession["connecting_start_time"] as? Number)?.toLong() ?: 0L) > 0L}")
        assertNotNull("The owner's server session omitted the opponent", ownerPeer)
        assertNotNull("The guest's server session omitted the opponent", guestPeer)
        assertEquals("The room did not signal the start of the match", "YES", goState)
        Log.i("PeerlinkUpdatedRoomTest", "LAB_SERVER_MATCH_SESSION_READY " +
            "ownerP2p=${ownerSession["game_sycom"] == "P2P"} guestP2p=${guestSession["game_sycom"] == "P2P"}")
        // Do not report connection success without actual native engines.
    }
}
