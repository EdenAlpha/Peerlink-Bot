package com.peerlink.app.bot

/**
 * A loss of input during a restart need not start a fresh drawing pass.
 * This is a short lease to retain an existing skip, never permission to
 * suppress drawing on a new scene. Only the serial engine worker calls it.
 * Both ends of the lease use Android's elapsed realtime (CLOCK_BOOTTIME).
 */
internal class HiddenPitchWindow {
    private var previousMs = -1L
    private var lastFrame = 0L
    private var progressMs = 0L
    private var holdStart = -1L
    private var expires = 0L

    fun clear(): Long {
        previousMs = -1L
        lastFrame = 0L
        holdStart = -1L
        expires = 0L
        return 0L
    }

    fun retainUntil(state: EngineSnapshot, now: Long, eligible: Boolean): Long {
        if (!eligible || now < 0 || !state.connected || state.roundEnd != null ||
            !state.metadataReady || state.matchAtBreak || state.commandFrame <= 0 ||
            (!state.matchConstructed && !state.pitchRestart)) return clear()
        val frame = state.commandFrame
        if (state.canTestPass) {
            // Normal live drawing policy remains entirely independent of this lease.
            if (frame != lastFrame || previousMs < 0 || now < previousMs) progressMs = now
            lastFrame = frame
            previousMs = now
            holdStart = -1L
            expires = 0L
            return 0L
        }
        if (previousMs < 0 || now - previousMs !in 0L until POLL_LIMIT ||
            frame < lastFrame || (holdStart >= 0 && now >= expires)) return clear()
        if (holdStart < 0) holdStart = now
        if (frame > lastFrame) progressMs = now
        previousMs = now
        lastFrame = frame
        expires = minOf(now + POLL_LIMIT, holdStart + MAX_HOLD, progressMs + STALLED)
        return if (expires > now) expires else clear()
    }

    private companion object {
        const val POLL_LIMIT = 1_500L
        const val MAX_HOLD = 10_000L
        const val STALLED = 3_500L
    }
}
