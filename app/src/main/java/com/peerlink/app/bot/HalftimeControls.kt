package com.peerlink.app.bot

/**
 * Buttons for the bot's own controller only. A normal menu confirm and a
 * presentation skip have separate budgets. No timer or match state writes.
 */
internal class HalftimeControls {
    private var presentationFrame = -1L
    private var presentationSince = 0L
    private var skips = 0
    private var confirmations = 0
    private var nextSkip = 0L
    private var nextConfirm = 0L
    private var finishing = false

    fun reset() {
        presentationFrame = -1L
        skips = 0
        confirmations = 0
        nextSkip = 0L
        nextConfirm = 0L
        finishing = false
    }

    /** Return the attempted action only when the native input was accepted. */
    fun step(state: EngineSnapshot, now: Long, available: Boolean, press: (Boolean) -> Boolean): String? {
        if (!state.matchAtBreak || state.roundEnd != null) {
            reset()
            return null
        }
        if (state.halftimeMenu == 4) finishing = true
        val presentation = state.halftimeMenu == 6
        if (!presentation) presentationFrame = -1
        if (presentation && (state.commandFrame != presentationFrame || now < presentationSince)) {
            presentationFrame = state.commandFrame
            presentationSince = now
        }
        if (finishing || !available) return null
        if (presentation) {
            if (now < nextSkip || state.commandFrame <= 0 || skips >= 3 || now - presentationSince !in 1_500L..15_000L)
                return null
            ++skips
            nextSkip = now + if (skips == 1) 3_500 else 5_000
            return if (press(true)) "PRESENTATION attempt=$skips" else null
        }
        if (!state.halftimeCanConfirm || now < nextConfirm || confirmations >= 2) return null
        ++confirmations
        nextConfirm = now + 2_500
        return if (press(false)) "CONFIRM attempt=$confirmations" else null
    }
}
