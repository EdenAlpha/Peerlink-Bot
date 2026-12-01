package com.peerlink.app.bot

import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import java.io.File

/** One early-match CPU breakdown from counters owned by the bot process. */
internal class BotThreadCpu {
    internal data class ThreadCounter(val name: String, val startTicks: Long, val cpuTicks: Long)

    private data class Sample(
        val uptimeMs: Long,
        val frame: Long,
        val processCpuMs: Long,
        val threads: Map<Int, ThreadCounter>,
        val readDurationMs: Long,
    )

    private var baseline: Sample? = null
    private var finished = false

    fun sample(frame: Long, gameTid: Int): String? {
        if (finished || frame <= 0) return null
        val previous = baseline
        val now = SystemClock.uptimeMillis()
        if (previous != null && now - previous.uptimeMs < 5_000) return null

        val current = read(now, frame)
        if (current == null) {
            finished = true
            return "BOT_THREAD_CPU status=counters_unavailable"
        }
        if (previous == null) {
            baseline = current
            return null
        }

        finished = true
        baseline = null
        val ticksPerSecond = runCatching { Os.sysconf(OsConstants._SC_CLK_TCK) }.getOrDefault(-1L)
        if (ticksPerSecond <= 0) return "BOT_THREAD_CPU status=clock_unavailable"

        val deltas = current.threads.mapNotNull { (tid, counter) ->
            val before = previous.threads[tid] ?: return@mapNotNull null
            if (before.startTicks != counter.startTicks || before.cpuTicks > counter.cpuTicks) return@mapNotNull null
            val cpuMs = (counter.cpuTicks - before.cpuTicks) * 1_000 / ticksPerSecond
            Triple(tid, counter.name, cpuMs)
        }.sortedByDescending { it.third }
        val top = deltas.asSequence().filter { it.third > 0 }.take(8).joinToString(",") { (tid, name, cpuMs) ->
            "$tid:$name:$cpuMs"
        }.ifEmpty { "none" }
        val gameCpuMs = deltas.firstOrNull { it.first == gameTid }?.third ?: -1
        return "BOT_THREAD_CPU status=measured firstFrame=${previous.frame} lastFrame=${current.frame} " +
            "intervalMs=${current.uptimeMs - previous.uptimeMs} processCpuMs=${current.processCpuMs - previous.processCpuMs} " +
            "gameTid=$gameTid gameCpuMs=$gameCpuMs matchedThreads=${deltas.size} " +
            "matchedCpuMs=${deltas.sumOf { it.third }} firstThreads=${previous.threads.size} " +
            "lastThreads=${current.threads.size} firstReadMs=${previous.readDurationMs} " +
            "lastReadMs=${current.readDurationMs} topTidNameCpuMs=$top"
    }

    private fun read(now: Long, frame: Long): Sample? {
        val processCpuMs = Process.getElapsedCpuTime()
        val tasks = runCatching { File("/proc/self/task").listFiles() }.getOrNull() ?: return null
        val threads = tasks.mapNotNull { task ->
            val tid = task.name.toIntOrNull() ?: return@mapNotNull null
            val counter = runCatching { parse(File(task, "stat").readText()) }.getOrNull() ?: return@mapNotNull null
            tid to counter
        }.toMap()
        return if (threads.isEmpty()) null else Sample(now, frame, processCpuMs, threads, SystemClock.uptimeMillis() - now)
    }

    companion object {
        internal fun parse(stat: String): ThreadCounter? {
            val nameStart = stat.indexOf('(')
            val nameEnd = stat.lastIndexOf(") ")
            if (nameStart < 0 || nameEnd <= nameStart) return null
            // The first field after comm is field 3. Fields 14, 15 and 22
            // are user CPU, system CPU and the thread's creation time.
            val fields = stat.substring(nameEnd + 2).split(' ', limit = 21)
            val user = fields.getOrNull(11)?.toLongOrNull() ?: return null
            val system = fields.getOrNull(12)?.toLongOrNull() ?: return null
            val start = fields.getOrNull(19)?.toLongOrNull() ?: return null
            val name = stat.substring(nameStart + 1, nameEnd).map {
                if (it.isLetterOrDigit() || it == '-' || it == '_') it else '_'
            }.joinToString("").ifEmpty { "unnamed" }
            return ThreadCounter(name, start, user + system)
        }
    }
}
