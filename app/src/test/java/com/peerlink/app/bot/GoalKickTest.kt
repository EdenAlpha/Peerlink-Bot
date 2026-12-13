package com.peerlink.app.bot

import org.junit.Assert.*
import org.junit.Test

class GoalKickTest {
    // The export gives the spot, side, selection and owner. Reconstruct a
    // keeper set back for a run-up and give him an unobstructed outlet.
    private fun setup(side: Int = 0, end: Int = -1, flank: Int = -1): BotPlayState {
        val keeper = side * 11
        val other = 11 - keeper
        val spot = PitchPoint(end * 47.76f, flank * 3f)
        val players = MutableList<PitchPoint?>(22) { id ->
            PitchPoint((if (id / 11 == side) end else -end) * 18f, (id % 11 - 5) * 4f)
        }
        players[keeper] = PitchPoint(end * 51.6f, flank * 4.2f)
        players[other] = PitchPoint(-end * 50f, 0f)
        players[keeper + 2] = PitchPoint(end * 34f, flank * 15f)
        return BotPlayState(1508, side, keeper, keeper, keeper, other, spot, 0.11f, PitchPoint(0f, 0f), players)
    }

    @Test fun keeperCanTakeThePlacedBallAfterTheRunUpIsConfirmed() {
        for (side in 0..1) for (end in listOf(-1, 1)) for (flank in listOf(-1, 1)) {
            val tracker = BotControlTracker()
            val brain = BotBrain()
            val raw = setup(side, end, flank)
            assertEquals(-2, raw.forControl().owner)
            assertNull(brain.decide(tracker.resolve(raw)).action)
            val ready = tracker.resolve(raw.copy(frame = raw.frame + 2))
            val plan = brain.decide(ready)
            assertEquals(raw.ownKeeper, ready.owner)
            assertTrue(plan.action == BotAction.PASS || plan.action == BotAction.CLEAR)
            assertTrue(plan.stick.x * end < 0f)
            assertFalse(plan.stick.sprint)
        }
    }

    @Test fun unknownOwnerMayPrecedeTheConfirmationButCannotTriggerTheKick() {
        val tracker = BotControlTracker()
        val raw = setup()
        tracker.resolve(raw.copy(frame = 1503, owner = -2))
        assertFalse(tracker.resolve(raw.copy(frame = 1506, owner = -2)).placedGoalKick)
        assertTrue(tracker.resolve(raw).placedGoalKick)
        tracker.reset()
        assertFalse(tracker.resolve(raw.copy(frame = 1510)).placedGoalKick)
    }

    @Test fun rejectStaleOwnershipAndOtherRestarts() {
        val raw = setup()
        val cases = listOf(
            raw.copy(owner = -1), raw.copy(owner = 11), raw.copy(ownKeeper = -1),
            raw.copy(defendingFreeKick = true), raw.copy(estimatedSelection = true),
            raw.copy(selected = -1), raw.copy(height = 1.4f),
            raw.copy(velocity = PitchPoint(1.2f, 0f)),
            raw.copy(ball = PitchPoint(-47.6f, -3f)),
            raw.copy(ball = PitchPoint(-47.76f, 0f)),
            raw.copy(ball = PitchPoint(47.76f, -3f)),
            raw.copy(players = raw.players.toMutableList().apply { this[5] = null }),
            raw.copy(players = raw.players.toMutableList().apply { this[7] = raw.ball }),
            raw.copy(players = raw.players.toMutableList().apply { this[0] = PitchPoint(-44f, -3f) }),
        )
        for (bad in cases) {
            val tracker = BotControlTracker()
            tracker.resolve(raw)
            assertFalse(tracker.resolve(bad.copy(frame = 1510)).placedGoalKick)
        }
        for (frame in listOf(1400, 1508, 1525)) {
            val tracker = BotControlTracker()
            tracker.resolve(raw)
            assertFalse(tracker.resolve(raw.copy(frame = frame)).placedGoalKick)
        }
    }

    @Test fun attemptsAreSpacedAndBoundedUntilTheBallMoves() {
        val tracker = BotControlTracker()
        val raw = setup()
        val sent = mutableListOf<Int>()
        for (i in 0..399 step 3) {
            val ready = tracker.resolve(raw.copy(frame = 1508 + i))
            if (ready.placedGoalKick && tracker.canKick(ready)) {
                tracker.kickSent(ready)
                sent.add(i)
            }
        }
        assertEquals(listOf(3, 36, 69), sent)
        tracker.resolve(raw.copy(frame = 1910, ball = PitchPoint(-33f, 1f)))
        tracker.resolve(raw.copy(frame = 1913))
        val ready = tracker.resolve(raw.copy(frame = 1916))
        assertTrue(ready.placedGoalKick && tracker.canKick(ready))
    }
}
