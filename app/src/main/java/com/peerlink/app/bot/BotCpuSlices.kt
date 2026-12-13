package com.peerlink.app.bot

/** Short comparisons separated in time. The existing diagnostic worker owns
 * this object. No thread enumeration in Kotlin, no package scans or shell. */
internal class BotCpuSlices(private val capture: (Int) -> LongArray?) {
    private data class Point(val at: Long, val frame: Long, val cpu: Long, val rows: LongArray)
    private var origin = -1L
    private var lastAt = -1L
    private var lastGame = 0
    private var previous: Point? = null
    // Keep two comparisons for each half. Let kickoff settle before
    // starting the first pair. Wall time is measured from playable frames.
    private var due = longArrayOf(10_000L, 60_000L)
    private var half = 1
    private var window = 0
    private var reads = 0

    fun sample(now: Long, frame: Long, cpu: Long, game: Int, playing: Boolean,
               secondHalf: Boolean = false): String? {
        if (secondHalf && half == 1) {
            half = 2
            origin = -1L
            previous = null
            reads = 0
            window = 0
            due = longArrayOf(60_000L, 180_000L)
        }
        if (window >= due.size || reads >= 4) return null
        if (game != lastGame || now - lastAt !in 1..2_000 || !playing) previous = null
        lastAt = now
        lastGame = game
        if (!playing || game <= 1 || frame <= 0) return null
        if (origin < 0) origin = now
        if (now - origin < due[window]) return null
        val before = previous
        if (before != null && now - before.at < 4_000L) return null
        // A stoppage may consume an unmatched read. Leave enough budget for
        // the other comparison. Never take a baseline with no read left.
        if (before == null && reads >= 2 && window == 0) {
            window++
            if (now - origin < due[window]) return null
        }
        if (before == null && reads >= 3) return null
        ++reads
        val rows = try { capture(game) } catch (_: LinkageError) { null }
        if (rows == null || rows.size !in 12..1540 || rows.size % 4 != 0 ||
            rows[0] !in 1..100_000L || rows[1] !in 0..3_999L ||
            rows[2] !in 0..2L || rows[3] < 0) {
            // Never chase a failed read during play. Keep the next planned
            // window instead of abandoning the entire match on one slow read.
            previous = null
            ++window
            return "BOT_CPU_GROUPS status=unavailable reason=budget_or_counters reads=$reads window=$window half=$half"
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
        val totals = LongArray(9)
        var matched = 0
        var gameMatched = false
        // The backend sorts by thread id. Merge in one pass and account
        // for missing coverage separately from observed idle threads.
        var j = 4
        for (i in 4 until rows.size step 4) {
            while (j < old.size && old[j] < rows[i]) j += 4
            if (j == old.size) break
            val group = rows[i+3]
            if (old[j] != rows[i] || rows[i+1] != old[j+1] ||
                group !in 0..8L || group != old[j+3]) continue
            val ticks = rows[i+2] - old[j+2]
            j += 4
            if (ticks < 0 || ticks > 7L * rows[0]) continue
            if (group == 0L && rows[i] == game.toLong()) gameMatched = true
            totals[group.toInt()] += ticks
            ++matched
        }
        if (!gameMatched) return "BOT_CPU_GROUPS status=skipped reason=thread_changed"
        for (i in totals.indices) totals[i] = totals[i] * 1000 / rows[0]
        val processMs = cpu-before.cpu
        val matchedMs = totals.sum()
        val complete = rows[2] == 0L && old[2] == 0L && rows[3] == 0L && old[3] == 0L &&
            matched * 4 + 4 == rows.size && old.size == rows.size
        // Independent process and scheduler counters have different rounding.
        // Keep the signed residual rather than assigning it to any worker.
        return "BOT_CPU_GROUPS status=measured firstFrame=${before.frame} lastFrame=$frame intervalMs=$elapsed " +
            "processMs=$processMs matchedMs=$matchedMs matchedThreads=$matched " +
            "gameMs=${totals[0]} numbered6to13Ms=${totals[1]} videoMs=${totals[2]} audioMs=${totals[3]} " +
            "renderMs=${totals[4]} taskGraphMs=${totals[5]} otherMs=${totals[6]} " +
            "diagnosticsMs=${totals[7]} controlMs=${totals[8]} nonMainMs=${processMs-totals[0]} " +
            "residualMs=${processMs-matchedMs} complete=$complete scanFlags=${old[2]},${rows[2]} " +
            "unread=${old[3]},${rows[3]} readUs=${old[1]},${rows[1]} half=$half"
    }
}
