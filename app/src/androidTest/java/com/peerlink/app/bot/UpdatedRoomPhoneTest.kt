package com.peerlink.app.bot

import android.content.Context
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in gate-only room test using an identity created in the isolated lab app. */
@RunWith(AndroidJUnit4::class)
class UpdatedRoomPhoneTest {
    @Test(timeout = 120_000)
    fun disposableBotCanCreateRoom() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName.endsWith(".enginetest"))
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveRoom") == "true")
        val (_, gate) = UpdatedRoomLab.login(context)
        UpdatedRoomLab.create(gate)
    }
}

/** Test-only helpers; no owner account or normal-app data is used. */
internal object UpdatedRoomLab {
    fun login(context: Context): Pair<BotIdentity, KgsGate> {
        check(context.packageName.endsWith(".enginetest"))
        val identity = BotIdentity.load(context)
        assertNotNull("Create and log in the disposable bot first", identity)

        val endpoint = KgsGate.NatProfile(
            hostAddress = "127.0.0.1", hostPort = 1162,
            reflexiveAddress = BotMode.BOT_FAB_IP, reflexivePort = 1162,
            natType = KgsGate.NatProfile.NAT_P2P_A,
        )
        val gate = KgsGate(identity!!, endpoint, GateProtocol.EFOOTBALL_11_2)
        gate.login()
        Log.i("PeerlinkUpdatedRoomTest", "BOT_ROOM_LOGIN NOERR")

        val squadReady = BotSquad.ensure(gate, identity.entryInfoJson)
        Log.i("PeerlinkUpdatedRoomTest", "BOT_ROOM_SQUAD ${if (squadReady) "READY" else "UNAVAILABLE"}")
        assertTrue("The disposable bot squad was not ready", squadReady)
        return identity to gate
    }

    fun create(gate: KgsGate): Long {
        val response = gate.createRoom()
        val result = (response["result"] as? String)?.takeIf {
            it.matches(Regex("[A-Z0-9_]{1,64}"))
        } ?: "UNAVAILABLE"
        val roomId = ((response["room_id"] as? Map<*, *>)?.get("id") as? Number)?.toLong() ?: 0L
        Log.i("PeerlinkUpdatedRoomTest", "BOT_ROOM_CREATE $result valid_id=${roomId > 0}")
        assertEquals("The gate did not create a room", "NOERR", result)
        assertTrue("The gate did not return a valid room number", roomId > 0 && gate.roomNumberOf(response).isNotBlank())
        return roomId
    }

    fun verifyOwnedSquad(gate: KgsGate) {
        val flow = BotMatchFlow(gate, gate, BotMatchFlow.SquadSource { emptyList() })
        val response = flow.userSquad(gate, gate.uid)
        assertEquals("The gate could not supply the disposable bot squad", "NOERR", response["result"])
        val roster = response["player_list"] as? List<*> ?: error("Missing test bot roster")
        val parameterCounts = roster.map {
            ((it as? Map<*, *>)?.get("parameters") as? List<*>)?.size ?: -1
        }.distinct().sorted()
        Log.i("PeerlinkUpdatedRoomTest", "BOT_ROOM_SQUAD_SHAPE players=${roster.size} parameterCounts=$parameterCounts")
        val encoded = SquadInput.encode(response, gate.uid, GameDatabaseSchema.CURRENT_VERSION)
        assertTrue("The disposable bot squad was empty", encoded.isNotEmpty())
        Log.i("PeerlinkUpdatedRoomTest", "BOT_ROOM_SQUAD_FORMAT_READY version=11.2.0")
    }
}
