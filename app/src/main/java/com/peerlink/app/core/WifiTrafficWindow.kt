package com.peerlink.app.core

/** Native counters are cumulative. Only count new peer packets, never discovery,
 * server traffic, link probes or the totals from a previous tunnel. */
internal class WifiTrafficWindow {
    data class Reading(val outgoing: Int, val incoming: Int, val strong: Boolean)
    private data class Counter(val ms: Long, val out: Long, val input: Long)
    private var previous: Counter? = null
    private var earlier: Counter? = null

    fun read(ms: Long, out: Long, input: Long): Reading {
        val now = Counter(ms, out, input)
        val last = previous
        previous = now.takeIf { out >= 0 && input >= 0 }
        if (last == null || ms <= last.ms || ms - last.ms > 3_000 ||
            out < last.out || input < last.input || out < 0 || input < 0) {
            earlier = null
            return Reading(0, 0, false)
        }
        // Two adjacent one-second samples approximate the existing two-second
        // detector. Use elapsed time, since polling can slip under load.
        val base = earlier ?: last
        earlier = last
        val elapsed = ms - base.ms
        fun rate(packets: Long) = (packets * 1000.0 / elapsed).toInt()
        val tx = rate(out - base.out)
        val rx = rate(input - base.input)
        return Reading(tx, rx, base !== last && elapsed >= 1500 && tx >= 8 && rx >= 8 &&
            last.out > base.out && last.input > base.input &&
            out > last.out && input > last.input)
    }
}
