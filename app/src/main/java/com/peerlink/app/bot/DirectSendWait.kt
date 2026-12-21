package com.peerlink.app.bot

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** The capture writer samples one forwarding thread after completed sends. */
internal class DirectSendWait(
    private val schedstat: File,
    private val nanoTime: () -> Long = System::nanoTime,
) : Closeable {
    data class Sample(
        val status: String, val runQueueNs: Long = -1, val bracketNs: Long = -1,
        val readyAtLeastNs: Long = -1, val otherOffCpuAtLeastNs: Long = -1,
    )
    private val bytes = ByteArray(96)
    private var counters: RandomAccessFile? = null
    private class Reading(var lastSent: Long = 0, var end: Long = 0, var wait: Long = 0)
    private val history = Array(4) { Reading() }
    private var next = 0
    private var size = 0
    private var lastLateNs: Long? = null
    private var retryAfterNs = Long.MIN_VALUE
    private var retryReason = BACKING_OFF

    fun observe(receivedNs: Long, sendStartNs: Long, sentNs: Long, ferryCpuNs: Long): Sample? {
        val late = sentNs - receivedNs > LATE_NS
        val inWindow = lastLateNs?.let { sentNs - it in 0..WINDOW_NS } == true
        if (!late && !inWindow) return null
        if (!inWindow) size = 0
        if (late) lastLateNs = sentNs

        val readStart = nanoTime()
        if (readStart - sentNs !in 0..MAX_WRITER_LAG_NS) return if (late) WRITER_BEHIND else null
        if (readStart < retryAfterNs) return if (late) retryReason else null
        if (!late && size > 0 && readStart - newest(0).end < SAMPLE_SPACING_NS) return null

        val wait = readWaitNs()
        val readEnd = nanoTime()
        if (wait < 0) {
            size = 0
            retryReason = UNAVAILABLE
            retryAfterNs = readEnd + RETRY_NS
            return if (late) UNAVAILABLE else null
        }
        if (readEnd - readStart >= READ_BUDGET_NS) {
            retryReason = BACKING_OFF
            retryAfterNs = readEnd + BACKOFF_NS
        }
        val sample = if (late) estimate(sendStartNs, sentNs, ferryCpuNs, wait, readEnd) else null
        if (size > 0 && wait < newest(0).wait) size = 0
        history[next].apply {
            lastSent = sentNs
            end = readEnd
            this.wait = wait
        }
        next = (next + 1) % history.size
        if (size < history.size) size++
        return sample
    }

    private fun newest(offset: Int): Reading = history[(next + history.size - 1 - offset) % history.size]

    private fun estimate(sendStart: Long, sent: Long, cpu: Long, after: Long, readEnd: Long): Sample {
        if (size == 0) return ARMED
        // Rows can queue while the writer is busy. Only a reading completed before
        // the send started can establish how long the sender waited inside it.
        for (i in 0 until size) {
            val before = newest(i)
            if (before.end > sendStart) continue
            val wall = sent - sendStart
            // Linux can post a runnable wait when the sender next runs. The previous
            // completed send is the last point at which we know it was on CPU.
            val bracket = (sendStart - before.lastSent) + (readEnd - sent)
            val delta = after - before.wait
            if (wall < 0 || bracket < 0 || delta < 0 || delta > wall + bracket + 1_000_000L)
                return Sample("counter_range", delta, bracket)
            if (after == 0L) return Sample("wait_counter_unverified", delta, bracket)
            // Charge all time outside the send against runnable wait. The existing
            // CPU measurement covers receive through send and conservatively bounds its CPU cost.
            val readyMin = (delta - bracket).coerceIn(0, wall)
            val otherMin = if (cpu < 0) -1 else (wall - delta - cpu).coerceAtLeast(0)
            return Sample("measured", delta, bracket, readyMin, otherMin)
        }
        return NO_BASELINE
    }

    private fun readWaitNs(): Long {
        val count = try {
            val file = counters ?: RandomAccessFile(schedstat, "r").also { counters = it }
            file.seek(0)
            file.read(bytes)
        } catch (_: IOException) {
            close()
            return -1
        } catch (_: SecurityException) {
            close()
            return -1
        }
        // Linux schedstat contains CPU time, runnable wait and a timeslice count.
        // Parse the second decimal field in the same small buffer on every read.
        var i = 0
        while (i < count && bytes[i].toInt() in 48..57) i++
        if (i == 0 || i >= count || bytes[i].toInt() !in 9..32) return -1
        while (i < count && bytes[i].toInt() in 9..32) i++
        val start = i
        var value = 0L
        while (i < count && bytes[i].toInt() in 48..57) {
            val digit = bytes[i++].toInt() - 48
            if (value > (Long.MAX_VALUE - digit) / 10) return -1
            value = value * 10 + digit
        }
        return if (i > start && i < count && bytes[i].toInt() in 9..32) value else -1
    }

    override fun close() {
        try { counters?.close() } catch (_: IOException) {}
        counters = null
    }

    companion object {
        const val LATE_NS = 37_000_000L
        private const val READ_BUDGET_NS = 2_000_000L
        private const val BACKOFF_NS = 1_000_000_000L
        private const val WINDOW_NS = 5_000_000_000L
        private const val RETRY_NS = 60_000_000_000L
        private const val SAMPLE_SPACING_NS = 16_000_000L
        private const val MAX_WRITER_LAG_NS = 500_000_000L
        private val NO_BASELINE = Sample("no_sample_before_send")
        private val WRITER_BEHIND = Sample("writer_behind")
        private val ARMED = Sample("window_started")
        private val BACKING_OFF = Sample("sampling_backoff")
        private val UNAVAILABLE = Sample("schedstat_unavailable")
    }
}
