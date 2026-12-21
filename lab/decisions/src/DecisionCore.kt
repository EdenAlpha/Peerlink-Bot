package com.peerlink.app.bot

/**
 * One instance per side and match, called serially. The host supplies a new
 * snapshot when a tactical decision is due. No polling or background jobs.
 * Output is a recommendation. The host owns button timing and confirmation.
 */
class DecisionCore {
    data class Recommendation(
        val x: Float, val y: Float, val sprint: Boolean,
        val action: String?, val receiver: Int
    )

    private val brain = BotBrain()
    private val control = BotControlTracker()
    private val goals = GoalCelebration()
    private var lastFrame = 0
    private var side = -1

    /** Start a new timeline after reconnecting, restarting or changing ends. */
    fun reset() {
        lastFrame = 0
        side = -1
        brain.resetDirection()
        control.reset()
        goals.reset()
    }

    /**
     * Input is the 56-integer field snapshot described in README.md.
     * Malformed or out-of-order observations cannot produce a new action.
     * Null means no fresh advice. Never replay a previous button press.
     */
    fun decide(snapshot: IntArray?): Recommendation? {
        if (snapshot == null || snapshot.size != 56 || snapshot[0] <= lastFrame ||
            (side != -1 && side != snapshot[1]) || snapshot[11] !in 0..1) return null
        val state = BotPlayState.decode(snapshot) ?: return null
        side = state.side
        lastFrame = state.frame
        if (state.defendingFreeKick) {
            control.reset()
            return NEUTRAL
        }
        if (goals.observingGoal(state)) return NEUTRAL
        val decision = brain.decide(control.resolve(state))
        return Recommendation(decision.stick.x, decision.stick.y, decision.stick.sprint,
            decision.action?.name, decision.receiver)
    }

    private companion object {
        val NEUTRAL = Recommendation(0f, 0f, false, null, -1)
    }
}
