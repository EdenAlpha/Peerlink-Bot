package com.peerlink.app.service

import com.peerlink.app.service.MatchControlChannel.Side
import com.peerlink.app.service.RoomEvidence.Proof
import com.peerlink.app.service.RoomEvidence.Signal
import com.peerlink.app.tunnel.RoomFingerprint
import com.peerlink.app.tunnel.RoomTraffic
import org.junit.Assert.*
import org.junit.Test

class RoomNetworkTest {
    private val gate = 90_000L

    private fun pattern(
        increase: Int,
        base: Int = 699,
        second: Boolean = false,
        extra: Boolean = false,
        omit: Int? = null,
        variant: Int = 0,
    ): RoomFingerprint {
        val window = RoomTraffic.Window(true)
        val main = RoomTraffic(window)
        val other = RoomTraffic(window)
        val at = if (increase == 418) 20_000L else 52_000L
        main.accept(base, true, at)
        if (extra) main.accept(1155, true, at + 300)
        val changed = if (second) other else main
        changed.accept(390, false, at + 1_000)
        changed.accept(0, true, at + 1_050)
        changed.accept(base + increase - 390, true, at + 1_100)
        if (extra) main.accept(947, true, at + 1_300)
        main.accept(base, true, at + 2_500)
        listOf(-43, 119 + variant, 0, -15, -13 + variant, -9, 13 + variant).forEachIndexed { i, delta ->
            if (i != omit) main.accept(base + delta, true, 75_000L + i * 1_000L)
        }
        return window.fingerprint!!
    }

    private fun proof(inc: Int) = Proof.fromTraffic(pattern(inc).inspect(gate), gate)!!
    private fun RoomExchange.wire() = RoomExchange.Message.parse(("PLM1|" + outgoing().encode()).split('|'))!!

    @Test fun actionAndFollowUpCannotFinishWithoutTheSetupSequence() {
        for (i in 0..6) {
            val trace = pattern(172, omit = i)
            assertNull("missing step $i", Proof.fromTraffic(trace.inspect(gate), gate))
        }
        assertNull(Proof.fromTraffic(pattern(418).inspect(80_999L), 80_999L))
        assertNull(Proof.fromTraffic(pattern(418).inspect(111_001L), 111_001L))
        assertNull(pattern(418).inspect(250_000L))
    }

    @Test fun splitWritesExtraRequestsAndParallelConnections() {
        for (inc in listOf(172, 188, 418)) {
            for (base in listOf(695, 699, 747)) {
                val s = pattern(inc, base, second = true, extra = true, variant = 16).inspect(gate)
                assertEquals(if (inc == 418) Signal.NET_CREATE else Signal.NET_JOIN, Proof.fromTraffic(s, gate)?.signal)
            }
        }
        for (inc in listOf(171, 173, 187, 189, 417, 419)) assertNull(pattern(inc).inspect(gate))
    }

    @Test fun twoUnrelatedAnchorsAndBrokenWritesCannotMakeASequence() {
        val w = RoomTraffic.Window(true)
        val a = RoomTraffic(w)
        val b = RoomTraffic(w)
        a.accept(699, true, 0)
        a.accept(871, true, 900)
        b.accept(699, true, 1950)
        assertNull(w.fingerprint!!.inspect(2000))
        a.accept(218, false, 3000)
        a.accept(653, true, 6000)
        a.accept(699, true, 8000)
        assertNull(w.fingerprint.inspect(8001))
        assertNull(RoomTraffic.Window().fingerprint)
    }

    @Test fun freshActionReplacesCompletedRoomAndAmbiguityFailsClosed() {
        val f = pattern(418)
        assertNotNull(Proof.fromTraffic(f.inspect(gate), gate))
        f.record(1, 699, 91_000)
        f.record(1, 871, 92_000)
        f.record(1, 699, 93_000)
        assertEquals(RoomFingerprint.Action.JOIN, f.inspect(93_001)?.action)
        assertNull(Proof.fromTraffic(f.inspect(93_001), 93_001))
        f.record(2, 1117, 94_000)
        f.record(1, 887, 94_200)
        f.record(1, 699, 95_500)
        assertNull(f.inspect(95_600))
        repeat(300) { f.record(1, 699, 96_000L + it) }
        assertNull(f.inspect(96_500))
    }

    @Test fun oppositeRolesAndFreshEchoOnBothPhones() {
        val home = RoomExchange(proof(418), gate, 101)
        val away = RoomExchange(proof(188), gate, 212)
        val h = home.wire()
        val a = away.wire()
        home.receive(a)
        away.receive(h)
        assertNull(home.confirmed)
        assertNull(away.confirmed)
        home.receive(away.wire().copy(echo = 100))
        assertNull(home.confirmed)
        home.receive(away.wire())
        away.receive(home.wire())
        assertEquals(Side.HOME, home.confirmed)
        assertEquals(Side.AWAY, away.confirmed)
    }

    @Test fun rejectEqualRolesMixedModesReversedTimingAndStaleSetup() {
        for (other in listOf(
            proof(418), Proof(Signal.WAIT_BOTTOM, null), Proof(Signal.JOIN, "12345678"),
            Proof(Signal.NET_JOIN, null, 25_000L, 5_000L),
            Proof(Signal.NET_JOIN, null, 9_000L, 57_000L),
            Proof(Signal.NET_JOIN, null, 9_000L, 53_000L),
        )) {
            val home = RoomExchange(proof(418), gate, 101)
            val peer = RoomExchange(other, gate, 212)
            home.receive(peer.wire())
            peer.receive(home.wire())
            assertTrue(home.conflict && peer.conflict)
            assertNull(home.confirmed)
            assertNull(peer.confirmed)
        }
        for (bad in listOf("-", "t30001r100", "t1r0", "t1r190000", "t10r-10", "t1r100|1", "t1r"))
            assertNull(RoomExchange.Message.parse("PLM1|ROOM3|NET_JOIN|$bad|5|0".split('|')))
    }

    @Test fun loadingAtTheGateCanFinishInFlightAndUseTheEarlyHello() {
        val pending = RoomOpening(gate, null)
        val e = RoomEvidence()
        val number = "00123456"
        val peer = RoomExchange(Proof(Signal.ROOM, number), gate, 801L)
        e.record(RoomScreen.Reading(RoomScreen.View(RoomScreen.Kind.ENTER), number), gate - 2_000)
        e.missedFrame()
        assertFalse(pending.finishRead(e.proof(gate), gate))
        pending.receive(peer.wire(), gate + 100)
        assertNull(pending.exchange)
        e.record(RoomScreen.Reading(RoomScreen.View(RoomScreen.Kind.LOBBY), number), gate + 1_300)
        assertTrue(pending.finishRead(e.proof(gate + 1_300), gate + 1_300))
        val ready = pending.exchange!!
        assertNull(ready.confirmed)
        assertEquals(gate, ready.started)
        peer.receive(ready.wire())
        pending.receive(peer.wire(), gate + 2_100)
        assertEquals(Side.AWAY, ready.confirmed)
        assertEquals(Side.HOME, peer.confirmed)
        assertTrue(pending.expired(gate + 8_000))
    }

    @Test fun expiredReaderAndOldResponseDoNotReopenTheAttempt() {
        val p = RoomOpening(gate, null)
        assertFalse(p.expired(gate + 2_999))
        assertTrue(p.expired(gate + 3_000))
        assertFalse(p.finishRead(proof(172), gate + 3_001))
        assertNull(p.exchange)
        val next = RoomOpening(gate + 4_000, null)
        next.receive(RoomExchange(proof(418), gate, 3).wire().copy(echo = 77), gate + 4_010)
        assertTrue(next.finishRead(proof(172), gate + 4_500))
        assertEquals(0L, next.exchange!!.outgoing().echo)
        assertFalse(next.finishRead(proof(418), gate + 4_600))
    }
}
