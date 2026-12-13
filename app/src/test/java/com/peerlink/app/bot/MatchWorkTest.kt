package com.peerlink.app.bot

import org.junit.Assert.*
import org.junit.Test

class MatchWorkTest {
    @Test fun checksReturnImmediatelyAfterStablePlay() {
        val monitor = StartupDiagnosticSchedule()
        assertTrue(monitor.due(0, false))
        assertFalse(monitor.due(4999, false))
        assertTrue(monitor.due(5000, false))
        assertFalse(monitor.due(10000, true))
        assertFalse(monitor.due(34999, true))
        assertFalse(monitor.due(35000, true))
        assertTrue(monitor.due(35001, false))
        assertFalse(monitor.due(35002, false))
        assertTrue(monitor.due(40001, false))
    }

    @Test fun onlyStablePlayEliminatesOptionalStartupDumps() {
        val reduced = StartupDiagnosticSchedule()
        val regular = StartupDiagnosticSchedule()
        val polls = 0L until 300_000L step 500L
        assertEquals(0, polls.count { reduced.due(it, true) })
        assertEquals(60, polls.count { regular.due(it, false) })
    }

    @Test fun aFailureDuringPlayResumesStartupDetailsOnceEvenInsideTheFiveSecondInterval() {
        val monitor = StartupDiagnosticSchedule()
        assertTrue(monitor.due(1_000, false))
        assertFalse(monitor.due(1_500, true))
        assertTrue(monitor.due(1_500, false))
        assertFalse(monitor.due(1_500, false))
        assertFalse(monitor.due(6_499, false))
        assertTrue(monitor.due(6_500, false))
        assertFalse(monitor.due(90_000, true))
        assertTrue(monitor.due(90_500, false))
    }
}
