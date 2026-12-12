package com.peerlink.app.bot

import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import java.io.File

/** A single sampler owns this scratch buffer. Discard oversized and incomplete
 * kernel readings instead of accepting a truncated counter. */
internal class TaskCounterReader {
    private val scratch = ByteArray(2048)

    fun read(file: File): String? = file.inputStream().use { input ->
        var used = 0
        while (used < scratch.size) {
            val n = input.read(scratch, used, scratch.size - used)
            if (n <= 0) break
            used += n
            if (scratch[used-1] == 10.toByte()) return@use String(scratch, 0, used-1, Charsets.UTF_8)
        }
        null
    }
}

/** One early-match CPU breakdown from counters owned by the bot process. */
internal class BotThreadCpu {
    private val reader = TaskCounterReader()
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
            val counter = runCatching { reader.read(File(task, "stat"))?.let { parse(it) } }
                .getOrNull() ?: return@mapNotNull null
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
            var pos = nameEnd + 2
            var user = 0L
            var system = 0L
            var start = 0L
            for (field in 3..22) {
                val end = stat.indexOf(' ', pos).let { if (it < 0) stat.length else it }
                if (end <= pos) return null
                when (field) {
                    14 -> user = stat.substring(pos, end).toLongOrNull() ?: return null
                    15 -> system = stat.substring(pos, end).toLongOrNull() ?: return null
                    22 -> start = stat.substring(pos, end).toLongOrNull() ?: return null
                }
                pos = end + 1
            }
            if (user < 0 || system < 0 || start < 0 || user > Long.MAX_VALUE - system) return null
            val name = buildString {
                for (i in nameStart + 1 until nameEnd) {
                    val ch = stat[i]
                    append(if (ch.isLetterOrDigit() || ch == '-' || ch == '_') ch else '_')
                }
            }.ifEmpty { "unnamed" }
            return ThreadCounter(name, start, user + system)
        }
    }
}
