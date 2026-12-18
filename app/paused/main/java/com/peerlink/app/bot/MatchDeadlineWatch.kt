package com.peerlink.app.bot

/** Uses the existing timing samples to request one capture during an actual slowdown. */
internal class MatchDeadlineWatch {
    data class Pressure(val lateSteps: Int, val totalSteps: Int)

    private var lastTid = 0L
    private var lastAt = 0L
    private var lastFrame = 0L
    private var consecutive = 0
    private var lateSteps = 0
    private var totalSteps = 0
    private var reported = false

    fun sample(tid: Long, now: Long, frame: Long, inPlay: Boolean, timing: String?): Pressure? {
        if (reported) return null
        val continuous = inPlay && tid > 0 && lastTid == tid && frame > lastFrame && now - lastAt in 500L..2_000L
        lastTid = if (inPlay) tid else 0
        lastAt = now
        lastFrame = frame
        // The first window after a restart may include a menu, stoppage or halftime.
        val count = timing?.substringBefore(' ')?.removePrefix("ticks=")?.toIntOrNull()
        val late = timing?.substringAfter(" overBudget=", "")?.substringBefore(' ')?.toIntOrNull()
        if (!continuous || count == null || count < 15 || late == null || late !in 0..count || late * 4L < count) {
            consecutive = 0
            lateSteps = 0
            totalSteps = 0
            return null
        }
        lateSteps += late
        totalSteps += count
        if (++consecutive < 3) return null

        reported = true
        return Pressure(lateSteps, totalSteps)
    }
}
