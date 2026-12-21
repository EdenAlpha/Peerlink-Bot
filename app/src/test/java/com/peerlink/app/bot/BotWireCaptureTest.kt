package com.peerlink.app.bot

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class BotWireCaptureTest {
    @Test fun batchedRecordingCapsAtCompletePairsAndSnapshotFlushesThem() {
        val folder = Files.createTempDirectory("bot-wire-block").toFile()
        try {
            val file = File(folder, "live.csv")
            val snapshot = File(folder, "snapshot.csv")
            BotWireCapture(file, includePayload = false, maxBytes = 25_000L,
                queueCapacity = 2048, timingBatchMs = 10_000L).use { capture ->
                repeat(650) { i ->
                    val receipt = FerryReceipt(1000L + i, 2020L + i, 3000L + i, 0)
                    capture.recordTransfer(PacketFlowTrace.Point.GAME_RX, false, null, receipt,
                        3040L + i, 3050L + i, 3060L + i, 1, length = 64)
                }
                capture.snapshot(snapshot)
            }
            fun rows(f: File) = f.readLines().filter { it.firstOrNull()?.isDigit() == true }
            val saved = rows(file)
            assertTrue(file.length() in 16_384L..25_000L)
            assertTrue(saved.size in 2 until 1300 && saved.size % 2 == 0)
            assertEquals(saved, rows(snapshot))
            assertTrue(file.readLines().last().contains("packets=${saved.size} queueOrCapDrops=${1300 - saved.size} writeErrors=0 capped=true"))
            saved.chunked(2).forEachIndexed { i, pair ->
                val rx = pair[0].split(',')
                val tx = pair[1].split(',')
                assertEquals("GAME_RX", rx[2])
                assertEquals("ENGINE_TX", tx[2])
                assertEquals((2020L + i).toString(), rx[7])
                assertEquals(rx[7], tx[7])
            }
        } finally { folder.deleteRecursively() }
    }

    @Test fun aRetryRetainsTheCompletedTraceAndItsStatus() {
        val folder = Files.createTempDirectory("bot-wire-retry").toFile()
        try {
            val current = File(folder, "bot_transport.csv")
            val previous = File(folder, "bot_transport_previous.csv")
            previous.writeText("older attempt")
            BotWireCapture(current, wallMs = { 123 }, elapsedNs = { 456 }).use { capture ->
                capture.record(PacketFlowTrace.Point.GAME_RX, false, byteArrayOf(0x42))
            }

            BotWireRecorder.archive(current, previous)
            assertFalse(current.exists())
            BotWireCapture(current, wallMs = { 789 }, elapsedNs = { 900 }).use { capture ->
                capture.record(PacketFlowTrace.Point.GAME_RX, false, byteArrayOf(0x43))
            }
            assertTrue(previous.readText().contains("123,456,GAME_RX,host,1,42"))
            assertTrue(previous.readText().contains("# final packets=1 queueOrCapDrops=0"))
            assertTrue(current.readText().contains("789,900,GAME_RX,host,1,43"))
        } finally { folder.deleteRecursively() }
    }

    @Test fun directAndVpnPayloadsSurviveEveryBoundaryAndBufferReuse() {
        val folder = Files.createTempDirectory("bot-wire").toFile()
        try {
            BotWireCapture(File(folder, "live.csv"), wallMs = { 123 }, elapsedNs = { 456 }).use { capture ->
                val payload = ByteArray(256) { it.toByte() }
                for (vpn in listOf(false, true)) for (point in PacketFlowTrace.Point.entries)
                    capture.record(point, vpn, payload)
                payload.fill(0)
                val snapshot = capture.snapshot(File(folder, "export.csv"))
                val rows = snapshot.readLines().filter { it.firstOrNull()?.isDigit() == true }
                assertEquals(8, rows.size)
                for (row in rows) {
                    val columns = row.split(',')
                    assertEquals("123", columns[0]); assertEquals("456", columns[1])
                    assertEquals("256", columns[4])
                    assertArrayEquals(ByteArray(256) { it.toByte() }, columns[5].chunked(2).map { it.toInt(16).toByte() }.toByteArray())
                }
                assertEquals(PacketFlowTrace.Point.entries.map { it.name }.toSet(), rows.map { it.split(',')[2] }.toSet())
                assertEquals(setOf("host", "vpn"), rows.map { it.split(',')[3] }.toSet())
                assertTrue(snapshot.readText().contains("queueOrCapDrops=0 writeErrors=0"))
                assertTrue(snapshot.readText().contains("flushCompleted=true"))
                val stable = snapshot.readText()
                capture.record(PacketFlowTrace.Point.GAME_RX, false, byteArrayOf(99))
                assertEquals(stable, snapshot.readText())
            }
        } finally { folder.deleteRecursively() }
    }

    @Test fun onlyCompletedLateDirectTransfersNotifyFromTheWriter() {
        val folder = Files.createTempDirectory("bot-forward-burst").toFile()
        val signals = mutableListOf<Triple<Long, Long, Int>>()
        val originalThread = Thread.currentThread()
        try {
            BotWireCapture(File(folder, "live.csv"), onLateForward = { rx, tx, tid ->
                check(Thread.currentThread() !== originalThread)
                signals.add(Triple(rx, tx, tid))
            }).use { capture ->
                val receipt = FerryReceipt(90, 100, 101, 2)
                val point = PacketFlowTrace.Point.GAME_RX
                val data = byteArrayOf(42)
                capture.recordTransfer(point, true, data, receipt, 110, 40_000_100, 142, 80, 17)
                capture.recordTransfer(point, false, data, receipt, 110, 0, 0, -1, 17)
                capture.recordTransfer(point, false, data, receipt, 110, 37_000_100, 142, 80, 17)
                capture.recordTransfer(point, false, data, receipt, 110, 40_000_100, 142, 80, 17)
                capture.snapshot(File(folder, "export.csv"))
            }
            assertEquals(listOf(Triple(100L, 40_000_100L, 17)), signals)
        } finally { folder.deleteRecursively() }
    }

    @Test fun payloadFileLimitStillAllowsTheLateForwardSignal() {
        val folder = Files.createTempDirectory("bot-forward-cap").toFile()
        val signals = mutableListOf<Int>()
        try {
            BotWireCapture(File(folder, "live.csv"), maxBytes = 600,
                onLateForward = { _, _, tid -> signals.add(tid) }).use { capture ->
                capture.record(PacketFlowTrace.Point.GAME_RX, false, ByteArray(150))
                val snapshot = File(folder, "export.csv")
                assertTrue(capture.snapshot(snapshot).readText().contains("capped=true"))
                capture.recordTransfer(PacketFlowTrace.Point.GAME_RX, false, byteArrayOf(42),
                    FerryReceipt(90, 100, 101, 2), 110, 40_000_100, 142, 80, 17)
                capture.snapshot(snapshot)
            }
            assertEquals(listOf(17), signals)
        } finally { folder.deleteRecursively() }
    }

    @Test fun forwardUsesTheSocketTimestampsEvenIfTheWriterRunsLater() {
        val folder = Files.createTempDirectory("bot-wire-forward").toFile()
        try {
            BotWireCapture(File(folder, "live.csv"), wallMs = { 99999 }, elapsedNs = { 99999 }).use { capture ->
                val received = FerryReceipt(10, 20, 1000, 2)
                val data = byteArrayOf(0xca.toByte(), 0xfe.toByte())
                capture.recordTransfer(PacketFlowTrace.Point.GAME_RX, false, data, received, 30, 45, 1001, 7)
                capture.recordTransfer(PacketFlowTrace.Point.ENGINE_RX, true, data, received, 35, 47, 1002, 8)
                capture.recordTransfer(PacketFlowTrace.Point.GAME_RX, true, data, received, 0, 0, 0, -1)
                val rows = capture.snapshot(File(folder, "export.csv")).readLines()
                    .filter { it.firstOrNull()?.isDigit() == true }
                assertEquals(listOf(
                    "1000,20,GAME_RX,host,2,cafe,10,20,,", "1001,45,ENGINE_TX,host,2,cafe,10,20,30,7",
                    "1000,20,ENGINE_RX,vpn,2,cafe,10,20,,", "1002,47,GAME_TX,vpn,2,cafe,10,20,35,8",
                    "1000,20,GAME_RX,vpn,2,cafe,10,20,,"
                ), rows)
            }
        } finally { folder.deleteRecursively() }
    }

    @Test fun normalRoomRetainsForwardTimingWithoutCopyingPayloadsOrStartingAProbe() {
        val folder = Files.createTempDirectory("bot-wire-timing").toFile()
        try {
            BotWireCapture(File(folder, "live.csv"), includePayload = false,
                schedulerFile = { error("Normal room read a per-thread counter") },
                onLateForward = { _, _, _ -> error("Normal room requested a scheduler trace") },
            ).use { capture ->
                val receipt = FerryReceipt(10, 20, 1000, 2)
                capture.recordTransfer(PacketFlowTrace.Point.GAME_RX, false, null, receipt,
                    30, 80_000_040, 1080, 700, 17, length = 256)
                capture.recordTransfer(PacketFlowTrace.Point.ENGINE_RX, true, byteArrayOf(66), receipt,
                    0, 0, 0, -1)
                val text = capture.snapshot(File(folder, "export.csv")).readText()
                assertTrue(text.contains("payload_hex is omitted in timing-only recording"))
                assertEquals(listOf(
                    "1000,20,GAME_RX,host,256,,10,20,,", "1080,80000040,ENGINE_TX,host,256,,10,20,30,700",
                    "1000,20,ENGINE_RX,vpn,1,,10,20,,",
                ), text.lineSequence().filter { it.firstOrNull()?.isDigit() == true }.toList())
                assertTrue(text.contains("queueOrCapDrops=0 writeErrors=0"))
            }
        } finally { folder.deleteRecursively() }
    }

    private fun awaitWriter(predicate: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (!predicate() && System.nanoTime() < end) Thread.sleep(2)
        assertTrue(predicate())
    }

    @Test fun timingWriterServicesSnapshotAndCloseWithoutWaitingForABatchTimeout() {
        val folder = Files.createTempDirectory("bot-wire-timing-close").toFile()
        val file = File(folder, "live.csv")
        try {
            BotWireCapture(file, includePayload = false, timingBatchMs = 10_000).use { capture ->
                fun packet() = capture.record(PacketFlowTrace.Point.GAME_RX, false, byteArrayOf(3))
                packet()
                awaitWriter { capture.stats().startsWith("packets=1 ") }
                repeat(32) { packet() }
                val text = capture.snapshot(File(folder, "snapshot.csv")).readText()
                assertTrue(text.contains("flushCompleted=true"))
                assertEquals(33, text.lineSequence().count { it.firstOrNull()?.isDigit() == true })
                repeat(32) { packet() }
            }
            val final = file.readLines().last()
            assertTrue(final.startsWith("# final packets=65 queueOrCapDrops=0 writeErrors=0"))
            assertTrue(final.substringAfter("timingBatches=").toLong() < 10)
        } finally { folder.deleteRecursively() }
    }

    @Test fun timingWriterDrainsNearlyFullQueueBeforeItsTimerAndFlushesIdleData() {
        val folder = Files.createTempDirectory("bot-wire-timing-pressure").toFile()
        try {
            val file = File(folder, "pressure.csv")
            BotWireCapture(file, includePayload = false, queueCapacity = 8, timingBatchMs = 10_000).use { capture ->
                fun packet() = capture.record(PacketFlowTrace.Point.ENGINE_RX, false, byteArrayOf(1))
                packet()
                awaitWriter { capture.stats().startsWith("packets=1 ") }
                repeat(6) { packet() }
                awaitWriter { capture.stats().startsWith("packets=7 ") }
                assertTrue(capture.stats().contains("queueOrCapDrops=0"))
            }
            val sparse = File(folder, "sparse.csv")
            BotWireCapture(sparse, includePayload = false).use { capture ->
                capture.record(PacketFlowTrace.Point.ENGINE_RX, false, byteArrayOf(9))
                awaitWriter { sparse.readLines().any { it.firstOrNull()?.isDigit() == true } }
                assertTrue(capture.stats().endsWith("timingBatches=1"))
            }
        } finally { folder.deleteRecursively() }
    }

    @Test fun aBlockedCounterReaderLeavesTheProducerFreeAndPreservesPacketRows() {
        val folder = Files.createTempDirectory("bot-wire-scheduler").toFile()
        val captureFile = File(folder, "live.csv")
        val counters = File(folder, "schedstat").apply { writeText("2000 10 3\n") }
        val reading = CountDownLatch(1)
        val resume = CountDownLatch(1)
        try {
            BotWireCapture(captureFile, elapsedNs = { 190_000_000 }, schedulerFile = {
                require(it == 219)
                reading.countDown()
                check(resume.await(3, TimeUnit.SECONDS))
                counters
            }).use { capture ->
                val payload = byteArrayOf(0x23)
                capture.recordTransfer(PacketFlowTrace.Point.GAME_RX, false, payload,
                    FerryReceipt(10, 20, 1000, 2), 25, 80_000_025, 1001, 100, 219)
                assertTrue(reading.await(2, TimeUnit.SECONDS))
                try {
                    capture.recordTransfer(PacketFlowTrace.Point.GAME_RX, false, payload,
                        FerryReceipt(85_000_000, 89_000_000, 1089, 2), 89_000_025, 189_000_025, 1189, 100, 219)
                } finally { resume.countDown() }
            }
            val lines = captureFile.readLines()
            assertTrue(lines.any { it.startsWith("# send_wait rx_ns=20 point=GAME_RX status=window_started") })
            assertTrue(lines.any { it.startsWith("# send_wait rx_ns=89000000 point=GAME_RX status=no_sample_before_send") })
            assertEquals(4, lines.count { it.firstOrNull()?.isDigit() == true })
            assertTrue(lines.last().contains("queueOrCapDrops=0 writeErrors=0"))
        } finally {
            resume.countDown()
            folder.deleteRecursively()
        }
    }

    @Test fun sizeLimitReportsIncompleteCaptureWithoutTruncatingPackets() {
        val folder = Files.createTempDirectory("bot-wire-cap").toFile()
        try {
            val file = File(folder, "live.csv")
            BotWireCapture(file, maxBytes = 512).use { capture ->
                capture.record(PacketFlowTrace.Point.GAME_RX, false, ByteArray(4096))
                val text = capture.snapshot(File(folder, "export.csv")).readText()
                assertFalse(text.lineSequence().any { it.firstOrNull()?.isDigit() == true })
                assertTrue(text.contains("packets=0 queueOrCapDrops=1 writeErrors=0 capped=true"))
                assertTrue(file.length() <= 512)
            }
        } finally { folder.deleteRecursively() }
    }
}
