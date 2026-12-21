package com.peerlink.app.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LateForwardBurstTest {
    private val burst = LateForwardBurst()
    private val match = LateForwardBurst.Match(101, 701)
    private val ms = 1_000_000L

    private fun forward(sentMs: Long, durationMs: Long, observedMs: Long = sentMs) =
        burst.late((sentMs - durationMs) * ms, sentMs * ms, observedMs * ms)

    @Test fun twoIsolatedForwardsDoNotSpendTheRecordingBeforeTheLateBurst() {
        burst.arm(match.pid, match.gameTid, 0)
        assertNull(forward(23_563, 48))
        assertNull(forward(310_513, 55))
        assertNull(forward(337_672, 53))
        assertEquals(match, forward(337_725, 52))
        burst.arm(match.pid, match.gameTid, 340_000 * ms)
        assertNull(forward(343_886, 237))
    }

    @Test fun aRejectedStartCanRetryOnceAtALaterBurstInTheSameMatch() {
        burst.arm(match.pid, match.gameTid, 0)
        assertNull(forward(100, 50))
        val first = requireNotNull(forward(200, 50))
        burst.startFailed(first, 300 * ms)
        assertNull(forward(350, 50))
        assertNull(forward(400, 50))
        assertNull(forward(16_000, 50))
        val second = requireNotNull(forward(16_100, 50))
        burst.startFailed(second, 16_200 * ms)
        assertNull(forward(33_000, 50))
        assertNull(forward(33_100, 50))
    }

    @Test fun onlyFreshCompletionsFromTheCurrentLiveMatchCount() {
        assertNull(forward(40, 40))
        burst.arm(match.pid, match.gameTid, 100 * ms)
        assertNull(forward(110, 60))
        assertNull(forward(240, 37))
        assertNull(forward(500, 50, 1700))
        assertNull(forward(810, 60, 1800))
        // The independent sender can enqueue an earlier completion second.
        assertEquals(match, forward(805, 50, 1800))
        burst.clear()
        assertNull(forward(1820, 50))
        burst.arm(102, 702, 1850 * ms)
        assertNull(forward(1920, 50))
        assertEquals(LateForwardBurst.Match(102, 702), forward(2030, 80))
    }
}
