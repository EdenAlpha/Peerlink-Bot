package com.peerlink.app.service

import com.peerlink.app.service.MatchControlChannel.Side
import com.peerlink.app.service.RoomEvidence.Signal
import com.peerlink.app.service.RoomScreen.Kind
import com.peerlink.app.tunnel.RoomTraffic
import com.peerlink.app.tunnel.RoomTraffic.Cue
import org.junit.Assert.*
import org.junit.Test

class RoomWatchTest {
    private val number = "12345678"
    private fun read(kind: Kind, code: String? = number, row: Side? = null) =
        RoomScreen.Reading(RoomScreen.View(kind, row), code)

    @Test fun stillWakesAfterSixMinutesOrAnHourWithoutTraffic() {
        val watch = RoomWatch(0)
        assertEquals(0L, watch.delayMs(0, -1))
        watch.finished(359_000, false)
        assertTrue(watch.delayMs(360_000, -1) > 0)
        assertEquals(0L, watch.delayMs(360_000, 360_000))
        watch.finished(360_100, false)
        assertTrue(watch.delayMs(360_400, 360_000) > 0)
        assertEquals(0L, watch.delayMs(360_700, 360_000))
        watch.finished(3_600_000, false)
        assertTrue(watch.delayMs(3_601_000, 360_000) > 0)
        assertEquals(0L, watch.delayMs(3_605_500, 360_000))
        watch.finished(3_605_550, true)
        assertEquals(0L, watch.delayMs(3_606_150, 360_000))
    }

    @Test fun recordedBurstsAndNoDependenceOnExactRequestSize() {
        for ((base, expansion) in listOf(699 to 418, 695 to 172, 747 to 188)) {
            val w = RoomTraffic.Window()
            val flow = RoomTraffic(w)
            flow.accept(base, true, 500)
            flow.accept(346, false, 5_000)
            flow.accept(0, true, 5_001) // retransmitted bytes already acknowledged
            flow.accept(base + expansion - 346, true, 5_003)
            assertEquals(-1L, w.lastCueMs)
            flow.accept(base, true, 6_250)
            assertEquals(6_250L, w.lastCueMs)
            val cue = if (expansion == 418) Cue.EXPANSION_418 else Cue.EXPANSION_172_188
            assertTrue(w.summary().contains("$cue=1"))
            assertFalse(w.summary().contains(base.toString()))
        }
    }

    @Test fun slowerRepeatStillWakesReaderWhenOtherRequestsIntervene() {
        val w = RoomTraffic.Window()
        val flow = RoomTraffic(w)
        flow.accept(699, true, 100)
        flow.accept(699, true, 8300)
        flow.accept(1155, true, 15400)
        flow.accept(887, true, 18100)
        flow.accept(699, true, 19500)
        assertEquals(8300L, w.lastCueMs)
        val watch = RoomWatch(0)
        watch.finished(21000, false)
        assertEquals(0L, watch.delayMs(21900, w.lastCueMs))
        // Do not infer a side even if this happens to be a real join.
        assertNull(RoomEvidence().proof(21900))
    }

    @Test fun incompletePushAndDifferentFlowsCannotCompletePattern() {
        val w = RoomTraffic.Window()
        val a = RoomTraffic(w)
        val b = RoomTraffic(w)
        a.accept(695, true, 0)
        b.accept(867, true, 2000)
        b.accept(695, true, 2950)
        a.accept(500, false, 3000)
        a.accept(367, true, 8000)
        a.accept(695, true, 9200)
        assertEquals(-1L, w.lastCueMs)
        a.accept(867, true, 9205)
        a.accept(695, true, 16000)
        assertEquals(-1L, w.lastCueMs)
    }

    @Test fun freshConnectionWindowAndMonotonicSignals() {
        val w = RoomTraffic.Window()
        val a = RoomTraffic(w)
        a.accept(671, true, 100)
        a.accept(686, true, 3100)
        a.accept(699, true, 5800)
        assertEquals(5800L, w.lastCueMs)
        assertTrue(w.summary().contains("MENU=1"))
        a.accept(699, true, 11600)
        assertEquals(11600L, w.lastCueMs)
        w.signal(Cue.CONNECTIVITY, 7000)
        assertEquals(11600L, w.lastCueMs)
        val next = RoomTraffic.Window()
        RoomTraffic(next).accept(699, true, 15400)
        a.accept(699, true, 15700)
        assertEquals(-1L, next.lastCueMs)
        assertNull(RoomEvidence().proof(15700))
    }

    @Test fun preserveLobbyWhileEnteringSetupButDiscardReadyOnVisibleReturn() {
        val evidence = RoomEvidence()
        evidence.record(read(Kind.LOBBY, row = Side.AWAY), 100)
        evidence.record(read(Kind.LOBBY, row = Side.AWAY), 980)
        evidence.missedFrame()
        evidence.missedFrame()
        assertEquals(Signal.OTHER_BOTTOM, evidence.proof(30_000)?.signal)
        evidence.record(read(Kind.LOBBY), 30_050)
        assertNull(evidence.proof(30_100))
        evidence.record(read(Kind.LOBBY), 31_000)
        assertEquals(Signal.ROOM, evidence.proof(31_050)?.signal)
    }

    @Test fun cancelledReadyAndReversedRoles() {
        val e = RoomEvidence()
        e.record(read(Kind.WAITING, null, Side.HOME), 500)
        e.record(read(Kind.WAITING, null, Side.HOME), 1200)
        assertEquals(Signal.WAIT_TOP, e.proof(1200)?.signal)
        e.record(read(Kind.LOBBY), 2000)
        assertNull(e.proof(2100))
        e.record(read(Kind.ENTER, "98765432"), 2400)
        e.missedFrame()
        e.missedFrame()
        e.record(read(Kind.LOBBY, "98765432"), 8100)
        assertEquals(Signal.JOIN, e.proof(8200)?.signal)
        assertEquals("98765432", e.proof(8200)?.number)
    }

    @Test fun abandonedSetupNeedsQuietAndTwoMatchingVisibleReads() {
        val check = SetupReturn()
        assertFalse(check.sample(1000, true, 0, 0))
        assertFalse(check.sample(3000, true, 0, 0))
        assertTrue(check.sample(5000, true, 0, 0))
        assertFalse(check.verified())
        check.picture(read(Kind.WAITING, null, Side.HOME), 5100)
        check.picture(read(Kind.LOBBY), 5800)
        check.picture(read(Kind.LOBBY, "98765432"), 6500)
        assertFalse(check.verified())
        check.picture(read(Kind.LOBBY, "98765432"), 7200)
        assertTrue(check.sample(7300, true, 0, 0))
        assertTrue(check.verified())
        assertFalse(check.sample(7900, true, 26, 0))
        assertFalse(check.verified())
        for (i in 8L..28L) assertFalse(check.sample(i*1000, false, 0, 0))
    }
}
