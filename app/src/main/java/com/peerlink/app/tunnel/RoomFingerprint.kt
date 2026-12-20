package com.peerlink.app.tunnel

/**
 * Experimental 1 vs 1 room classifier. An observation is the number of NEW
 * outgoing bytes through a TCP push boundary. It cannot identify a server
 * command. Only check the ordered sequence while preparing a match.
 *
 * The forwarding path writes three numbers into a fixed ring. A flow ID
 * belongs only to this window. Never retain an address, payload or TCB.
 */
internal class RoomFingerprint {
    enum class Action { CREATE, JOIN }
    data class Observation(
        val action: Action,
        val roomAt: Long,
        val followUpAt: Long? = null,
        val setupAt: Long? = null,
    ) {
        fun usable(now: Long) = followUpAt != null && setupAt != null &&
            roomAt < followUpAt && followUpAt < setupAt &&
            now - roomAt in 0L..MAX_ROOM_AGE && now - setupAt in 0L..MAX_SETUP_AGE
    }

    private class Sample(val time: Long, val flow: Int, val size: Int)
    private val times = LongArray(CAPACITY)
    private val flows = IntArray(CAPACITY)
    private val sizes = IntArray(CAPACITY)
    private var next = 0
    private var used = 0
    private var streams = 0

    @Synchronized fun newFlow(): Int = ++streams

    @Synchronized fun record(flow: Int, bytes: Int, now: Long) {
        if (bytes !in 597..1213) return
        times[next] = now
        flows[next] = flow
        sizes[next] = bytes
        next = (next + 1) % CAPACITY
        if (used < CAPACITY) used++
    }

    // Take a bounded copy. Pattern matching never runs under a proxy lock.
    private fun snapshot(now: Long): List<Sample> {
        val copy = synchronized(this) {
            List(used) { i ->
                val slot = (next + CAPACITY - used + i) % CAPACITY
                Sample(times[slot], flows[slot], sizes[slot])
            }
        }
        return copy.filter { now - it.time in 0L..MAX_ROOM_AGE }.sortedBy { it.time }
    }

    fun inspect(now: Long): Observation? {
        val trace = snapshot(now)
        // Anchor both ends on the same connection. The larger request may
        // use a parallel connection. Never stitch together partial writes.
        for (end in trace.indices.reversed()) {
            val last = trace[end]
            if (last.size !in 640..795) continue
            var candidate: Action? = null
            var changedAt = -1L
            var hasBaseline = false
            for (i in end - 1 downTo 0) {
                val previous = trace[i]
                val age = last.time - previous.time
                if (age > 36_000L) break
                if (previous.size == last.size && previous.flow == last.flow) {
                    hasBaseline = changedAt - previous.time in 200L..30_000L
                    break
                }
                if (age !in 200L..6_000L) continue
                val action = when (previous.size - last.size) {
                    418 -> Action.CREATE
                    172, 188 -> Action.JOIN
                    else -> continue
                }
                if (candidate != null && action != candidate) return null
                if (candidate == null) changedAt = previous.time
                candidate = action
            }
            if (!hasBaseline || candidate == null) continue
            // A more recent incomplete attempt invalidates an old complete one.
            return confirm(trace, end, candidate)
        }
        return null
    }

    private fun confirm(trace: List<Sample>, end: Int, action: Action): Observation {
        val base = trace[end].size
        val room = Observation(action, trace[end].time)
        // Look for two later groups, in order. Either may contain unrelated
        // traffic. No single length, timing gap or first sender decides a role.
        var first = -1L
        var second = -1L
        var followUp = -1L
        var setupStart = -1L
        var stage = 0
        var variant = 0
        var lastStep = -1L
        for (i in end + 1 until trace.size) {
            val sample = trace[i]
            val at = sample.time
            val delta = sample.size - base
            if (followUp < 0L) {
                when {
                    delta == -43 -> {
                        first = at
                        second = -1L
                    }
                    first >= 0L && at - first in 1L..6_000L && (delta == 119 || delta == 135) -> second = at
                    second >= 0L && at - second in 1L..6_000L && delta == 0 -> followUp = at
                }
                continue
            }
            if (delta == -15) {
                setupStart = at
                lastStep = at
                stage = 1
                continue
            }
            if (at <= lastStep || at - setupStart !in 1L..12_000L) continue
            when (stage) {
                1 -> if (delta == -13 || delta == 3) {
                    variant = delta + 13
                    lastStep = at
                    stage = 2
                }
                2 -> if (delta == -9 || delta == -25) {
                    lastStep = at
                    stage = 3
                }
                3 -> if (delta == 13 + variant) return room.copy(followUpAt = followUp, setupAt = at)
            }
        }
        return room.copy(followUpAt = followUp.takeIf { it >= 0L })
    }

    companion object {
        private const val CAPACITY = 256
        const val MAX_ROOM_AGE = 180_000L
        const val MAX_SETUP_AGE = 30_000L
    }
}
