package com.peerlink.app.bot

import org.junit.Assert.*
import org.junit.Test

internal fun observation(frame: Int = 1, side: Int = 0): IntArray {
    val s = IntArray(56)
    s[0] = frame
    s[1] = side
    s[2] = side * 11 + 6
    s[3] = s[2]
    s[4] = side * 11
    s[5] = 11 - s[4]
    s[8] = 100
    for (id in 0..21) {
        val i = id % 11
        s[12+id*2] = (if (id < 11) 1 else -1) * (-51000 + i * 5200)
        s[13+id*2] = (i % 5 - 2) * 6000
    }
    s[12+s[2]*2] = -100
    s[13+s[2]*2] = 0
    return s
}

class DecisionCoreTest {
    @Test fun keepsTheOpeningDecisionAndIgnoresOldFrames() {
        for (side in 0..1) {
            val core = DecisionCore()
            val s = observation(10, side)
            val first = core.decide(s)!!
            assertEquals("PASS", first.action)
            assertNull(core.decide(s))
            assertNull(core.decide(observation(9, side)))
            assertNull(core.decide(observation(11, 1-side)))
            assertNotNull(core.decide(observation(11, side)))
            core.reset()
            assertEquals(first, core.decide(s))
        }
    }

    @Test fun invalidSnapshotsDoNotAdvanceTheTimeline() {
        val core = DecisionCore()
        assertNull(core.decide(null))
        for (size in listOf(0, 4, 55, 57)) assertNull(core.decide(IntArray(size)))
        for ((slot, value) in listOf(0 to 0, 1 to 3, 2 to 15, 3 to 22, 11 to -1))
            assertNull(core.decide(observation(100).also { it[slot] = value }))
        assertNotNull(core.decide(observation()))
    }

    @Test fun sideChangeNeedsResetAndDoesNotCarryMotionAcrossMatches() {
        val core = DecisionCore()
        core.decide(observation())
        assertNull(core.decide(observation(2, 1)))
        core.reset()
        val away = observation(2, 1)
        assertEquals(DecisionCore().decide(away), core.decide(away))
    }

    @Test fun noHeldInputsAtGoalOrFreeKick() {
        val core = DecisionCore()
        val stop = DecisionCore.Recommendation(0f, 0f, false, null, -1)
        core.decide(observation().also { it[6] = 51000 })
        assertEquals(stop, core.decide(observation(3).also { it[6] = 53200 }))
        assertEquals(stop, core.decide(observation(5).also { it[6] = 50300 }))
        assertEquals("PASS", core.decide(observation(7))!!.action)
        assertEquals(stop, core.decide(observation(8).also { it[11] = 1 }))
    }

    @Test fun doesNotRetainTheInputArray() {
        val core = DecisionCore()
        val other = DecisionCore()
        for (frame in 1..50) {
            val s = observation(frame).apply { this[6] = frame * 24 }
            assertEquals(other.decide(s.clone()), core.decide(s))
            s.fill(Int.MAX_VALUE)
        }
    }
}
