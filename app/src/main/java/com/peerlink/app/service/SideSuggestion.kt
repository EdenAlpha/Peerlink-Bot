package com.peerlink.app.service

import kotlin.math.abs

/**
 * Semi-automatic Home/Away suggestion — pure decision logic, no state.
 *
 * A timing hint for the manual card only. Both players can run connectivity
 * checks repeatedly. The first caller has been Home in some matches and Away
 * in others. The automatic room exchange never depends on this hint.
 *
 * This object only decides, so unit tests pin the behaviour:
 *  - no timestamp → no suggestion (plain manual H/A stays available),
 *  - gaps below MIN_GAP_MS are clock skew or an ambiguous start — never guess,
 *  - gaps above MAX_GAP_MS are times from an older room — never guess,
 *  - a hold on the card (human disagrees) flips the answer exactly once,
 *    no matter which side held.
 */
object SideSuggestion {

    /** Below this the two wall clocks may simply be skewed; stay silent. */
    const val MIN_GAP_MS = 45_000L

    /** Above this the timestamps belong to different rooms; stay silent. */
    const val MAX_GAP_MS = 30L * 60_000L

    /**
     * @param localFirstMs wall-clock time of this phone's first matchmaking STUN
     * @param peerFirstMs  wall-clock time of the peer's, as sent by the peer
     * @param swapped      true after a hold on the suggestion card
     * @return the side THIS phone should play, or null for no suggestion
     */
    fun compute(
        localFirstMs: Long,
        peerFirstMs: Long,
        swapped: Boolean,
    ): MatchControlChannel.Side? {
        if (localFirstMs <= 0L || peerFirstMs <= 0L) return null
        val gap = abs(localFirstMs - peerFirstMs)
        if (gap < MIN_GAP_MS || gap > MAX_GAP_MS) return null
        // A large lead can suggest the creator. The player still decides.
        var side = if (localFirstMs < peerFirstMs) {
            MatchControlChannel.Side.HOME
        } else {
            MatchControlChannel.Side.AWAY
        }
        if (swapped) side = side.opposite()
        return side
    }
}
