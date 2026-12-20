package com.peerlink.app.service

import com.peerlink.app.core.MatchStats
import com.peerlink.app.core.MatchStatRow
import com.peerlink.app.service.MatchControlChannel.Side
import com.peerlink.app.service.PrimeScreenScoreDetector.Score
import com.peerlink.app.tunnel.NativeBackendStats
import org.junit.Assert.*
import org.junit.Test

class WifiResultTest {
    private val rows = ScoreBoardDetector.STAT_NAMES.map {
        when (it) {
            "Possession" -> MatchStatRow(it, 51, 49)
            "Passes" -> MatchStatRow(it, 110, 127)
            else -> MatchStatRow(it, 1, 2)
        }
    }
    private fun board(r: List<MatchStatRow> = rows) = Score(1, 2, "f33:board", true, MatchStats(r))
    @Test fun onlyTwoIndependentFullBoardsCanConfirm() {
        val c = FinalBoardConsensus()
        c.read(board())
        assertFalse(c.ready)
        c.read(board().copy(finalScreen = false))
        c.read(board().copy(source = "f33:menu"))
        assertNull(c.agreed)
        c.read(board())
        c.read(board().copy(home = 2))
        assertFalse(c.ready)
        c.read(board().copy(home = 2))
        assertTrue(c.ready)
        assertEquals(110 to 127, c.agreed?.stats?.get("Passes"))
    }
    @Test fun recoverMissingRowsWithoutDoubleCounting() {
        val c = FinalBoardConsensus()
        c.read(board(rows.drop(1)))
        c.read(board(rows.dropLast(1)))
        assertFalse(c.ready)
        assertEquals(11, c.agreed?.stats?.rows?.size)
        c.read(board())
        assertEquals(rows, c.agreed?.stats?.rows)
        assertTrue(c.ready)
    }
    @Test fun duplicateRowsBadTotalsAndTiesNeverBecomeZeroes() {
        val c = FinalBoardConsensus()
        val broken = rows.map {
            when (it.name) {
                "Possession" -> it.copy(home = 52)
                "SuccessfulPasses" -> it.copy(away = 135)
                else -> it
            }
        } + rows.last()
        repeat(2) { c.read(board(broken)) }
        repeat(2) { c.read(board(broken.map { if (it.name == "Tackles") it.copy(home = 5) else it })) }
        for (name in listOf("Saves", "Possession", "SuccessfulPasses", "Passes", "Tackles"))
            assertNull(c.agreed?.stats?.get(name))
        c.read(board(broken))
        assertTrue(c.ready)
        assertEquals(1 to 2, c.agreed?.stats?.get("Tackles"))
    }
    @Test fun openingNeedsBothSignalsAndCurrentTickets() {
        val s = NativeBackendStats.EMPTY.copy(sampleMonoMs = 80_000, openingShortOut = 79_000, openingLongIn = 79_800)
        assertEquals(Side.AWAY, OpeningRoles.infer(s, 0))
        assertNull(OpeningRoles.infer(s, 79_100))
        assertNull(OpeningRoles.infer(s.copy(openingShortIn = 79_400), 0))
        assertNull(OpeningRoles.corroborate(Side.HOME, Side.AWAY))
        assertNull(OpeningRoles.corroborate(Side.HOME, null))
        val a = OpeningRoles(Side.HOME, 1, 2)
        a.receive(Side.AWAY, 33, 3)
        assertFalse(a.matched)
        a.receive(Side.AWAY, 33, 0)
        assertFalse(a.matched)
        a.receive(Side.AWAY, 33, 2)
        assertTrue(a.matched)
        val b = OpeningRoles(Side.HOME, 1, 4)
        b.receive(Side.HOME, 5, 4)
        assertTrue(b.conflict)
        assertFalse(b.matched)
    }
    @Test fun liveMenuNeedsBothStreamsAndExpires() {
        val w = ResultWindow()
        val s = NativeBackendStats.EMPTY.copy(sampleMonoMs = 20_000, phaseOutMs = 19_500)
        assertNull(w.update(1000, s, 27, 27))
        val both = s.copy(phaseInMs = 19_800)
        assertEquals(ResultWindow.Cue.RUNNING_MENU, w.update(2000, both, 27, 27))
        assertNull(w.update(72000, both, 27, 27))
    }
    @Test fun lateBoardAfterCloseAndLegacyStats() {
        val w = ResultWindow()
        val s = NativeBackendStats.fromRaw(LongArray(14)).copy(sampleMonoMs = 8000, closingInMs = 7400, closingOutMs = 7450)
        assertEquals(ResultWindow.Cue.CLOSING, w.update(1000, s, 9, 8))
        assertEquals(ResultWindow.Cue.CLOSING, w.update(24000, s.copy(sampleMonoMs = 31000), 0, 0))
        assertNull(w.update(41000, s.copy(sampleMonoMs = 48000), 0, 0))
    }
}
