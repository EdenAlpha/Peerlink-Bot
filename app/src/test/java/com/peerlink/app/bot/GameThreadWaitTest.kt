package com.peerlink.app.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GameThreadWaitTest {
    @Test fun recordedSlowOpeningTriggersAfterThreeSevereSamples() {
        val probe = GameThreadWait()
        assertNull(probe.sample(3577, 432941713, 47582127977, 0))
        assertNull(probe.sample(3577, 432942736, 48184158357, 1))
        assertEquals(GameThreadWait.Stall(1543, 965, false),
            probe.sample(3577, 432944279, 49149207433, 13))
        assertNull(probe.sample(3577, 432945508, 50063207522, 36))
        assertEquals(GameThreadWait.Stall(1100, 600, true),
            probe.sample(3577, 432946608, 50663207522, 60))
    }

    @Test fun aLateMatchSlowdownStillReportsAfterTheEarlySystemTrace() {
        val probe = GameThreadWait()
        probe.sample(13397, 1000, 900_000_000L, 1)
        assertEquals(GameThreadWait.Stall(1020, 365, false), probe.sample(13397, 2020, 1_265_000_000L, 25))
        assertNull(probe.sample(13397, 3020, 1_900_000_000L, 50))
        assertNull(probe.sample(13397, 221_000, 36_000_000_000L, 6500))
        assertEquals(GameThreadWait.Stall(1100, 700, false),
            probe.sample(13397, 222_100, 36_700_000_000L, 6525))
        assertNull(probe.sample(13397, 223_100, 37_200_000_000L, 6550))
        assertEquals(GameThreadWait.Stall(1000, 500, true),
            probe.sample(13397, 224_100, 37_700_000_000L, 6575))
        for (s in 1L..14L)
            assertNull(probe.sample(13397, 224_100 + 1000*s, 37_700_000_000L + 500_000_000L*s, 6575 + 25*s))
        assertEquals(GameThreadWait.Stall(1000, 500, false),
            probe.sample(13397, 239_100, 45_200_000_000L, 6950))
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
        assertEquals(GameThreadWait.Stall(1000, 500, false), probe.sample(22, 12000, 500_010_000L, 169))
    }
}
