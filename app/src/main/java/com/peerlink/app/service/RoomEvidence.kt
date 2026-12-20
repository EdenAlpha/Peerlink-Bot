package com.peerlink.app.service

import com.peerlink.app.service.MatchControlChannel.Side
import com.peerlink.app.tunnel.RoomFingerprint
import java.security.MessageDigest
import kotlin.math.abs
import java.util.concurrent.ThreadLocalRandom

/** One connection or rematch, one unambiguous room. All times are elapsed time. */
internal class RoomEvidence {
    enum class Signal(val side: Side?) {
        ROOM(null), JOIN(Side.AWAY), WAIT_TOP(Side.HOME), WAIT_BOTTOM(Side.AWAY),
        OTHER_TOP(Side.AWAY), OTHER_BOTTOM(Side.HOME),
        NET_CREATE(Side.HOME), NET_JOIN(Side.AWAY);
        val network get() = this == NET_CREATE || this == NET_JOIN
        val waiting get() = this == WAIT_TOP || this == WAIT_BOTTOM
        val authoritative get() = this == JOIN || waiting
    }

    class Proof @JvmOverloads constructor(
        val signal: Signal,
        val number: String?,
        val setupAgeMs: Long? = null,
        val lobbyMs: Long? = null,
    ) {
        companion object {
            fun fromTraffic(observation: RoomFingerprint.Observation?, now: Long): Proof? {
                if (observation?.usable(now) != true) return null
                val signal = if (observation.action == RoomFingerprint.Action.CREATE) Signal.NET_CREATE else Signal.NET_JOIN
                val setup = observation.setupAt ?: return null
                val followUp = observation.followUpAt ?: return null
                return Proof(signal, null, now - setup, followUp - observation.roomAt)
            }
        }
    }
    private var searchScreens = 0
    private var lobbies = 0
    private var readable = 0
    private var singleReady = 0
    private var revisits = 0
    fun summary() = "search=$searchScreens lobby=$lobbies numbers=$readable singleReady=$singleReady returns=$revisits conflict=$conflict"

    private var entered: String? = null
    private var enteredAt = -1L
    private var room: String? = null
    private var count = 0
    private var joined = false
    private var mark: Signal? = null
    private var marks = 0
    private var lastMark = -1L
    private var lastRoom = -1L
    var conflict = false
        private set
    private var lastVisible = -1L
    private var misses = 0

    fun missedFrame() {
        // A transition to team setup also hides the lobby. Hold the evidence
        // for the preparation gate until a *return* is actually visible.
        if (misses < 2) misses++
    }

    private fun clearReady() {
        mark = null
        marks = 0
        lastMark = -1L
        conflict = false
    }

    private fun clearLobby() {
        room = null
        count = 0
        lastRoom = -1L
        joined = false
        clearReady()
    }

    fun record(reading: RoomScreen.Reading, now: Long) {
        val code = reading.code
        val view = reading.view
        if (misses >= 2 && lastVisible >= 0 && now - lastVisible >= 4_000L &&
            (room != null || mark != null) && view.kind != RoomScreen.Kind.WAITING) {
            revisits++
            clearLobby()
        }
        misses = 0
        lastVisible = now
        if (code != null) readable++
        if (view.readyRow != null) singleReady++
        if (view.kind == RoomScreen.Kind.ENTER) {
            searchScreens++
            clearLobby()
            // A fading dialog sometimes loses its last digit. Keep a recent
            // valid read only across the same brief transition.
            if (code != null || now - enteredAt > 2_500L) {
                entered = code
                enteredAt = now
            }
            return
        }
        if (view.kind == RoomScreen.Kind.LOBBY) lobbies++
        if ((lastRoom >= 0 && now - lastRoom > MAX_AGE) ||
            (lastRoom < 0 && lastMark >= 0 && now - lastMark > MAX_AGE)) clearLobby()
        if (view.kind == RoomScreen.Kind.LOBBY && code != null) {
            if (room != null && code != room) {
                revisits++
                clearLobby()
            }
            if (room == null) {
                joined = code == entered && now - enteredAt in 1..45_000L
                entered = null
            }
            if (room != code || now - lastRoom >= 250L) count++
            room = code
            lastRoom = now
        }
        val row = view.readyRow
        if (row == null) {
            // A player may cancel To Match or the opponent may leave. An
            // open lobby without a mark must not reuse the previous press.
            if (view.kind == RoomScreen.Kind.LOBBY) clearReady()
            return
        }
        val current = when (view.kind) {
            RoomScreen.Kind.WAITING -> if (row == Side.HOME) Signal.WAIT_TOP else Signal.WAIT_BOTTOM
            RoomScreen.Kind.LOBBY -> if (row == Side.HOME) Signal.OTHER_TOP else Signal.OTHER_BOTTOM
            RoomScreen.Kind.ENTER -> return
        }
        if ((joined && current.side != Side.AWAY) || (mark != null && current != mark)) {
            conflict = true
            return
        }
        if (lastMark >= 0 && now - lastMark < 250L) return
        if (lastMark >= 0 && now - lastMark > 4_000L) marks = 0
        lastMark = now
        mark = current
        marks++
    }

    fun proof(now: Long): Proof? {
        if (conflict) return null
        val code = room?.takeIf { (joined || count >= 2) && now - lastRoom in 0..MAX_AGE }
        val observed = mark?.takeIf { marks >= 2 && now - lastMark in 0..MAX_AGE }
        val signal = when {
            observed?.waiting == true -> observed
            joined && code != null -> Signal.JOIN
            observed != null -> observed
            code != null -> Signal.ROOM
            else -> return null
        }
        return Proof(signal, code)
    }

    companion object { private const val MAX_AGE = 120_000L }
}

/** The comparison tag is either a room comparison or two elapsed durations.
 * No screenshots, player names, or actual room numbers are sent. This
 * correlates observations between trusted peers and provides no authentication. */
internal class RoomExchange(
    private val proof: RoomEvidence.Proof,
    val started: Long,
    private val ticket: Long = ThreadLocalRandom.current().nextLong(1L, Long.MAX_VALUE)
) {
    data class Message(val signal: RoomEvidence.Signal, val tag: String, val id: Long, val echo: Long) {
        fun encode() = "ROOM3|${signal.name}|$tag|$id|$echo"

        companion object {
            private val tagPattern = Regex("[0-9a-f]{24}")
            fun parse(parts: List<String>): Message? {
                if (parts.size != 6 || parts[0] != "PLM1" || parts[1] != "ROOM3") return null
                val signal = RoomEvidence.Signal.entries.firstOrNull { it.name == parts[2] } ?: return null
                val tag = parts[3]
                if (signal.network) {
                    if (timing(tag) == null) return null
                } else {
                    if (tag != "-" && !tagPattern.matches(tag)) return null
                    if (tag == "-" && (signal == RoomEvidence.Signal.JOIN || signal == RoomEvidence.Signal.ROOM)) return null
                }
                val id = parts[4].toLongOrNull() ?: return null
                val echo = parts[5].toLongOrNull() ?: return null
                if (id <= 0 || echo < 0 || id == echo) return null
                return Message(signal, tag, id, echo)
            }
        }
    }

    private data class Timing(val setupAge: Long, val lobby: Long)

    private companion object {
        private val durations = Regex("""t([0-9]{1,5})r([0-9]{1,6})""")
        fun timing(tag: String): Timing? {
            val fields = durations.matchEntire(tag)?.groupValues ?: return null
            val age = fields[1].toLong()
            val lobby = fields[2].toLong()
            if (age > RoomFingerprint.MAX_SETUP_AGE || lobby <= 0L ||
                age + lobby >= RoomFingerprint.MAX_ROOM_AGE) return null
            return Timing(age, lobby)
        }
    }

    private fun tag(id: Long): String {
        if (proof.signal.network) return "t${proof.setupAgeMs}r${proof.lobbyMs}"
        val code = proof.number ?: return "-"
        val digest = MessageDigest.getInstance("SHA-256").digest("PeerLink/room/$id/$code".toByteArray())
        return digest.take(12).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
    }

    private val localTag = tag(ticket)
    private var other: Message? = null
    var conflict = false
        private set
    var confirmed: Side? = null
        private set

    fun outgoing() = Message(proof.signal, localTag, ticket, other?.id ?: 0L)

    fun receive(peer: Message) {
        if (conflict || confirmed != null || peer.id == ticket || (peer.echo != 0L && peer.echo != ticket)) return
        val first = other
        if (first != null && (peer.id != first.id || peer.signal != first.signal || first.tag != peer.tag)) {
            conflict = true
            return
        }
        val mine = proof.signal
        val theirs = peer.signal
        if (mine.network || theirs.network) {
            // Two different room actions, two recent setup transitions and
            // fresh ticket echoes. A screen observation cannot fill a missing
            // half of a network pair, or vice versa. No wall clock comparison.
            val here = timing(localTag)
            val there = timing(peer.tag)
            if (!mine.network || !theirs.network || mine == theirs || here == null || there == null ||
                abs(here.setupAge - there.setupAge) > 10_000L) {
                conflict = true
                return
            }
            // The creator should have been in the room longer by the time
            // both phones reach the follow-up. Close calls stay manual.
            val lead = if (mine == RoomEvidence.Signal.NET_CREATE) here.lobby - there.lobby
                else there.lobby - here.lobby
            if (lead < 2_000L) {
                conflict = true
                return
            }
            other = peer
            if (peer.echo == ticket) confirmed = mine.side
            return
        }
        val comparable = localTag != "-" && peer.tag != "-"
        val sameRoom = comparable && peer.tag == tag(peer.id)
        val conflictingSides = mine.side != null && mine.side == theirs.side
        val readyPair = mine.side != null && theirs.side != null && mine.waiting != theirs.waiting
        // An unblocked lobby with a green mark is insufficient by itself.
        // Require a local dialog or a successful Enter -> same room sequence.
        if ((comparable && !sameRoom) || conflictingSides || (mine.waiting && theirs.waiting) ||
            (!mine.authoritative && !theirs.authoritative) || (!sameRoom && !readyPair)) {
            conflict = true
            return
        }
        other = peer
        if (peer.echo == ticket) confirmed = mine.side ?: theirs.side?.opposite()
    }
}
