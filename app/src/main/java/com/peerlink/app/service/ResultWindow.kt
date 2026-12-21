package com.peerlink.app.service

import com.peerlink.app.tunnel.NativeBackendStats

/**
 * Triggers only a foreground screen check. No authority to infer the score,
 * player side, forfeit or finality. Called on the native stats poll under the
 * match lock. Packet clocks use CLOCK_MONOTONIC, deadlines use elapsedRealtime.
 */
internal class ResultWindow {
    enum class Cue { SCREEN, RUNNING_MENU, CLOSING, BOTH_QUIET, LOW_RATE }
    var cue: Cue? = null
        private set
    private var opened = 0L
    private var deadline = 0L
    private var lastMenu = 0L
    private var quietSince = -1L
    private var lowSince = -1L
    private var consumed = false
    private var menuLatched = false
    private var closeLatched = false

    private fun pair(now: Long, a: Long, b: Long): Boolean =
        a > 0 && b > 0 && now - minOf(a, b) in 0..2_200L &&
            maxOf(a, b) <= now && kotlin.math.abs(a - b) <= 1_100L

    fun update(now: Long, stats: NativeBackendStats, outRate: Int, inRate: Int): Cue? {
        val menu = pair(stats.sampleMonoMs, stats.phaseOutMs, stats.phaseInMs)
        val close = pair(stats.sampleMonoMs, stats.closingOutMs, stats.closingInMs)
        val quiet = maxOf(outRate, inRate) <= 1
        val low = maxOf(outRate, inRate) < 9
        if (!quiet) quietSince = -1L else if (quietSince < 0) quietSince = now
        if (!low) {
            lowSince = -1L
            consumed = false
        } else if (lowSince < 0) lowSince = now
        if (menu) lastMenu = now
        val next = when {
            close && !closeLatched -> Cue.CLOSING
            menu && !menuLatched && !close -> Cue.RUNNING_MENU
            !consumed && quiet && now - quietSince >= 3_000L -> Cue.BOTH_QUIET
            !consumed && !quiet && low && now - lowSince >= 1_000L -> Cue.LOW_RATE
            else -> null
        }
        menuLatched = menu
        closeLatched = close
        if (next != null && (cue == null || (next == Cue.CLOSING && cue != Cue.CLOSING) ||
                (cue == Cue.LOW_RATE && next == Cue.RUNNING_MENU))) {
            if (cue == null) opened = now
            cue = next
            deadline = minOf(opened + 85_000L, now + when (next) {
                Cue.RUNNING_MENU -> 70_000L
                Cue.LOW_RATE -> 10_000L
                Cue.CLOSING -> 40_000L
                else -> 20_000L
            })
        }
        if (low && cue != null) consumed = true
        // Result screens can sustain the entire 27 Hz feed for tens of seconds.
        // Only use rate recovery to cancel when the phase rhythm has gone.
        if (cue != null && (now >= deadline ||
            (minOf(outRate, inRate) >= 17 && !menu && !close && now - lastMenu >= 4_000L))) {
            cue = null
        }
        return cue
    }
}
