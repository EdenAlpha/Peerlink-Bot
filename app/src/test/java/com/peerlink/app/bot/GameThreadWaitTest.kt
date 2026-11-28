package com.peerlink.app.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GameThreadWaitTest {
    @Test fun recordedOpeningTriggersDuringPlayAndOnlyOnce() {
        val probe = GameThreadWait()
        assertNull(probe.sample(3577, 432941713, 47582127977, 0))
        assertNull(probe.sample(3577, 432942736, 48184158357, 1))
        assertEquals(GameThreadWait.Stall(1543, 965),
            probe.sample(3577, 432944279, 49149207433, 13))
        assertNull(probe.sample(3577, 432945508, 50063207522, 36))
    }

    @Test fun lightWaitsMissingReadsAndAChangedThreadDoNotStartTracing() {
        val probe = GameThreadWait()
        assertNull(probe.sample(21, 1000, 0, 10))
        assertNull(probe.sample(21, 2000, 100_000_000L, 35))
        assertNull(probe.sample(21, 3000, null, 60))
        assertNull(probe.sample(21, 4000, 2_000_000_000L, 85))
        assertNull(probe.sample(22, 5000, 5_000_000_000L, 110))
        assertNull(probe.sample(22, 10000, 9_000_000_000L, 120))
        assertNull(probe.sample(22, 11000, 10_000L, 143))
        assertEquals(GameThreadWait.Stall(1000, 500), probe.sample(22, 12000, 500_010_000L, 169))
    }
}
