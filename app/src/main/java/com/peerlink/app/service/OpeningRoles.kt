package com.peerlink.app.service

import com.peerlink.app.service.MatchControlChannel.Side
import com.peerlink.app.tunnel.NativeBackendStats
import java.util.concurrent.ThreadLocalRandom

/** A short-lived exchange. A ticket correlates attempts, it is not an identity credential. */
internal class OpeningRoles(val side: Side, val started: Long, val ticket: Long = ThreadLocalRandom.current().nextLong(1L, Long.MAX_VALUE)) {
    var peerTicket = 0L
        private set
    var matched = false
        private set
    var conflict = false
        private set

    fun receive(theirs: Side, id: Long, echo: Long) {
        if (conflict || matched || id <= 0L || (echo != 0L && echo != ticket)) return
        if (theirs != side.opposite() || id == ticket || (peerTicket != 0L && id != peerTicket)) {
            conflict = true
            return
        }
        peerTicket = id
        matched = echo == ticket
    }

    companion object {
        // Reading the lobby is a separate opt-in from the legacy packet estimate.
        const val ENABLED = "wifi_room_reader_v2"
        const val NETWORK_ONLY = "wifi_room_network_only_v1"

        // Both ends see the same exchange in reverse. Their agreement alone
        // cannot tell us which player owns the room. Require the lobby signal.
        fun corroborate(pattern: Side?, timing: Side?): Side? = pattern?.takeIf { it == timing }

        fun infer(s: NativeBackendStats, after: Long): Side? {
            fun recent(t: Long) = t > after && s.sampleMonoMs - t in 0..30_000L
            fun pair(short: Long, long: Long) =
                recent(short) && recent(long) && long - short in 0..2_000L
            // Either direction seeing both classes is ambiguous. Never use
            // network topology or who sent the first datagram as a tiebreaker.
            return when {
                pair(s.openingShortOut, s.openingLongIn) && !recent(s.openingShortIn) && !recent(s.openingLongOut) -> Side.AWAY
                pair(s.openingShortIn, s.openingLongOut) && !recent(s.openingShortOut) && !recent(s.openingLongIn) -> Side.HOME
                else -> null
            }
        }
    }
}
