package com.peerlink.app.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MatchDeadlineWatchTest {
    @Test fun reproducesThreeConsecutiveOverrunsInPreview27() {
        val w = MatchDeadlineWatch()
        assertNull(w.sample(1189, 68251996, 242, true, "ticks=56 overBudget=3"))
        assertNull(w.sample(1189, 68252998, 269, true, "ticks=39 overBudget=17"))
        assertNull(w.sample(1189, 68254023, 297, true, "ticks=29 overBudget=23"))
        assertEquals(MatchDeadlineWatch.Pressure(53,112),
            w.sample(1189, 68255041, 323, true, "ticks=44 overBudget=13"))
        assertNull(w.sample(1189, 68256071, 350, true, "ticks=51 overBudget=11"))
    }

    private val late = "ticks=48 overBudget=14 tickWallUs=772000"

    @Test fun recordsSustainedMissesDuringLivePlayOnce() {
        val watch = MatchDeadlineWatch()
        assertNull(watch.sample(7, 1000, 6330, true, late))
        assertNull(watch.sample(7, 2000, 6355, true, late))
        assertNull(watch.sample(7, 3000, 6380, true, late))
        assertEquals(MatchDeadlineWatch.Pressure(42, 144), watch.sample(7, 4000, 6405, true, late))
        assertNull(watch.sample(7, 5000, 6430, true, late))
    }

    @Test fun ignoresMenusAndResetsTheStreakOnMissingOrUnrelatedMeasurements() {
        val watch = MatchDeadlineWatch()
        for (second in 1..5L) assertNull(watch.sample(7, second * 1000, 6329, false, late))
        assertNull(watch.sample(7, 6000, 6330, true, late))
        assertNull(watch.sample(7, 7000, 6355, true, late))
        assertNull(watch.sample(7, 8000, 6380, true, "ticks=60 overBudget=3 tickWallUs=400000"))
        assertNull(watch.sample(7, 9000, 6405, true, late))
        assertNull(watch.sample(7, 10000, 6430, true, null))
        assertNull(watch.sample(7, 11000, 6455, true, late))
        assertNull(watch.sample(8, 12000, 6480, true, late))
        assertNull(watch.sample(8, 15000, 6555, true, late))
        assertNull(watch.sample(8, 16000, 6580, true, late))
        assertNull(watch.sample(8, 17000, 6605, true, late))
        assertEquals(MatchDeadlineWatch.Pressure(42, 144), watch.sample(8, 18000, 6630, true, late))
    }
}
