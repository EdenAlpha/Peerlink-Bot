package com.peerlink.app.bot

/** One sample from the existing off-thread reader, or a sum of adjacent samples. */
internal data class MatchCpuWindow(
    val ms: Long, val frames: Long, val waitMs: Long,
    val processMs: Long, val ticks: Int, val late: Int,
    val paired: Int = if (waitMs * 100 >= ms * 8 && late * 100 >= ticks * 3) 1 else 0,
) {
    val rate get() = frames * 1000.0 / ms
    val stepRate get() = ticks * 1000.0 / ms
    val miss get() = late.toDouble() / ticks
    val queued get() = waitMs.toDouble() / ms
    val cpuPerFrame get() = processMs.toDouble() / frames
    operator fun plus(b: MatchCpuWindow) = MatchCpuWindow(
        ms + b.ms, frames + b.frames, waitMs + b.waitMs, processMs + b.processMs,
        ticks + b.ticks, late + b.late, paired + b.paired,
    )
    fun info() = "ms=$ms frames=$frames waitMs=$waitMs processMs=$processMs ticks=$ticks late=$late"
}

/**
 * Compare the last three intervals with the three immediately preceding them.
 * Slide one interval at a time so kickoff or sample alignment can't hide a
 * burst. The two halves of any decision are disjoint. Each must show both
 * symptoms together in multiple readings, not just one expensive frame.
 */
internal class RecurringDelay {
    data class Block(val timing: MatchCpuWindow, val counters: LongArray)
    data class Evidence(val earlier: Block, val recent: Block)

    private var older: MatchCpuWindow? = null
    private var last: MatchCpuWindow? = null
    // The slot reused now ended exactly three readings ago. Its counters
    // measure worker cost across the recent half, never across both halves.
    private val ends = arrayOfNulls<Block>(3)
    private var cursor = 0

    fun reset() {
        older = null
        last = null
        ends.fill(null)
        cursor = 0
    }

    fun add(w: MatchCpuWindow, read: () -> LongArray?): Evidence? {
        if (w.ticks < 15 || w.rate < 20.0) {
            reset()
            return null
        }
        val a = older
        val b = last
        older = b
        last = w
        if (a == null || b == null) return null

        val slot = cursor
        cursor = (cursor + 1) % ends.size
        val earlier = ends[slot]
        ends[slot] = null
        val span = a + b + w
        if (span.ms !in 2_500L..4_500L || span.paired < 2 ||
            span.queued < .10 || span.miss < .05) return null
        val recent = Block(span, read() ?: return null)
        ends[slot] = recent
        return if (earlier == null) null else Evidence(earlier, recent)
    }
}
