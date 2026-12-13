package com.peerlink.app.bot

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class BotTacticsTest {
    private fun shape(ball: PitchPoint = PitchPoint(5f, 0f), frame: Int = 200,
                      placement: MutableList<PitchPoint?>.() -> Unit = {}): BotPlayState {
        val players = MutableList<PitchPoint?>(22) { i ->
            if (i < 11) PitchPoint(-35f, 10f + i) else PitchPoint(32f, -8f - i)
        }
        players[0] = PitchPoint(-51f, 0f)
        players[11] = PitchPoint(51f, 0f)
        players[6] = ball
        players.placement()
        return BotPlayState(frame, 0, 6, 6, 0, 11, ball, .1f, PitchPoint(0f, 0f), players)
    }

    @Test fun variedOpeningsAreStableOnRetriesAndRespectEitherDirection() {
        val first = shape(PitchPoint(0f, 0f)) {
            this[7] = PitchPoint(-5f, -7f)
            this[8] = PitchPoint(-5f, 7f)
            this[9] = PitchPoint(-4f, 0f)
        }
        for (sign in listOf(1f, -1f)) {
            val state = first.copy(players = first.players.map { it?.times(sign) })
            val receivers = (0..2).map { seed ->
                val brain = BotBrain(seed)
                val pass = brain.openingPass(state.copy(owner = -2))!!
                assertEquals(pass, brain.decide(state.copy(frame = state.frame + 40)))
                assertEquals(BotAction.PASS, pass.action)
                assertFalse(pass.stick.sprint)
                pass.receiver
            }
            assertEquals(setOf(7, 8, 9), receivers.toSet())
        }
    }

    @Test fun kickoffNeverSelectsABlockedPreferredSideOrChasesAnUnknownCentreBall() {
        val first = shape(PitchPoint(0f, 0f)) {
            this[7] = PitchPoint(-5f, -7f)
            this[8] = PitchPoint(-5f, 7f)
            this[12] = PitchPoint(-2f, -3f)
        }
        for (seed in 0..2) {
            val brain = BotBrain(seed)
            assertEquals(8, brain.decide(first).receiver)
            assertEquals(BotPlay(), brain.decide(first.copy(owner = -2)))
            assertNull(brain.openingPass(first.copy(owner = 12)))
            assertNull(brain.openingPass(first.copy(defendingFreeKick = true)))
        }
        val buttons = BotActionWindow()
        buttons.sent(10L, BotAction.PASS, 6, true)
        assertFalse(buttons.openingAvailable(950))
        assertTrue(buttons.openingAvailable(1010))
    }

    @Test fun takeOpenGrassThenReleaseToProgressWhenTheLaneCloses() {
        val brain = BotBrain()
        val first = shape { this[8] = PitchPoint(13f, 8f) }
        val initial = brain.decide(first)
        assertNull(initial.action)
        assertTrue(initial.stick.sprint && initial.stick.x > .8f)
        val next = shape(PitchPoint(5.8f, 0f),203) {
            this[8] = PitchPoint(13f, 8f)
            this[12] = PitchPoint(10f,-1f)
        }
        assertEquals(8, brain.decide(next).receiver)
    }

    @Test fun noDashOnLooseTouchTightTurnOrEscapeBehind() {
        val ball = PitchPoint(7.1f, 0f)
        val loose = shape(ball) { this[6] = PitchPoint(5f, 0f) }
        assertFalse(BotBrain().decide(loose).stick.sprint)
        val tight = shape {
            this[12] = PitchPoint(7f, 0f)
            this[13] = PitchPoint(8f, 3f)
            this[14] = PitchPoint(8f, -3f)
        }
        val brain = BotBrain()
        val escape = brain.decide(tight)
        assertTrue(abs(escape.stick.y) > .5f)
        assertFalse(escape.stick.sprint)
        assertFalse(brain.carryBetweenKicks(tight).sprint)
    }

    @Test fun defenderMovingIntoRunChangesTheDribbleBeforeContact() {
        fun at(frame: Int, z: Float) = shape(frame = frame) { this[12] = PitchPoint(11f, z) }
        val brain = BotBrain()
        brain.decide(at(200,4.8f))
        val next = brain.decide(at(203,3.7f))
        assertTrue(next.stick.y < 0f)
    }

    @Test fun wideForwardCutsBackRatherThanShootingFromTheEndLine() {
        val state = shape(PitchPoint(48f, 13f)) {
            this[7] = PitchPoint(41f, 2f)
            this[12] = PitchPoint(49f, -12f)
        }
        val play = BotBrain().decide(state)
        assertEquals(BotAction.PASS, play.action)
        assertEquals(7, play.receiver)
        assertTrue(play.stick.y < 0f)
    }

    @Test fun runnerAttackingSpaceGetsALeadPassWithoutWaitingForPressure() {
        val brain = BotBrain()
        brain.decide(shape { this[8] = PitchPoint(18.5f, 3f) })
        val play = brain.decide(shape(frame = 203) { this[8] = PitchPoint(19.1f, 3f) })
        assertEquals(BotAction.THROUGH, play.action)
        assertEquals(8, play.receiver)
    }

    @Test fun noPassWhenBallOffsetExposesThePlayerSideOfTheLane() {
        val s = shape(PitchPoint(5f, 2f)) {
            this[6] = PitchPoint(5f, 0f)
            this[8] = PitchPoint(18f, 1f)
            this[12] = PitchPoint(6f, -.5f)
        }
        val p = BotBrain().decide(s)
        assertNotEquals(8, p.receiver)
        assertFalse(p.stick.sprint)
    }

    @Test fun staleNearbyOwnerLosesToADecisiveTouchButNotAContest() {
        val ball = PitchPoint(3f, 1f)
        val actual = shape(ball) { this[12] = PitchPoint(5f, 1f) }.copy(owner = 12)
        assertEquals(6, actual.forControl().owner)
        val lost = actual.copy(owner = 6, players = actual.players.toMutableList().apply {
            this[6] = PitchPoint(5f, 1f)
            this[12] = ball
        })
        assertEquals(12, lost.forControl().owner)
        assertEquals(6, lost.copy(height = 1.1f).forControl().owner)
        assertEquals(6, lost.copy(players = lost.players.toMutableList().apply {
            this[12] = PitchPoint(4.45f, 1f)
        }).forControl().owner)
        assertEquals(-1, lost.copy(owner = -1).forControl().owner)
    }

    @Test fun inferredTouchTracksWhetherAFastBallIsArrivingOrLeaving() {
        val s = shape().copy(owner = -2, velocity = PitchPoint(6f, 0f))
        val tracker = BotControlTracker()
        tracker.resolve(s.copy(frame = 197, ball = PitchPoint(4.2f, 0f)))
        assertEquals(6, tracker.resolve(s).owner)
        assertEquals(-2, tracker.resolve(s.copy(frame = 203, ball = PitchPoint(5.8f, 0f))).owner)
    }

    @Test fun reconsidersAPreviousPassWhileTheSameCarrierStillHasTheBall() {
        val s = shape {
            this[7] = PitchPoint(18f, -6f)
            this[8] = PitchPoint(18f, 6f)
        }
        val brain = BotBrain()
        val first = brain.decide(s)
        assertEquals(7, first.receiver)
        brain.kicked(s.frame, 6, first.receiver)
        assertEquals(8, brain.decide(s.copy(frame = 214)).receiver)
        val only = s.copy(frame = 215, players = s.players.toMutableList().apply { this[8] = PitchPoint(-35f, 5f) })
        val carry = brain.decide(only)
        assertNull(carry.action)
        assertTrue(carry.stick.sprint)
        assertEquals(7, brain.decide(only.copy(frame = 237)).receiver)
    }
}
