package com.peerlink.app.service

import com.peerlink.app.service.MatchControlChannel.Side
import com.peerlink.app.service.RoomEvidence.Signal
import com.peerlink.app.service.RoomScreen.Kind
import org.junit.Assert.*
import org.junit.Test

class RoomSidesTest {
    private val number = "00123456"
    private fun sample(kind: Kind, row: Side? = null, code: String? = null) =
        RoomScreen.Reading(RoomScreen.View(kind, row), code)

    private fun pair(a: RoomEvidence.Proof, b: RoomEvidence.Proof, expected: Side?) {
        val one = RoomExchange(a, 0, 501L)
        val two = RoomExchange(b, 0, 702L)
        fun wire(from: RoomExchange) =
            RoomExchange.Message.parse(("PLM1|" + from.outgoing().encode()).split('|'))!!
        val startA = wire(one)
        val startB = wire(two)
        one.receive(startB)
        two.receive(startA)
        assertNull(one.confirmed)
        assertNull(two.confirmed)
        one.receive(wire(two))
        two.receive(wire(one))
        assertEquals(expected, one.confirmed)
        assertEquals(expected?.opposite(), two.confirmed)
    }

    @Test fun sameNumberOnEnterAndBothLobbies() {
        val a = RoomEvidence()
        val b = RoomEvidence()
        a.record(sample(Kind.ENTER, code = number), 10)
        assertNull(a.proof(300))
        a.record(sample(Kind.LOBBY, code = number), 870)
        b.record(sample(Kind.LOBBY, code = number), 1410)
        assertNull(b.proof(1500))
        b.record(sample(Kind.LOBBY, code = number), 2100)
        pair(a.proof(2200)!!, b.proof(2200)!!, Side.AWAY)
        assertNull(a.proof(125000))
        assertNull(b.proof(125000))
    }

    @Test fun theFirstReadyPlayerCanBeEitherSide() {
        for (row in Side.entries) {
            val a = RoomEvidence()
            val b = RoomEvidence()
            val modal = sample(Kind.WAITING, row)
            val open = sample(Kind.LOBBY, row)
            a.record(modal, 300)
            a.record(modal, 300)
            b.record(open, 330)
            assertNull(a.proof(400))
            assertNull(b.proof(400))
            a.record(modal, 1100)
            b.record(open, 1210)
            pair(a.proof(1300)!!, b.proof(1300)!!, row)
            pair(b.proof(1300)!!, a.proof(1300)!!, row.opposite())
            a.record(sample(Kind.WAITING, row.opposite()), 1900)
            assertNull(a.proof(2000))
        }
    }

    @Test fun noAssignmentFromLobbyAloneOrContradictoryObservations() {
        val room = RoomEvidence.Proof(Signal.ROOM, number)
        val join = RoomEvidence.Proof(Signal.JOIN, number)
        pair(room, room, null)
        pair(join, join, null)
        pair(join, RoomEvidence.Proof(Signal.ROOM, "43214321"), null)
        pair(RoomEvidence.Proof(Signal.WAIT_TOP, null), room, null)
        pair(RoomEvidence.Proof(Signal.WAIT_TOP, number), room, Side.HOME)
        pair(RoomEvidence.Proof(Signal.OTHER_TOP, number), room, null)
        pair(RoomEvidence.Proof(Signal.WAIT_TOP, null), RoomEvidence.Proof(Signal.WAIT_BOTTOM, null), null)
        pair(RoomEvidence.Proof(Signal.WAIT_TOP, number), RoomEvidence.Proof(Signal.OTHER_TOP, "12344321"), null)
        pair(RoomEvidence.Proof(Signal.WAIT_TOP, null), RoomEvidence.Proof(Signal.OTHER_BOTTOM, null), null)
    }

    @Test fun changingOrLeavingTheRoomDiscardsEvidence() {
        val a = RoomEvidence()
        a.record(sample(Kind.ENTER, code = number), 10)
        a.record(sample(Kind.LOBBY, code = number), 710)
        assertEquals(Signal.JOIN, a.proof(720)?.signal)
        a.record(sample(Kind.LOBBY, code = "44445555"), 1450)
        assertNull(a.proof(1460))
        a.record(sample(Kind.LOBBY, code = "44445555"), 2150)
        assertEquals(Signal.ROOM, a.proof(2160)?.signal)
        a.record(sample(Kind.ENTER, code = number), 3000)
        assertNull(a.proof(3100))
        a.record(sample(Kind.LOBBY, code = number), 49000)
        assertNull(a.proof(50000))
    }

    @Test fun freshEchoRequiredEvenIfOneHelloIsLost() {
        val a = RoomExchange(RoomEvidence.Proof(Signal.JOIN, number), 0, 1)
        val b = RoomExchange(RoomEvidence.Proof(Signal.ROOM, number), 0, 2)
        assertFalse(a.outgoing().encode().contains(number))
        b.receive(a.outgoing().copy(echo = 3))
        assertEquals(0L, b.outgoing().echo)
        b.receive(b.outgoing())
        assertFalse(b.conflict)
        b.receive(a.outgoing())
        assertNull(b.confirmed)
        a.receive(b.outgoing())
        assertEquals(Side.AWAY, a.confirmed)
        b.receive(a.outgoing())
        assertEquals(Side.HOME, b.confirmed)
    }

    @Test fun malformedInputsDoNotDecide() {
        assertEquals(number, RoomScreen.parseNumber("Room No. 0012 - 3456"))
        assertEquals(number, RoomScreen.parseNumber("0012–3456"))
        for (text in listOf("012-3456", "0000-0000", "0012-3A56", "00012-3456",
                "0012-3456 0000-1010", "00123456", "Ready 1/2", "1 vs 1 Match Room")) {
            assertNull(RoomScreen.parseNumber(text))
        }
        for (wire in listOf("ROOM3|JOIN|-|8|1", "ROOM3|WAIT_TOP|-|0|1", "ROOM3|BAD|-|8|1",
                "ROOM3|ROOM|00123456|8|1", "OPEN2|A|8|1", "ROOM3|WAIT_TOP|-|1|1")) {
            assertNull(RoomExchange.Message.parse(("PLM1|$wire").split('|')))
        }
    }

    @Test fun visualChecksNeedOneRowAndTheRightScreen() {
        val p = IntArray(640*360)
        fun block(x: Int, y: Int, w: Int, h: Int, c: Int) {
            for (i in y until y+h) p.fill(c, i*640+x, i*640+x+w)
        }
        fun read() = RoomScreen.inspect(p,640,360)
        assertNull(read())
        block(138,63,365,232,0xffffff)
        block(158,238,323,37,0xc7dff5)
        block(529,5,94,18,0xffffff)
        block(534,8,12,12,0x00b950)
        assertNull(read())
        block(550,136,50,14,0x15612a)
        assertEquals(Side.HOME, read()?.readyRow)
        assertEquals(Kind.WAITING, read()?.kind)
        block(550,208,50,14,0x15612a)
        assertNull(read())
        block(550,136,50,14,0)
        assertEquals(Side.AWAY, read()?.readyRow)
        block(529,5,94,18,0)
        assertNull(read())
    }
}
