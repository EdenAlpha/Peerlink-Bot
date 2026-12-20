package com.peerlink.app.tunnel

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Scheduling cues for the optional Wi-Fi lobby reader. No packet contents,
 * addresses or wall clock, and no callbacks into the reader on the proxy thread.
 * A new Window invalidates even a still-connected TCP flow's previous history.
 */
internal class RoomTraffic(val window: Window) {
    class Window(networkOnly: Boolean = false) {
        val fingerprint = if (networkOnly) RoomFingerprint() else null
        private val latest = AtomicLong(-1L)
        private val counts = Array(Cue.entries.size) { AtomicInteger() }
        val lastCueMs get() = latest.get()

        fun signal(cue: Cue, now: Long) {
            counts[cue.ordinal].incrementAndGet()
            do {
                val old = latest.get()
                if (old >= now) return
            } while (!latest.compareAndSet(old, now))
        }

        fun summary() = Cue.entries.joinToString(" ") { "${it.name}=${counts[it.ordinal].get()}" }
    }

    enum class Cue { CONNECTIVITY, MENU, REPEAT, EXPANSION_418, EXPANSION_172_188 }

    companion object {
        @Volatile var active: Window? = null
    }

    // Per TCP connection, serialized by its existing TCB lock. A PSH boundary
    // is only a hint about write sizes, never proof of a particular game action.
    private val flow = window.fingerprint?.newFlow() ?: 0
    private var pending = 0
    private var lastSegment = -1L
    private var before = 0
    private var beforeAt = -1L
    private var prior = 0
    private var priorAt = -1L

    fun accept(accepted: Int, push: Boolean, now: Long) {
        if (accepted <= 0) return // duplicate, gap or full upload buffer
        if (pending != 0 && now - lastSegment !in 0L..1500L) pending = 65536
        lastSegment = now
        pending = (pending + accepted.coerceAtMost(65536)).coerceAtMost(65536)
        if (!push) return
        val size = pending
        pending = 0

        if (size in 597..1213) window.fingerprint?.record(flow, size, now)
        if (size in 640..795) {
            val dt = now - priorAt
            val cue = when {
                before == size && dt in 0L..6000L && priorAt - beforeAt in 0L..30000L ->
                    when (prior - size) {
                        418 -> Cue.EXPANSION_418
                        172, 188 -> Cue.EXPANSION_172_188
                        else -> null
                    }
                prior == size - 13 && before == size - 28 && now - beforeAt in 0L..20000L -> Cue.MENU
                else -> null
            }
            if (cue != null) window.signal(cue, now)
            else if (prior == size && dt in 500L..10000L) window.signal(Cue.REPEAT, now)
        }
        before = prior
        beforeAt = priorAt
        prior = size
        priorAt = now
    }
}
