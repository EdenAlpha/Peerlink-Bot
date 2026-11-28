package com.peerlink.app.bot

/** Measures runnable delay from two reads of the same Linux thread's schedstat. */
internal class GameThreadWait {
    data class Stall(val intervalMs: Long, val waitingMs: Long, val requestSystemTrace: Boolean)

    private var lastTid = 0L
    private var lastMs = 0L
    private var lastWaitNs = 0L
    private var lastReportMs: Long? = null
    private var previousSpike: Long? = null
    private var secondPreviousSpike: Long? = null
    private var requestedTrace = false

    fun sample(tid: Long, nowMs: Long, waitNs: Long?, frame: Long): Stall? {
        val elapsed = nowMs - lastMs
        val deltaNs = (waitNs ?: 0L) - lastWaitNs
        val comparable = tid > 0 && tid == lastTid && frame > 0 && elapsed in 500..3_000 &&
            waitNs != null && deltaNs >= 0
        lastTid = if (waitNs != null && frame > 0) tid else 0
        lastMs = nowMs
        lastWaitNs = waitNs ?: 0L
        val waitMs = deltaNs / 1_000_000L
        if (!comparable) {
            previousSpike = null
            secondPreviousSpike = null
            return null
        }
        if (waitMs < 250 || waitMs * 3 < elapsed) return null
        // One healthy opening contained two brief spikes. Save the system-wide
        // recording for three delayed samples within five seconds.
        val request = !requestedTrace && secondPreviousSpike?.let { nowMs - it <= 5_000 } == true
        secondPreviousSpike = previousSpike
        previousSpike = nowMs
        val previous = lastReportMs
        if (!request && previous != null && nowMs - previous < 15_000) return null
        lastReportMs = nowMs
        if (request) requestedTrace = true
        return Stall(elapsed, waitMs, request)
    }
}
