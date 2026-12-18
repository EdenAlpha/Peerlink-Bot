package com.peerlink.app.bot

import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import android.util.Log

/** Test-only server identities; no user game account is used or stored. */
internal data class UpdatedLabPair(
    val owner: KgsGate,
    val guest: KgsGate,
    val ownerNat: KgsGate.NatProfile,
    val guestNat: KgsGate.NatProfile,
    val flow: BotMatchFlow,
    val ownerSquad: ByteArray,
    val guestSquad: ByteArray,
)

internal data class UpdatedLabRoom(
    val pair: UpdatedLabPair,
    val roomId: Long,
    val ownerSession: Map<*, *>,
    val guestSession: Map<*, *>,
    val connectingStart: Long,
    val rules: ByteArray,
    val controllersAllowed: Boolean,
)

internal object UpdatedAuthenticatedPair {
    private fun log(message: String) = Log.i("PeerlinkUpdatedPair", "LAB_AUTH_$message")
    private fun result(label: String, reply: Map<*, *>): String {
        val value = (reply["result"] as? String)?.takeIf { it.matches(Regex("[A-Z0-9_]{1,64}")) }
            ?: "UNAVAILABLE"
        log("$label result=$value")
        return value
    }

    fun login(context: Context, profile: Boolean = false): UpdatedLabPair {
        if (profile) {
            check(context.packageName == "com.peerlink.app.preview.enginetest" &&
                EngineBridge.updatedRoomLab(context) && com.peerlink.app.BuildConfig.DEBUG)
        } else check(context.packageName == "com.peerlink.app.enginetest")
        // Keep both test identities separate from room preferences. Reuse the
        // same two squads for every run of the profiler on this lab device.
        fun lab(slot: String) = object : ContextWrapper(context) {
            override fun getSharedPreferences(name: String, mode: Int) =
                context.getSharedPreferences("cpu_lab_${slot}_$name", mode)
        }
        fun provision(slot: Context) = BotIdentity.load(slot)
            ?: requireNotNull(BotMinter.mint(GateProtocol.EFOOTBALL_11_2)).also { BotIdentity.save(slot, it) }
        val home = if (profile) lab("home").also { provision(it) } else context
        val (ownerIdentity, owner) = UpdatedRoomLab.login(home)
        val guestIdentity = if (profile) provision(lab("away")) else
            requireNotNull(BotMinter.mint(GateProtocol.EFOOTBALL_11_2))
        check(ownerIdentity.userId != guestIdentity.userId)
        val ownerNat = KgsGate.NatProfile("127.0.0.1", 1162, BotMode.BOT_FAB_IP, 1162,
            KgsGate.NatProfile.NAT_P2P_A)
        val guestNat = KgsGate.NatProfile("127.0.0.1", 1163, BotMode.GAME_FAB_IP, 1163,
            KgsGate.NatProfile.NAT_P2P_A)
        val guest = KgsGate(guestIdentity, guestNat, GateProtocol.EFOOTBALL_11_2)
        guest.login()
        check(BotSquad.ensure(guest, guestIdentity.entryInfoJson)) { "Disposable guest squad unavailable" }
        val flow = BotMatchFlow(owner, guest, BotMatchFlow.SquadSource { emptyList() })
        fun squad(gate: KgsGate): ByteArray {
            val reply = flow.userSquad(gate, gate.uid)
            check(reply["result"] == "NOERR") { "Disposable squad lookup failed" }
            return SquadInput.encode(reply, gate.uid, GameDatabaseSchema.CURRENT_VERSION)
        }
        val pair = UpdatedLabPair(owner, guest, ownerNat, guestNat, flow, squad(owner), squad(guest))
        log("IDENTITIES_AND_SQUADS_READY")
        return pair
    }

    fun open(pair: UpdatedLabPair): UpdatedLabRoom {
        val (owner, guest, ownerNat, guestNat, flow) = pair
        val roomId = UpdatedRoomLab.create(owner)
        check(flow.runJoinLadder(roomId, ownerNat, guestNat) == 2L) { "Both lab participants did not join" }
        check(result("OWNER_SIDE", flow.entrySide(owner, roomId, "HOME", true)) == "NOERR")
        check(result("GUEST_SIDE", flow.entrySide(guest, roomId, "AWAY", false)) == "NOERR")
        for ((label, gate) in listOf("OWNER" to owner, "GUEST" to guest)) {
            val quality = BotRelayQuality.roomReport(gate)
            log("${label}_QUALITY measured=${quality.measured} skipped=${quality.skipped}")
            check(!quality.skipped && quality.measured > 0 && quality.result == "NOERR") {
                "Lab relay-quality report unavailable"
            }
            check(result("${label}_ENABLE", flow.checkMatchEnable(gate)) == "NOERR")
        }
        check(result("OWNER_READY", flow.matchReady(owner, roomId, ownerNat)) == "NOERR")
        check(result("GUEST_READY", flow.matchReady(guest, roomId, guestNat)) == "NOERR")
        val deadline = SystemClock.elapsedRealtime() + 30_000
        var nextReady = SystemClock.elapsedRealtime() + 20_000
        var lastGo = ""
        while (SystemClock.elapsedRealtime() < deadline) {
            val room = flow.roomReply(owner, roomId)["room_info"] as? Map<*, *>
            val go = (room?.get("is_go_match") as? String)?.takeIf { it == "YES" || it == "NO" } ?: "UNKNOWN"
            if (go != lastGo) { log("ROOM go=$go"); lastGo = go }
            if (SystemClock.elapsedRealtime() >= nextReady) {
                result("OWNER_READY_RETRY", flow.matchReady(owner, roomId, ownerNat))
                result("GUEST_READY_RETRY", flow.matchReady(guest, roomId, guestNat))
                nextReady = SystemClock.elapsedRealtime() + 20_000
            }
            val os = flow.gameSession(owner, roomId)
            val gs = flow.gameSession(guest, roomId)
            val op = flow.opponentAddress(os, owner.uid)
            val gp = flow.opponentAddress(gs, guest.uid)
            if (go == "YES" && os["result"] == "NOERR" && gs["result"] == "NOERR" &&
                op != null && gp != null) {
                check((op["user_id"] as? Number)?.toLong() == guest.uid)
                check((gp["user_id"] as? Number)?.toLong() == owner.uid)
                check(os["game_sycom"] == "P2P" && gs["game_sycom"] == "P2P")
                val first = (os["connecting_start_time"] as? Number)?.toLong() ?: 0L
                val second = (gs["connecting_start_time"] as? Number)?.toLong() ?: 0L
                check(first in 1..0xffffffffL && first == second) { "Server connection start is inconsistent" }
                val settings = room?.get("room_match_settings") as? Map<*, *>
                val environment = settings?.get("match_env") as? Map<*, *>
                    ?: error("Server room did not provide match rules")
                log("SESSION_READY")
                return UpdatedLabRoom(pair, roomId, os, gs, first, RoomMatchRules.encode(environment),
                    environment["can_use_mobile_controller"] == "YES")
            }
            Thread.sleep(1_000)
        }
        error("The server did not start the disposable lab room")
    }

    /** Call only after both native transports are actually connected. */
    fun confirmConnected(room: UpdatedLabRoom): Long {
        val (owner, guest, _, _, flow) = room.pair
        check(result("OWNER_REPORT", flow.checkResEcho(owner, room.roomId, owner.uid, guest.uid,
            room.ownerSession)) == "NOERR")
        check(result("GUEST_REPORT", flow.checkResEcho(guest, room.roomId, guest.uid, owner.uid,
            room.guestSession)) == "NOERR")
        val deadline = SystemClock.elapsedRealtime() + 45_000
        var ownerDone = false
        var guestDone = false
        while ((!ownerDone || !guestDone) && SystemClock.elapsedRealtime() < deadline) {
            fun finished(g: KgsGate, self: Long, other: Long): Boolean {
                val reply = flow.pollConnectionReport(g, room.roomId, self, other)
                check(reply["result"] == "NOERR") { "Server refused the lab connection check" }
                return when (reply["is_check_finished"]) {
                    "YES" -> { check(reply["error_code"] == "NOERR"); true }
                    "NO" -> false
                    else -> error("Server connection check did not report completion")
                }
            }
            if (!ownerDone) ownerDone = finished(owner, owner.uid, guest.uid)
            if (!guestDone) guestDone = finished(guest, guest.uid, owner.uid)
            if (!ownerDone || !guestDone) Thread.sleep(1_000)
        }
        check(ownerDone && guestDone) { "Server did not confirm both native connections" }
        log("CONNECTION_CONFIRMED")
        var ownerId: Long? = null
        var guestId: Long? = null
        val idDeadline = SystemClock.elapsedRealtime() + 30_000
        while ((ownerId == null || guestId == null) && SystemClock.elapsedRealtime() < idDeadline) {
            if (ownerId == null) ownerId = flow.getGameId(owner, room.roomId)
            if (guestId == null) guestId = flow.getGameId(guest, room.roomId)
            if (ownerId == null || guestId == null) Thread.sleep(500)
        }
        check(ownerId != null && ownerId > 0 && ownerId == guestId) { "Server game IDs unavailable or inconsistent" }
        check(result("OWNER_SESSION_ID", flow.sendSessionId(owner, ownerId)) == "NOERR")
        check(result("GUEST_SESSION_ID", flow.sendSessionId(guest, ownerId)) == "NOERR")
        log("GAME_ID_READY")
        return ownerId
    }
}
