package com.peerlink.app.bot

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.io.IOException
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** Bounded loopback-only ferry for two disposable test engines. */
internal class TwoEngineRelay : AutoCloseable {
    private data class Pending(val channel: Int, val bytes: ByteArray)
    private val active = AtomicBoolean(true)
    private val failure = AtomicReference<String?>(null)
    private val lock = Any()
    private val sockets = Array(2) {
        arrayOf(socket("127.0.0.1"), socket("127.0.0.2"))
    }
    private val sources = Array(2) { arrayOfNulls<InetSocketAddress>(2) }
    private val pending = Array(2) { ArrayDeque<Pending>() }
    private val received = LongArray(2)
    private val forwarded = LongArray(2)
    private val dropped = LongArray(2)
    private val lastReceived = LongArray(2)
    private val lastForwarded = LongArray(2)
    private val workers = (0..1).flatMap { side -> (0..1).map { channel ->
        thread(name = "lab-relay-$side-$channel", isDaemon = true) { receive(side, channel) }
    } }

    fun port(side: Int, channel: Int): Int = sockets[side][channel].localPort
    fun counts(): LongArray = synchronized(lock) {
        check(failure.get() == null) { "Test relay failed: ${failure.get()}" }
        longArrayOf(received[0], received[1], forwarded[0], forwarded[1])
    }

    fun diagnostic(): String = synchronized(lock) {
        val now = SystemClock.elapsedRealtime()
        fun ages(values: LongArray) = values.joinToString(",") { if (it == 0L) "unknown" else (now - it).toString() }
        "received=${received.joinToString(",")} forwarded=${forwarded.joinToString(",")} " +
            "dropped=${dropped.joinToString(",")} receiveAgeMs=${ages(lastReceived)} " +
            "forwardAgeMs=${ages(lastForwarded)} workerFailed=${failure.get() != null}"
    }

    private fun socket(ip: String) = DatagramSocket(null).apply {
        bind(InetSocketAddress(ip, 0))
        soTimeout = 1000
    }

    private fun receive(side: Int, channel: Int) {
        val buffer = ByteArray(65535)
        while (active.get()) {
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                sockets[side][channel].receive(packet)
                val source = packet.socketAddress as? InetSocketAddress ?: continue
                if (!source.address.isLoopbackAddress &&
                    runCatching { NetworkInterface.getByInetAddress(source.address) }.getOrNull() == null) continue
                val bytes = packet.data.copyOfRange(packet.offset, packet.offset + packet.length)
                synchronized(lock) {
                    sources[side][channel] = source
                    received[side]++
                    lastReceived[side] = SystemClock.elapsedRealtime()
                    flush(side)
                    val target = 1 - side
                    if (!send(target, channel, bytes)) {
                        if (pending[target].size >= 64) { pending[target].removeFirst(); dropped[target]++ }
                        pending[target].addLast(Pending(channel, bytes))
                    }
                }
            } catch (_: SocketTimeoutException) {
                continue
            } catch (error: IOException) {
                if (!active.get()) return
                failure.compareAndSet(null, error.javaClass.simpleName)
                return
            }
        }
    }

    private fun flush(side: Int) {
        while (pending[side].isNotEmpty()) {
            val packet = pending[side].first()
            if (!send(side, packet.channel, packet.bytes)) return
            pending[side].removeFirst()
        }
    }

    private fun send(side: Int, channel: Int, bytes: ByteArray): Boolean {
        val destination = sources[side][channel] ?: sources[side].firstOrNull { it != null } ?: return false
        sockets[side][channel].send(DatagramPacket(bytes, bytes.size, destination))
        forwarded[side]++
        lastForwarded[side] = SystemClock.elapsedRealtime()
        return true
    }

    override fun close() {
        if (!active.getAndSet(false)) return
        sockets.forEach { group -> group.forEach { it.close() } }
        workers.forEach { it.join(500) }
    }
}
