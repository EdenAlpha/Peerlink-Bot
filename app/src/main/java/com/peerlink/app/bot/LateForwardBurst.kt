package com.peerlink.app.bot

/** The wire writer uses socket completion times. A delayed writer must not request an old burst. */
internal class LateForwardBurst {
    data class Match(val pid: Int, val gameTid: Long)
    private var match: Match? = null
    private var previous: Long? = null
    private var requested = false
    private var attempts = 0
    private var retryAt = 0L

    @Synchronized fun arm(pid: Int, gameTid: Long, now: Long) {
        if (pid <= 0 || gameTid <= 0 || match?.let { it.pid == pid && it.gameTid == gameTid } == true) return
        match = Match(pid, gameTid)
        retryAt = now
        attempts = 0
        previous = null
        requested = false
    }

    @Synchronized fun clear() {
        match = null
        previous = null
    }

    @Synchronized fun late(received: Long, sent: Long, now: Long): Match? {
        val active = match ?: return null
        if (requested || received < retryAt || sent - received <= DirectSendWait.LATE_NS ||
            now - sent !in 0..WINDOW_NS) return null
        val first = previous
        previous = maxOf(first ?: sent, sent)
        // Workers in opposite directions can enqueue completions in either order.
        if (first == null || sent - first !in -WINDOW_NS..WINDOW_NS) return null
        attempts++
        requested = true
        return active
    }

    @Synchronized fun startFailed(attempt: Match, now: Long) {
        if (match !== attempt || attempts >= 2) return
        previous = null
        requested = false
        retryAt = now + 15_000_000_000L
    }

    private companion object { const val WINDOW_NS = 1_000_000_000L }
}
