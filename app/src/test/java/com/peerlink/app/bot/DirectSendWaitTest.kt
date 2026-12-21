package com.peerlink.app.bot

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class DirectSendWaitTest {
    private val ms = 1_000_000L

    @Test fun accountsForEverythingOutsideTheSendAndRearmsMinutesLater() {
        val folder = Files.createTempDirectory("send-window").toFile()
        val file = File(folder, "schedstat")
        var clock = 0L
        try {
            DirectSendWait(file) { clock }.use { probe ->
                fun row(waitMs: Long) = file.writeText("10000  ${waitMs * ms} 330\n")
                clock = 11 * ms
                assertNull(probe.observe(10 * ms, 10 * ms, clock, 100))
                row(15)
                clock = 145 * ms
                assertEquals("window_started", probe.observe(100 * ms, 100 * ms, 143 * ms, 200)?.status)
                row(195)
                clock = 368 * ms
                // The previous send returned at 143 ms. Both the time until 152 and the last 3 ms are uncertain.
                assertEquals(DirectSendWait.Sample("measured", 180 * ms, 12 * ms, 168 * ms, 32 * ms),
                    probe.observe(150 * ms, 152 * ms, 365 * ms, 1 * ms))
                clock = 290_100 * ms
                assertEquals("window_started", probe.observe(clock - 100 * ms, clock - 100 * ms, clock, 0)?.status)
            }
        } finally { folder.deleteRecursively() }
    }

    @Test fun lateWriterUsesOnlyABaselineThatPrecedesTheSend() {
        val file = File.createTempFile("send-async", ".txt")
        var now = 0L
        try {
            DirectSendWait(file) { now }.use { probe ->
                fun observe(rx: Long, sent: Long, read: Long, wait: Long): DirectSendWait.Sample? {
                    now = read * ms
                    file.writeText("100 ${wait * ms} 2\n")
                    return probe.observe(rx * ms, rx * ms, sent * ms, 150)
                }
                assertEquals("window_started", observe(100, 141, 145, 5)?.status)
                assertEquals("no_sample_before_send", observe(143, 190, 205, 10)?.status)
                assertEquals(DirectSendWait.Sample("measured", 75 * ms, 13 * ms, 62 * ms, 19 * ms - 150),
                    observe(150, 244, 248, 80))
                assertEquals("writer_behind", observe(260, 300, 950, 85)?.status)
            }
        } finally { file.delete() }
    }

    @Test fun runnableTimePostedAfterAnEarlierLateReadIsNotChargedToTheNextSend() {
        val file = File.createTempFile("send-runnable", ".txt")
        var now = 210 * ms
        try {
            DirectSendWait(file) { now }.use { probe ->
                file.writeText("100 500 3\n")
                probe.observe(50 * ms, 50 * ms, 100 * ms, 80)
                file.writeText("100 ${500 + 48 * ms} 4\n")
                now = 268 * ms
                val sample = probe.observe(211 * ms, 211 * ms, 266 * ms, 100)
                assertEquals(DirectSendWait.Sample("measured", 48 * ms, 113 * ms, 0, 7 * ms - 100), sample)
            }
        } finally { file.delete() }
    }

    @Test fun aCostlyReadBacksOffWithoutMislabelingQueuedPackets() {
        val file = File.createTempFile("send-budget", ".txt")
        var now = 50 * ms
        var cost = 4 * ms
        try {
            file.writeText("100 50 2\n")
            DirectSendWait(file) { now.also { now += cost } }.use { probe ->
                assertEquals("window_started", probe.observe(0, 0, 50 * ms, 100)?.status)
                now = 100 * ms
                assertNull(probe.observe(99 * ms, 99 * ms, 100 * ms, 100))
                now = 145 * ms
                assertEquals("sampling_backoff", probe.observe(100 * ms, 100 * ms, now, 100)?.status)
                cost = 0
                now = 1_150 * ms
                assertEquals("measured", probe.observe(now - 90 * ms, now - 90 * ms, now, 100)?.status)
            }
        } finally { file.delete() }
    }

    @Test fun cachePermissionFailureAndReportUnavailableOrResetCounters() {
        val folder = Files.createTempDirectory("send-counters").toFile()
        val file = File(folder, "schedstat")
        var clock = 40 * ms
        try {
            DirectSendWait(file) { clock }.use { probe ->
                fun late(contents: String?): String {
                    contents?.let(file::writeText)
                    val end = clock
                    val out = probe.observe(end - 40 * ms, end - 40 * ms, end, 5)
                    clock += 45 * ms
                    return checkNotNull(out).status
                }
                assertEquals("schedstat_unavailable", late(null))
                assertEquals("schedstat_unavailable", late("31 17 2\n"))
                clock += 61_000 * ms
                assertEquals("window_started", late("1 0 4\n"))
                assertEquals("wait_counter_unverified", late("2 0 5\n"))
                assertEquals("measured", late("1 533 5\n"))
                assertEquals("counter_range", late("2 8 6\n"))
                assertEquals("schedstat_unavailable", late("1 wrong 5\n"))
            }
        } finally { folder.deleteRecursively() }
    }
}
