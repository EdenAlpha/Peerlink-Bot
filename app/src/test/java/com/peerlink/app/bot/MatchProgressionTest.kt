package com.peerlink.app.bot

import org.junit.Assert.*
import org.junit.Test

/** Exercise the app's input decisions across a pair of halves. The numbers are
 * local test samples. No account, room, or native game session is started.
 */
class MatchProgressionTest {
    private fun match(frame: Int, home: Boolean) = LongArray(35).apply {
        this[2] = 4
        this[3] = 4
        this[4] = 4
        this[5] = 5
        this[6] = 1
        this[8] = 17
        this[9] = 54
        this[10] = 22
        this[11] = 1
        this[16] = 1
        this[17] = 1
        this[29] = 1
        this[30] = frame.toLong()
        this[31] = if (home) 1 else 0
    }

    private fun attack(frame: Int, side: Int, direction: Int, x: Int): BotPlayState {
        val selected = side * 11 + 6
        val data = IntArray(56).apply {
            this[0] = frame
            this[1] = side
            this[2] = selected
            this[3] = selected
            this[4] = side * 11
            this[5] = (1 - side) * 11
            this[6] = x * direction
            this[7] = 2_000
            this[8] = 100
            for (id in 0..21) {
                val own = id / 11 == side
                this[12 + 2 * id] = direction * when {
                    id == selected -> x
                    id % 11 == 0 -> if (own) -51_000 else 51_000
                    own -> -25_000
                    else -> 26_000
                }
                this[13 + 2 * id] = when {
                    id == selected -> 2_000
                    id % 11 == 0 -> 0
                    own -> 12_000 + (id % 11) * 1_000
                    else -> -12_000 - (id % 11) * 1_000
                }
            }
        }
        return checkNotNull(BotPlayState.decode(data))
    }

    @Test fun hostAndGuestChangeEndsAndStopAtTheFinalResult() {
        for (side in 0..1) {
            val home = side == 0
            val opening = OpeningKickoff()
            val brain = BotBrain()
            val tracker = BotControlTracker()
            val celebration = GoalCelebration()
            val halftime = HalftimeControls()
            val start = EngineSnapshot(match(12, home))
            assertTrue(start.canEnterGameplay)
            assertEquals(home, opening.shouldPress(start.canTestPass, start.hostsRoom,
                start.commandFrame, start.ballStationaryAtCentre))
            if (home) opening.pressed(start.commandFrame)
            assertFalse(opening.shouldPress(true, home, 19, stationaryAtCentre = false))

            val firstDirection = if (home) 1 else -1
            val first = tracker.resolve(attack(350, side, firstDirection, 39_000))
            assertFalse(celebration.observingGoal(first))
            val shot = brain.decide(first)
            assertEquals(BotAction.SHOOT, shot.action)
            assertTrue(shot.stick.x * firstDirection > 0)
            assertTrue(celebration.observingGoal(attack(364, side, firstDirection, 53_000)))

            val pause = EngineSnapshot(match(400, home).apply { this[8] = 21; this[32] = 3 })
            assertFalse(pause.canControlMatch)
            var taps = 0
            halftime.step(pause, 10_000, true) { taps++; true }
            halftime.step(pause, 10_001, true) { taps++; true }
            assertEquals(1, taps)
            tracker.reset()
            brain.resetDirection()
            val restart = EngineSnapshot(match(2, home))
            assertFalse(opening.shouldPress(restart.canTestPass, restart.hostsRoom,
                restart.commandFrame, restart.ballStationaryAtCentre))
            val second = tracker.resolve(attack(120, side, -firstDirection, 39_000))
            assertFalse(celebration.observingGoal(second))
            val reply = brain.decide(second)
            assertEquals(BotAction.SHOOT, reply.action)
            assertTrue(reply.stick.x * firstDirection < 0)

            val end = EngineSnapshot(match(900, home).apply { this[34] = 1 })
            assertFalse(end.canEnterGameplay)
            assertFalse(end.canControlMatch)
            assertEquals(RoomRoundEnd.RESULT, end.roundEnd)
            assertEquals("Match finished", end.status(afterKickoff = true))
        }
    }
}
