package com.peerlink.app.tunnel

import java.io.Closeable
import java.io.IOException
import java.net.BindException
import java.net.DatagramSocket
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.PortUnreachableException
import java.net.SocketException
import java.net.StandardProtocolFamily
import java.nio.ByteBuffer
import java.nio.channels.ClosedByInterruptException
import java.nio.channels.ClosedChannelException
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey
import java.util.concurrent.TimeUnit

/** For real Binding requests passed to the Internet by a bot room's VPN. */
internal class StunBindingForwarder(
    private val prepare: (DatagramSocket) -> Boolean,
    private val running: () -> Boolean,
    private val opened: (Boolean) -> Unit,
    private val onRecovered: (String) -> Unit = {},
    private val write: (DatagramChannel, ByteBuffer, InetSocketAddress) -> Int =
        { socket, data, peer -> socket.send(data, peer) },
) : Closeable {
    private val flows = LinkedHashMap<InetSocketAddress, Flow>(8, 0.75f, true)

    internal class Flow(val client: InetSocketAddress, val channel: DatagramChannel) {
        private data class Request(val transaction: ByteBuffer, val server: InetSocketAddress,
                                   val changes: Int, val expires: Long)
        private val requests = ArrayDeque<Request>()

        @Synchronized fun send(server: InetSocketAddress, data: ByteArray, offset: Int, size: Int,
                               write: (DatagramChannel, ByteBuffer, InetSocketAddress) -> Int) {
            val now = System.nanoTime()
            while (requests.isNotEmpty() && requests.first().expires - now <= 0) requests.removeFirst()
            val transaction = transactionId(data, offset)
            val changes = changeRequest(data, offset, size)
            if (write(channel, ByteBuffer.wrap(data, offset, size), server) != size) {
                throw IOException("Could not send STUN Binding request")
            }
            requests.removeAll { it.transaction == transaction && it.server == server }
            if (requests.size == 64) requests.removeFirst()
            requests.addLast(Request(transaction, server, changes, now + TimeUnit.SECONDS.toNanos(45)))
        }

        @Synchronized fun hasPendingReplies(): Boolean {
            val now = System.nanoTime()
            return requests.any { it.expires - now > 0 }
        }

        /** Accept only a matching outstanding transaction and its permitted reply origin. */
        @Synchronized fun accepts(server: InetSocketAddress, payload: ByteArray): Boolean {
            if (!hasHeader(payload, 0, payload.size)) return false
            val type = word(payload, 0)
            if (type != 0x0101 && type != 0x0111) return false
            val now = System.nanoTime()
            val transaction = transactionId(payload, 0)
            val match = requests.firstOrNull {
                it.expires - now > 0 && it.transaction == transaction &&
                    (it.server.address == server.address || it.changes and 4 != 0) &&
                    (it.server.port == server.port || it.changes and 2 != 0)
            } ?: return false
            requests.remove(match)
            return true
        }
    }

    @Synchronized fun send(client: InetSocketAddress, server: InetSocketAddress, data: ByteArray,
                           offset: Int, size: Int, selector: ReadinessSelector): Boolean {
        if (!running()) return false
        val flow = socketFor(client, server, selector)
        if (!running()) return false
        try {
            flow.send(server, data, offset, size, write)
            return true
        } catch (error: IOException) {
            // A dead network can leave its UDP channel open. Only replace it after a
            // failed local write, never on a timeout or after a successful handoff.
            if (error is PortUnreachableException || error is ClosedByInterruptException ||
                (error !is SocketException && error !is ClosedChannelException) ||
                !running() || Thread.currentThread().isInterrupted ||
                (flow.channel.isOpen && flow.hasPendingReplies())) throw error
            discard(flow, selector)
            if (!running()) return false
            // Re-evaluate the active network and require VPN protection again.
            val replacement = socketFor(client, server, selector)
            if (!running()) return false
            try {
                replacement.send(server, data, offset, size, write)
            } catch (again: IOException) {
                discard(replacement, selector)
                throw again
            }
            onRecovered(error.javaClass.simpleName)
            return true
        }
    }

    private fun discard(flow: Flow, selector: ReadinessSelector) {
        flows.remove(flow.client)
        runCatching { flow.channel.close() }
        selector.wakeup()
    }

    private fun socketFor(client: InetSocketAddress, server: InetSocketAddress, selector: ReadinessSelector): Flow {
        var flow = flows[client]
        if (flow == null || !flow.channel.isOpen) {
            val family = if (server.address is Inet6Address) StandardProtocolFamily.INET6 else StandardProtocolFamily.INET
            val channel = DatagramChannel.open(family)
            try {
                channel.configureBlocking(false)
                if (!prepare(channel.socket())) throw IOException("VPN socket protection failed")
                if (!channel.socket().isBound) {
                    val port = client.port.takeIf { it >= 1024 } ?: 0
                    try {
                        channel.bind(bindAddress(family, port))
                    } catch (e: BindException) {
                        if (port == 0) throw e
                        // The game can own this port. Keep one OS-selected port across servers.
                        channel.bind(bindAddress(family, 0))
                    }
                }
                flow = Flow(client, channel)
                selector.register(channel, SelectionKey.OP_READ, flow)
                flows[client] = flow
                if (flows.size > 16) {
                    val oldest = flows.entries.iterator()
                    oldest.next().value.channel.close()
                    oldest.remove()
                }
                opened(channel.socket().localPort == client.port)
            } catch (e: Exception) {
                channel.close()
                throw e
            }
        }
        return flow
    }

    @Synchronized override fun close() {
        flows.values.forEach { runCatching { it.channel.close() } }
        flows.clear()
    }

    companion object {
        // Android's InetSocketAddress(port) always uses ::, which an INET channel rejects.
        internal fun bindAddress(family: StandardProtocolFamily, port: Int): InetSocketAddress {
            val wildcard = InetAddress.getByAddress(ByteArray(if (family == StandardProtocolFamily.INET) 4 else 16))
            return InetSocketAddress(wildcard, port)
        }

        fun isRequest(data: ByteArray, offset: Int, size: Int): Boolean =
            hasHeader(data, offset, size) && word(data, offset) == 0x0001

        private fun hasHeader(data: ByteArray, offset: Int, size: Int): Boolean =
            size >= 20 && size % 4 == 0 && offset >= 0 && offset <= data.size - size &&
                word(data, offset + 4) == 0x2112 && word(data, offset + 6) == 0xa442 &&
                word(data, offset + 2) == size - 20

        private fun word(bytes: ByteArray, at: Int): Int =
            ((bytes[at].toInt() and 255) shl 8) or (bytes[at + 1].toInt() and 255)

        private fun transactionId(data: ByteArray, offset: Int): ByteBuffer =
            ByteBuffer.wrap(data.copyOfRange(offset + 8, offset + 20))

        // RFC 5780 allows a different reply IP or port only when requested.
        private fun changeRequest(data: ByteArray, offset: Int, size: Int): Int {
            val end = offset + size
            var i = offset + 20
            while (i + 4 <= end) {
                val length = word(data, i + 2)
                val next = i + 4 + ((length + 3) and -4)
                if (next > end) return 0
                if (word(data, i) == 3 && length == 4) return data[i + 7].toInt() and 6
                i = next
            }
            return 0
        }
    }
}
