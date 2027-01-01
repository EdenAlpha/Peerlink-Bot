package com.peerlink.app.bot

/**
 * A quick on-device test of the same Kotlin controls the match worker uses.
 * All positions and timings are local samples. There is no game instance,
 * network activity, device input, saved team or account in this check.
 */
internal object BotControlCheck {
    data class Result(val title: String, val passed: Boolean)

    fun run(): List<Result> = listOf(
        checkBothSides("Opening pass") { side ->
            val kickoff = OpeningKickoff()
            val host = side == 0
            val press = kickoff.shouldPress(true, host, 12, true)
            if (press) kickoff.pressed(12)
            press == host && !kickoff.shouldPress(true, host, 15, true) &&
                !kickoff.shouldPress(true, host, 70, false)
        },
        checkBothSides("Shooting after switching ends") { side ->
            val brain = BotBrain()
            val tracker = BotControlTracker()
            val direction = if (side == 0) 1 else -1
            val first = brain.decide(tracker.resolve(sample(side, direction, 350)))
            tracker.reset()
            brain.resetDirection()
            val second = brain.decide(tracker.resolve(sample(side, -direction, 120)))
            first.action == BotAction.SHOOT && second.action == BotAction.SHOOT &&
                first.stick.x * direction > 0 && second.stick.x * direction < 0
        },
        checkBothSides("Goal and restart") { side ->
            val monitor = GoalCelebration()
            val direction = if (side == 0) 1 else -1
            val first = sample(side, direction, 350)
            !monitor.observingGoal(first) &&
                monitor.observingGoal(first.copy(frame = 364, ball = PitchPoint(53f * direction, 2f))) &&
                !monitor.observingGoal(first.copy(frame = 410, ball = PitchPoint(0f, 0f)))
        },
        checkBothSides("Stalled frames and free kicks") { side ->
            val input = BotInputTimeline()
            val first = sample(side, if (side == 0) 1 else -1, 101)
            input.observe(first, 50) == BotInputTimeline.Event.PLAY &&
                input.observe(first, 150) == BotInputTimeline.Event.WAIT &&
                input.observe(null, 300) == BotInputTimeline.Event.RELEASE &&
                input.observe(first.copy(defendingFreeKick = true), 310) == BotInputTimeline.Event.RESET &&
                input.observe(first.copy(frame = 102), 400) == BotInputTimeline.Event.PLAY
        }
    )

    private fun checkBothSides(title: String, test: (Int) -> Boolean): Result {
        val passed = try { test(0) && test(1) } catch (_: Exception) { false }
        return Result(title, passed)
    }

    private fun sample(side: Int, direction: Int, frame: Int): BotPlayState {
        val player = 11 * side + 6
        val ball = PitchPoint(39f * direction, 2f)
        val positions = List(22) { index ->
            val own = index / 11 == side
            when {
                index == player -> ball
                index % 11 == 0 -> PitchPoint((if (own) -51f else 51f) * direction, 0f)
                own -> PitchPoint(-25f * direction, 12f + index % 11)
                else -> PitchPoint(26f * direction, -12f - index % 11)
            }
        }
        return BotPlayState(frame, side, player, player, 11 * side, 11 * (1 - side),
            ball, 0.1f, PitchPoint(0f, 0f), positions)
    }
}
