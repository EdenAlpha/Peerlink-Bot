package com.peerlink.app.bot

import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

internal data class FerryReceipt(val receiveCall: Long, val elapsed: Long, val wall: Long, val cpu: Long) {
    companion object {
        fun now(receiveCall: Long) = FerryReceipt(receiveCall, System.nanoTime(),
            System.currentTimeMillis(), android.os.Debug.threadCpuTimeNanos())
    }
}

/** A completed forward is queued as one item. Packet threads never wait on the file writer. */
internal class BotWireCapture(
    private val file: File,
    private val maxBytes: Long = 16L * 1024 * 1024,
    private val queueCapacity: Int = 1024,
    private val wallMs: () -> Long = System::currentTimeMillis,
    private val elapsedNs: () -> Long = System::nanoTime,
    private val schedulerFile: (Int) -> File = { tid -> File("/proc/self/task/$tid/schedstat") },
    private val onLateForward: (Long, Long, Int) -> Unit = { _, _, _ -> },
    val includePayload: Boolean = true,
    // This is only the writer's sleep. Forwarding already finished on the
    // socket thread. Export, close and a filling queue wake it immediately.
    private val timingBatchMs: Long = 400L,
) : Closeable {
    private sealed interface Item {
        class Packet(val point: PacketFlowTrace.Point, val vpn: Boolean,
                     val wall: Long, val elapsed: Long, val length: Int, val bytes: ByteArray?,
                     val receipt: FerryReceipt? = null, val sendStart: Long = 0,
                     val sent: Long = 0, val sentWall: Long = 0, val cpuDelta: Long = -1,
                     val senderTid: Int = 0) : Item {
            val rows get() = if (sent == 0L) 1L else 2L
            val lateDirect get() = !vpn && senderTid > 0 && sent != 0L && sent - elapsed > DirectSendWait.LATE_NS
            val payloadBytes get() = bytes?.size ?: 0
        }
        class Flush(val done: CountDownLatch) : Item
    }
    private val queue = ConcurrentLinkedQueue<Item>()
    private val slots = Semaphore(queueCapacity)
    private val bytesAvailable = Semaphore(4 * 1024 * 1024)
    private val available = Semaphore(0)
    // Normal packet arrivals accumulate permits while the writer waits here.
    // Only a control request or a nearly full queue interrupts the batch.
    private val expedite = Semaphore(0)
    @Volatile private var timingBatches = 0L
    private val io = Any()
    private val writer = file.bufferedWriter()
    private val written = AtomicLong()
    private val dropped = AtomicLong()
    private val errors = AtomicLong()
    @Volatile private var accepting = true
    @Volatile private var capped = false
    @Volatile private var bytesWritten = 0L
    private val thread: Thread

    init {
        val contents = if (includePayload) "unchanged UDP payload" else "omitted in timing-only recording"
        val header = "# bot_transport v2; payload_hex is $contents\n" +
            "# captureStartedAtMs=${wallMs()}\n" +
            "# route: host=direct socket, vpn=fabricated-address carrier; TX means local socket acceptance\n" +
            "# RX is the return from receive; TX is the return from send. Both rows of a forward share rx_ns.\n" +
            "ts_ms,elapsed_ns,point,route,payload_len,payload_hex,receive_call_ns,rx_ns,send_start_ns,ferry_cpu_ns\n"
        writer.write(header)
        writer.flush()
        bytesWritten = header.length.toLong()
        thread = Thread(::writeLoop, "bot-wire-capture").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
            start()
        }
    }

    fun record(point: PacketFlowTrace.Point, vpn: Boolean, payload: ByteArray) {
        if (!accepting) return
        enqueue(Item.Packet(point, vpn, wallMs(), elapsedNs(), payload.size,
            if (includePayload) payload.copyOf() else null))
    }

    // PeerSlot owns these payloads and never mutates them after handing them over.
    fun recordTransfer(point: PacketFlowTrace.Point, vpn: Boolean, bytes: ByteArray?, receipt: FerryReceipt,
                       sendStart: Long, sent: Long, sentWall: Long, cpuDelta: Long, senderTid: Int = 0,
                       length: Int = bytes?.size ?: 0) {
        enqueue(Item.Packet(point, vpn, receipt.wall, receipt.elapsed, length,
            if (includePayload) bytes else null, receipt, sendStart, sent, sentWall, cpuDelta, senderTid))
    }

    private fun enqueue(packet: Item.Packet) {
        if (!accepting) return
        if ((capped && !(includePayload && packet.lateDirect)) || packet.length !in 1..65535 || !slots.tryAcquire()) {
            dropped.addAndGet(packet.rows)
            return
        }
        if (packet.payloadBytes != 0 && !bytesAvailable.tryAcquire(packet.payloadBytes)) {
            slots.release()
            dropped.addAndGet(packet.rows)
            if (!accepting) available.release()
            return
        }
        if (!accepting) {
            if (packet.payloadBytes != 0) bytesAvailable.release(packet.payloadBytes)
            slots.release()
            available.release()
            return
        }
        queue.add(packet)
        available.release()
        if (!includePayload && slots.availablePermits() <= queueCapacity / 4) expedite.release()
    }

    fun stats(): String = "packets=${written.get()} queueOrCapDrops=${dropped.get()} " +
        "writeErrors=${errors.get()} capped=$capped bytes=$bytesWritten" +
        if (includePayload) "" else " timingBatches=$timingBatches"

    /** Called on the export worker. A stable copy prevents a live capture
     * changing while ZIP assembly is reading it. */
    fun snapshot(destination: File): File {
        val done = CountDownLatch(1)
        val live = accepting
        if (live) {
            queue.add(Item.Flush(done))
            available.release()
            if (!includePayload) expedite.release()
        }
        val flushed = live && done.await(2, TimeUnit.SECONDS)
        synchronized(io) {
            if (accepting) writer.flush()
            file.copyTo(destination, overwrite = true)
            destination.appendText("# snapshot ${stats()} flushCompleted=$flushed\n")
        }
        return destination
    }

    override fun close() {
        accepting = false
        available.release()
        if (!includePayload) expedite.release()
        thread.join(2000)
    }

    private fun writeLoop() {
        val blockLimit = if (includePayload) 512 else 16 * 1024
        val line = StringBuilder(blockLimit)
        val payloadHex = StringBuilder(256)
        var characters = CharArray(blockLimit)
        var pendingRows = 0L
        // One writer owns the block. Only the final write has to serialize with
        // snapshot(). Retain complete RX/TX pairs across a size boundary.
        fun writeBlock() {
            if (pendingRows == 0L) return
            if (characters.size < line.length) characters = CharArray(line.capacity())
            line.toCharArray(characters, 0, 0, line.length)
            synchronized(io) {
                writer.write(characters, 0, line.length)
                bytesWritten += line.length
                if ((written.getAndAdd(pendingRows) % 64L) + pendingRows >= 64L) writer.flush()
            }
            pendingRows = 0L
            line.setLength(0)
        }
        val threadWaits = mutableMapOf<Int, DirectSendWait>()
        try {
            var remaining = 0
            var collecting = false
            while (accepting || slots.availablePermits() < queueCapacity || queue.isNotEmpty()) {
                if (remaining == 0) {
                    if (collecting && accepting) {
                        if (expedite.tryAcquire(timingBatchMs, TimeUnit.MILLISECONDS)) expedite.drainPermits()
                        remaining = available.drainPermits()
                        if (remaining == 0) {
                            synchronized(io) { writer.flush() }
                            collecting = false
                            continue
                        }
                    } else {
                        available.acquire()
                        remaining = if (includePayload) 1 else 1 + available.drainPermits()
                    }
                    if (!includePayload) {
                        timingBatches++
                        collecting = true
                    }
                }
                remaining--
                when (val item = queue.poll()) {
                    is Item.Flush -> {
                        writeBlock()
                        synchronized(io) { writer.flush() }
                        item.done.countDown()
                    }
                    is Item.Packet -> {
                        if (item.payloadBytes != 0) bytesAvailable.release(item.payloadBytes)
                        slots.release()
                        if (includePayload && item.lateDirect)
                            onLateForward(item.elapsed, item.sent, item.senderTid)
                        if (capped) {
                            dropped.addAndGet(item.rows)
                            continue
                        }
                        val beforeRow = line.length
                        payloadHex.setLength(0)
                        item.bytes?.let { bytes ->
                            for (byte in bytes) {
                                val v = byte.toInt() and 255
                                payloadHex.append(HEX[v ushr 4]).append(HEX[v and 15])
                            }
                        }
                        appendRow(line, item, item.point, item.wall, item.elapsed, false, payloadHex)
                        if (item.sent != 0L) {
                            val tx = if (item.point == PacketFlowTrace.Point.GAME_RX)
                                PacketFlowTrace.Point.ENGINE_TX else PacketFlowTrace.Point.GAME_TX
                            appendRow(line, item, tx, item.sentWall, item.sent, true, payloadHex)
                        }
                        val senderTid = item.senderTid
                        if (includePayload && senderTid > 0 && item.sent != 0L) {
                            val probe = threadWaits[senderTid] ?: if (item.sent - item.elapsed > DirectSendWait.LATE_NS) {
                                DirectSendWait(schedulerFile(senderTid), elapsedNs).also { threadWaits[senderTid] = it }
                            } else null
                            probe?.observe(item.elapsed, item.sendStart, item.sent, item.cpuDelta)?.let { wait ->
                                appendWait(line, item, wait)
                            }
                        }
                        if (bytesWritten + line.length + FINAL_STATUS_RESERVE > maxBytes) {
                            line.setLength(beforeRow)
                            writeBlock()
                            capped = true
                            dropped.addAndGet(item.rows)
                        } else {
                            pendingRows += item.rows
                            if (remaining == 0 || includePayload || line.length >= blockLimit - 384) writeBlock()
                        }
                    }
                    null -> writeBlock()
                }
            }
            writeBlock()
        } catch (_: Exception) {
            errors.incrementAndGet()
            accepting = false
        } finally {
            for (probe in threadWaits.values) probe.close()
            while (true) {
                when (val item = queue.poll() ?: break) {
                    is Item.Flush -> item.done.countDown()
                    is Item.Packet -> {
                        if (item.payloadBytes != 0) bytesAvailable.release(item.payloadBytes)
                        slots.release()
                        dropped.addAndGet(item.rows)
                    }
                }
            }
            synchronized(io) {
                runCatching {
                    writer.use {
                        val trailer = "# final ${stats()}\n"
                        if (bytesWritten + trailer.length <= maxBytes) it.write(trailer)
                    }
                }.onFailure { errors.incrementAndGet() }
            }
        }
    }

    private fun appendWait(line: StringBuilder, item: Item.Packet, wait: DirectSendWait.Sample) {
        line.append("# send_wait rx_ns=").append(item.elapsed).append(" point=").append(item.point.name)
            .append(" status=").append(wait.status).append(" runQueueNs=").append(wait.runQueueNs)
            .append(" bracketNs=").append(wait.bracketNs)
            .append(" readyAtLeastNs=").append(wait.readyAtLeastNs)
            .append(" otherOffCpuAtLeastNs=").append(wait.otherOffCpuAtLeastNs).append('\n')
    }

    private fun appendRow(line: StringBuilder, item: Item.Packet, point: PacketFlowTrace.Point,
                          wall: Long, elapsed: Long, tx: Boolean, payloadHex: StringBuilder) = with(line) {
        append(wall).append(',').append(elapsed).append(',').append(point.name).append(',')
        append(if (item.vpn) "vpn" else "host").append(',').append(item.length).append(',')
        append(payloadHex)
        append(',')
        item.receipt?.let { append(it.receiveCall) }
        append(',')
        item.receipt?.let { append(it.elapsed) }
        append(',')
        if (tx) append(item.sendStart)
        append(',')
        if (tx && item.cpuDelta >= 0) append(item.cpuDelta)
        append('\n')
    }

    private companion object {
        const val HEX = "0123456789abcdef"
        const val FINAL_STATUS_RESERVE = 160
    }
}

/** Main-process lifecycle; failure to record must never stop forwarding. */
internal object BotWireRecorder {
    @Volatile private var capture: BotWireCapture? = null
    @Synchronized fun start(context: android.content.Context) {
        if (capture != null) return
        val file = File(context.filesDir, "bot_transport.csv")
        capture = runCatching {
            archive(file, File(context.filesDir, "bot_transport_previous.csv"))
            val app = context.applicationContext
            val detailed = BotHeapRecording.enabledForRooms(app)
            BotWireCapture(file, includePayload = detailed,
                timingBatchMs = if (!detailed && MatchWork.reduced(app)) 900L else 400L,
                onLateForward = { received, sent, tid ->
                    EngineHost.observeLateForward(app, received, sent, tid)
                })
        }.onFailure {
            com.peerlink.app.core.AppState.appendLog("[BOT-WIRE] capture unavailable=${it.javaClass.simpleName}")
        }.getOrNull()
    }
    internal fun archive(current: File, previous: File) {
        if (!current.isFile) return
        Files.move(current.toPath(), previous.toPath(), StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING)
    }
    fun recordTransfer(point: PacketFlowTrace.Point, vpn: Boolean, wire: ByteBuffer, receipt: FerryReceipt,
                       sendStart: Long = 0, sent: Long = 0, sentWall: Long = 0, cpuDelta: Long = -1,
                       senderTid: Int = 0, originalPayload: ByteArray? = null) {
        val recorder = capture ?: return
        val length = originalPayload?.size ?: wire.remaining()
        val payload = if (recorder.includePayload) {
            originalPayload ?: ByteArray(length).also { wire.duplicate().get(it) }
        } else null
        recorder.recordTransfer(point, vpn, payload, receipt, sendStart, sent, sentWall, cpuDelta, senderTid, length)
    }
    @Synchronized fun stop() { capture?.close(); capture = null }
    @Synchronized fun snapshots(context: android.content.Context): List<File> {
        val live = capture
        val current = File(context.cacheDir, "bot_transport.csv")
        return listOfNotNull(
            if (live != null) live.snapshot(current) else copyTrace(context, current),
            copyTrace(context, File(context.cacheDir, "bot_transport_previous.csv")),
        )
    }
    private fun copyTrace(context: android.content.Context, destination: File): File? {
        return File(context.filesDir, destination.name).takeIf { it.isFile }?.copyTo(destination, overwrite = true)
    }
}
