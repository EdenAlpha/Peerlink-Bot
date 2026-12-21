package com.peerlink.app.bot

import org.junit.Assert.*
import org.junit.Test

class HalftimeControlsTest {
    private val control = HalftimeControls()
    private val keys = mutableListOf<Boolean>()
    private fun view(menu: Int, frame: Long = 5516) = EngineSnapshot(LongArray(35).apply {
        this[2] = 4; this[3] = 4; this[4] = 4
        this[8] = 21; this[9] = 54; this[10] = 22
        this[30] = frame
        this[32] = menu.toLong()
    })
    private fun sample(now: Long, state: EngineSnapshot, available: Boolean = true) =
        control.step(state, now, available) { keys.add(it) }

    @Test fun samsungPresentationDoesNotSitWithoutInputForSixtySeconds() {
        val presses = (0L..60_500L step 500L).filter { sample(it, view(6)) != null }
        assertEquals(listOf(1_500L, 5_000L, 10_000L), presses)
        assertEquals(listOf(true, true, true), keys)
        assertNull(sample(60_806, view(4)))
        assertNull(sample(62_316, view(1)))
    }

    @Test fun shortIntroDoesNotConsumeTheMenuPresses() {
        assertNull(sample(0, view(6)))
        assertNull(sample(500, view(6)))
        assertNull(sample(1000, view(2)))
        assertNotNull(sample(1500, view(3)))
        assertNull(sample(2000, view(5)))
        assertNotNull(sample(4000, view(5)))
        assertNull(sample(7000, view(3)))
        assertEquals(listOf(false, false), keys)
    }

    @Test fun skipDoesNotDelayContinueAndFinishingSuppressesStaleButtons() {
        sample(0, view(6))
        assertNotNull(sample(1500, view(6)))
        assertNotNull(sample(2000, view(5)))
        assertNull(sample(2500, view(4)))
        assertNull(sample(5000, view(3)))
        assertNull(sample(5500, view(6)))
        assertNull(sample(9000, view(6)))
        assertEquals(listOf(true, false), keys)
    }

    @Test fun noInputDuringPlayUnknownMenuLostConnectionHeldButtonOrResults() {
        for (s in listOf(view(0), view(1), view(2), view(4), view(6,0),
            view(6).apply { values[8]=17 }, view(6).apply { values[3]=0 },
            view(5).apply { values[34]=1 }, view(3).apply { values[7]=1 })) {
            control.reset()
            sample(0, s)
            sample(2000, s)
        }
        control.reset()
        sample(0, view(6))
        sample(2000, view(6, 5517))
        sample(3000, view(6, 5517))
        sample(4000, view(6, 5517), false)
        sample(5000, view(3), false)
        assertTrue(keys.isEmpty())
    }

    @Test fun rejectedNativeInputIsBoundedAndNeverTreatedAsAPress() {
        var tries = 0
        for (time in 0L..60_000L step 500L) {
            assertNull(control.step(view(6), time, true) { tries++; false })
        }
        assertEquals(3, tries)
    }
}
