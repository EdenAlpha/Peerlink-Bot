package com.peerlink.app.bot

import org.junit.Assert.*
import org.junit.Test

class HiddenPitchWindowTest {
    private val window = HiddenPitchWindow()

    private fun snapshot(frame: Long, live: Boolean = false, outer: Long = 17L, core: Long = 54L) =
        EngineSnapshot(LongArray(35).apply {
            this[2] = 4; this[3] = 4; this[4] = 4
            this[5] = 5; this[6] = 1
            this[8] = outer; this[9] = core; this[10] = 22
            this[11] = if (live) 1 else 0
            this[16] = 1; this[17] = 1; this[29] = 1
            this[30] = frame
        })

    private fun enter() {
        assertEquals(0L, window.retainUntil(snapshot(100, live = true), 1_000, true))
    }

    @Test fun anOffPitchStateCannotStartSkippingByItself() {
        assertEquals(0L, window.retainUntil(snapshot(10), 500, true))
        enter()
        assertEquals(0L, window.retainUntil(snapshot(114), 1_500, false))
        assertEquals(0L, window.retainUntil(snapshot(127), 2_000, true))
        enter()
        window.clear()
        assertEquals(0L, window.retainUntil(snapshot(114), 1_500, true))
    }

    @Test fun observedRestartKeepsOnlyTheDrawingDecisionAndExpiresEvenIfAdvancing() {
        enter()
        assertEquals(3_000L, window.retainUntil(snapshot(114, outer = 20), 1_500, true))
        val restart = snapshot(127, core = 108)
        assertFalse(restart.canTestPass)
        assertEquals(3_500L, window.retainUntil(restart, 2_000, true))
        for (time in 2_500L..11_000L step 500L) {
            val expiry = window.retainUntil(snapshot(130 + time / 40), time, true)
            assertTrue(expiry in (time + 1)..minOf(time + 1_500L, 11_500L))
        }
        assertEquals(0L, window.retainUntil(snapshot(405), 11_500, true))
        assertEquals(0L, window.retainUntil(snapshot(413), 12_000, true))
    }

    @Test fun invalidStateReleasesAtOnceAndMustReenterLivePlay() {
        for (invalid in listOf(snapshot(130, outer = 21), snapshot(130, outer = 0),
            snapshot(130, core = 110), snapshot(130, outer = 20, core = 108), snapshot(0), snapshot(50),
            snapshot(130).apply { values[34] = 1 }, snapshot(130).apply { values[7] = 1 },
            snapshot(130).apply { values[2] = 5 }, snapshot(130).apply { values[4] = 0 },
            snapshot(130).apply { values[6] = 0 }, EngineSnapshot(longArrayOf()))) {
            enter()
            assertTrue(window.retainUntil(snapshot(114), 1_500, true) > 0)
            assertEquals(0L, window.retainUntil(invalid, 2_000, true))
            assertEquals(0L, window.retainUntil(snapshot(140), 2_500, true))
        }
    }

    @Test fun stalePollReversedTimeAndMissingProgressExpire() {
        for (time in listOf(999L, 2_500L, 5_000L)) {
            enter()
            assertEquals(0L, window.retainUntil(snapshot(114), time, true))
        }
        enter()
        for (time in 1_500L..4_000L step 500L)
            assertTrue(window.retainUntil(snapshot(100), time, true) in (time + 1)..4_500L)
        assertEquals(0L, window.retainUntil(snapshot(100), 4_500, true))
        assertEquals(0L, window.retainUntil(snapshot(110), 5_000, true))
    }

    @Test fun resumingGivesTheNextInterruptionItsOwnDeadline() {
        enter()
        for (time in 1_500L..10_000L step 500L)
            assertTrue(window.retainUntil(snapshot(time), time, true) > time)
        assertEquals(0L, window.retainUntil(snapshot(10_500, true), 10_500, true))
        assertEquals(12_500L, window.retainUntil(snapshot(11_000), 11_000, true))
    }
}
