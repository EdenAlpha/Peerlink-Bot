package com.peerlink.app.bot

/** Measures runnable delay from two reads of the same Linux thread's schedstat. */
internal class GameThreadWait {
    data class Stall(val intervalMs: Long, val waitingMs: Long)

    private var lastTid = 0L
    private var lastMs = 0L
    private var lastWaitNs = 0L
    private var triggered = false

    fun sample(tid: Long, nowMs: Long, waitNs: Long?, frame: Long): Stall? {
        if (triggered) return null
        val elapsed = nowMs - lastMs
        val deltaNs = (waitNs ?: 0L) - lastWaitNs
        val comparable = tid > 0 && tid == lastTid && frame > 0 && elapsed in 500..3_000 &&
            waitNs != null && deltaNs >= 0
        lastTid = if (waitNs != null && frame > 0) tid else 0
        lastMs = nowMs
        lastWaitNs = waitNs ?: 0L
        val waitMs = deltaNs / 1_000_000L
        if (!comparable || waitMs < 250 || waitMs * 3 < elapsed) return null
        triggered = true
        return Stall(elapsed, waitMs)
    }
}
