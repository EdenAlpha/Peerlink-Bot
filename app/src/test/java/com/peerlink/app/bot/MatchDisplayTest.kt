package com.peerlink.app.bot

import org.junit.Assert.assertEquals
import org.junit.Test

class MatchDisplayTest {
    @Test fun holdsOnlyShortInputGaps() {
        val state = MatchDisplay()
        assertEquals(0L, state.update(true, false, 10L, 15L))
        assertEquals(10L, state.update(true, true, 10L, 30L))
        assertEquals(10L, state.update(true, false, 0L, 90L))
        assertEquals(10L, state.update(true, false, 11L, 189L))
        assertEquals(0L, state.update(true, false, 12L, 190L))
        assertEquals(17L, state.update(true, true, 17L, 240L))
    }

    @Test fun releasesImmediatelyAtBreaksAndNeverReusesAnOldFrame() {
        val state = MatchDisplay()
        assertEquals(301L, state.update(true, true, 301L, 500L))
        assertEquals(0L, state.update(false, true, 302L, 501L))
        assertEquals(0L, state.update(true, false, 303L, 510L))
        assertEquals(311L, state.update(true, true, 311L, 650L))
        assertEquals(0L, state.update(true, true, 1L, 700L))
        assertEquals(20L, state.update(true, true, 20L, 800L))
        assertEquals(0L, state.update(true, true, 21L, 799L))
        assertEquals(21L, state.update(true, true, 21L, 801L))
        state.reset()
        assertEquals(0L, state.update(true, false, 21L, 810L))
    }

    @Test fun clockRollbackBetweenMissingSamplesClearsTheHeldFrame() {
        val state = MatchDisplay()
        assertEquals(55L, state.update(true, true, 55, 1000))
        assertEquals(55L, state.update(true, false, 0, 1090))
        assertEquals(0L, state.update(true, false, 0, 1050))
        assertEquals(0L, state.update(true, false, 0, 1091))
        assertEquals(56L, state.update(true, true, 56, 1092))
    }
}
