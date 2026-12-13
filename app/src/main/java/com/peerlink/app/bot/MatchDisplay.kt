package com.peerlink.app.bot

/** A missing input sample can last a few engine ticks. Menu transitions,
 * goals, disconnects and a backwards clock always release immediately. */
internal class MatchDisplay {
    private var lastReady = -1L
    private var frame = 0L

    fun update(inMatch: Boolean, ready: Boolean, command: Long, nowMs: Long): Long {
        if (!inMatch || nowMs < 0 || command < 0 || nowMs < lastReady ||
            (command > 0 && command < frame)) {
            reset()
            return 0L
        }
        if (ready && command > 0) {
            lastReady = nowMs
            frame = command
        } else if (lastReady < 0 || nowMs - lastReady >= 160L) {
            reset()
        }
        return frame
    }

    fun reset() {
        lastReady = -1L
        frame = 0L
    }
}
