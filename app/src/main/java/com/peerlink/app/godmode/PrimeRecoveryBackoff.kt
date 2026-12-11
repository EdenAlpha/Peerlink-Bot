package com.peerlink.app.godmode

/** Limits automatic retries on the same endpoint. Android can change the port when Wi-Fi returns. */
internal class PrimeRecoveryBackoff(private val initialDelayMs: Long, private val maxDelayMs: Long) {
    private var endpoint = -1
    private var nextAttemptMs = 0L
    private var delayMs = initialDelayMs

    @Synchronized fun takeAttempt(port: Int, nowMs: Long): Boolean {
        if (port != endpoint) {
            reset()
            endpoint = port
        }
        if (nowMs < nextAttemptMs) return false
        nextAttemptMs = nowMs + delayMs
        delayMs = (delayMs * 2).coerceAtMost(maxDelayMs)
        return true
    }

    @Synchronized fun reset() {
        endpoint = -1
        nextAttemptMs = 0
        delayMs = initialDelayMs
    }
}
