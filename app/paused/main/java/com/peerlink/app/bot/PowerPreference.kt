package com.peerlink.app.bot

/** Reporter thread only. A hint never changes the simulation or its deadline. */
internal class PowerPreference {
    private var lastStart = 0L
    private var lastBudget = 0L
    private var steady = 0
    private var active = false
    private var retired = false

    // true requests efficiency, false restores normal scheduling, null leaves the hint unchanged.
    fun sample(start: Long, elapsed: Long, budget: Long): Boolean? {
        if (retired) return null
        val gap = start - lastStart
        val consistent = lastStart == 0L || (gap > 0 && gap <= lastBudget * 5 / 4 &&
            kotlin.math.abs(lastBudget - budget) <= lastBudget / 20)
        val valid = start > 0 && budget in 8_000_000L..42_000_000L && elapsed in 1..budget
        lastStart = start
        lastBudget = if (valid) budget else 0L
        if (!valid || !consistent || elapsed > budget * 3 / 4) {
            steady = 0
            if (!active) return null
            active = false
            retired = true // No repeated switching after a slow update.
            return false
        }
        if (active) return null
        if (elapsed > budget / 2) {
            steady = 0
            return null
        }
        if (++steady < 180) return null
        active = true
        return true
    }
}
