package com.peerlink.app.bot

/** Short comparisons separated in time. The existing diagnostic worker owns
 * this object. No thread enumeration in Kotlin, no package scans or shell. */
internal class BotCpuSlices(private val capture: (Int) -> LongArray?) {
    private data class Point(val at: Long, val frame: Long, val cpu: Long, val rows: LongArray)
    private var origin = -1L
    private var lastAt = -1L
    private var lastGame = 0
    private var previous: Point? = null
    private val due = longArrayOf(0L, 60_000L, 120_000L)
    private var window = 0
    private var reads = 0

    fun sample(now: Long, frame: Long, cpu: Long, game: Int, playing: Boolean): String? {
        if (window == due.size || reads >= 8) return null
        if (game != lastGame || now - lastAt !in 1..2_000 || !playing) previous = null
        lastAt = now
        lastGame = game
        if (!playing || game <= 1 || frame <= 0) return null
        if (origin < 0) origin = now
        if (now - origin < due[window]) return null
        val before = previous
        if (before != null && now - before.at < 4_000L) return null
        ++reads
        val rows = try { capture(game) } catch (_: LinkageError) { null }
        if (rows == null || rows.size !in 6..1538 || rows.size % 4 != 2 ||
            rows[0] !in 1..100_000L || rows[1] !in 0..3_999L) {
            window = due.size
            previous = null
            return "BOT_CPU_GROUPS status=unavailable reason=budget_or_counters reads=$reads"
        }
        if (before == null) {
            previous = Point(now, frame, cpu, rows)
            return null
        }
        previous = null
        ++window
        val elapsed = now - before.at
        val commands = frame - before.frame
        val old = before.rows
        if (rows[0] != old[0] || elapsed !in 4_000..6_000L || commands * 50 < elapsed || cpu <= before.cpu)
            return "BOT_CPU_GROUPS status=skipped reason=discontinuity"
        // Match by thread id, birth time and name group. A thread that left
        // or appeared remains in the process total, outside the named buckets.
        val totals = LongArray(7)
        var matched = 0
        var gameMatched = false
        for (i in 2 until rows.size step 4) {
            val group = rows[i+3]
            if (group !in 0..6L) continue
            for (j in 2 until old.size step 4) {
                if (rows[i]!=old[j] || rows[i+1]!=old[j+1] || group!=old[j+3]) continue
                val ticks = rows[i+2] - old[j+2]
                if (ticks < 0 || ticks > 7L * rows[0]) break
                if (group == 0L && rows[i] == game.toLong()) gameMatched = true
                totals[group.toInt()] += ticks
                ++matched
                break
            }
        }
        if (!gameMatched) return "BOT_CPU_GROUPS status=skipped reason=thread_changed"
        for (i in totals.indices) totals[i] = totals[i] * 1000 / rows[0]
        return "BOT_CPU_GROUPS status=measured firstFrame=${before.frame} lastFrame=$frame intervalMs=$elapsed " +
            "processMs=${cpu-before.cpu} matchedMs=${totals.sum()} matchedThreads=$matched " +
            "gameMs=${totals[0]} numbered6to13Ms=${totals[1]} videoMs=${totals[2]} audioMs=${totals[3]} " +
            "renderMs=${totals[4]} taskGraphMs=${totals[5]} otherMs=${totals[6]} readUs=${old[1]},${rows[1]}"
    }
}
