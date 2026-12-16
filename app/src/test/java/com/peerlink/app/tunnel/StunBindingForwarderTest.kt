package com.peerlink.app.tunnel

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.StandardProtocolFamily
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class StunBindingForwarderTest {
    private val loopback = InetAddress.getByName("127.0.0.1")

    private fun packet(id: Int, type: Int = 1, change: Int = 0): ByteArray {
        val attributes = if (change == 0) 0 else 8
        val b = ByteBuffer.allocate(20 + attributes)
        b.putShort(type.toShort()).putShort(attributes.toShort()).putInt(0x2112a442).putLong(123L).putInt(id)
        if (attributes != 0) b.putShort(3).putShort(4).putInt(change)
        return b.array()
    }

    private fun received(server: DatagramSocket, expected: ByteArray): InetSocketAddress {
        val wire = DatagramPacket(ByteArray(256), 256)
        server.soTimeout = 1500
        server.receive(wire)
        assertArrayEquals(expected, wire.data.copyOf(wire.length))
        return wire.socketAddress as InetSocketAddress
    }

    @Test fun bindMatchesChannelFamilyEvenForAnOsSelectedPort() {
        for (port in listOf(0, 45678)) {
            for (family in listOf(StandardProtocolFamily.INET, StandardProtocolFamily.INET6)) {
                val address = StunBindingForwarder.bindAddress(family, port)
                assertEquals(port, address.port)
                assertTrue(address.address.isAnyLocalAddress)
                assertEquals(if (family == StandardProtocolFamily.INET) 4 else 16, address.address.address.size)
            }
        }
    }

    @Test fun twoGroupsOfThreeChecksKeepTheSamePortOnIpv4AndIpv6() {
        for (ip in listOf("127.0.0.1", "::1")) {
            val host = InetAddress.getByName(ip)
            val opened = mutableListOf<Boolean>()
            ReadinessSelector().use { selector ->
                StunBindingForwarder({ true }, { true }, opened::add).use { proxy ->
                    DatagramSocket(0, host).use { a ->
                        DatagramSocket(0, host).use { b ->
                            val client = InetSocketAddress(host, 53) // Must select an unprivileged port.
                            var source: InetSocketAddress? = null
                            repeat(6) { i ->
                                val server = if (i < 3) a else b
                                val req = packet(i + 10)
                                val frame = ByteArray(28) + req
                                assertTrue(proxy.send(client, server.localSocketAddress as InetSocketAddress,
                                    frame, 28, req.size, selector))
                                val actual = received(server, req)
                                assertNotEquals(client.port, actual.port)
                                if (source == null) source = actual
                                assertEquals(source, actual)
                            }
                            assertEquals(listOf(false), opened)
                        }
                    }
                }
            }
        }
    }

    @Test fun stoppedBridgeDoesNotReportAnySend() {
        ReadinessSelector().use { selector ->
            StunBindingForwarder({ error("unexpected preparation") }, { false }, { fail() }).use { proxy ->
                val end = InetSocketAddress(loopback, 12345)
                assertFalse(proxy.send(end, end, packet(1), 0, 20, selector))
            }
        }
    }

    @Test fun multipleServersSeeOnePortAndReplyBytesComeFromTheActualSender() {
        val keptPorts = mutableListOf<Boolean>()
        ReadinessSelector().use { selector ->
            StunBindingForwarder({ true }, { true }, keptPorts::add).use { proxy ->
                DatagramSocket(0, loopback).use { game ->
                    DatagramSocket(0, loopback).use { a ->
                        DatagramSocket(0, loopback).use { b ->
                            val client = game.localSocketAddress as InetSocketAddress
                            val serverA = a.localSocketAddress as InetSocketAddress
                            val serverB = b.localSocketAddress as InetSocketAddress
                            val one = packet(1)
                            val two = packet(2, change = 2)
                            proxy.send(client, serverA, one, 0, one.size, selector)
                            proxy.send(client, serverB, two, 0, two.size, selector)
                            val seenAtA = received(a, one)
                            assertEquals(seenAtA, received(b, two))
                            assertEquals(listOf(false), keptPorts) // The game's port was occupied.
                            val reply = packet(2, type = 0x0101)
                            a.send(DatagramPacket(reply, reply.size, seenAtA))
                            val deadline = System.nanoTime() + 1_500_000_000L
                            // Registration can generate an initial zero return. Wake a stalled reader on timeout.
                            val timer = java.util.Timer(true)
                            timer.schedule(object : java.util.TimerTask() {
                                override fun run() { selector.wakeup() }
                            }, 1600)
                            try {
                                while (selector.select() <= 0) check(System.nanoTime() < deadline)
                                val key = selector.selectedKeys().single()
                                val flow = key.attachment() as StunBindingForwarder.Flow
                                val data = ByteBuffer.allocate(128)
                                assertEquals(serverA, flow.channel.receive(data))
                                val bytes = data.array().copyOf(data.position())
                                assertArrayEquals(reply, bytes)
                                assertFalse(flow.accepts(serverA, packet(99, type = 0x0101)))
                                assertFalse(flow.accepts(serverB, packet(1, type = 0x0101)))
                                assertTrue(flow.accepts(serverA, bytes)) // Exact transaction, requested alternate port.
                                assertFalse(flow.accepts(serverA, bytes)) // Duplicate response.
                                assertTrue(flow.accepts(serverA, packet(1, type = 0x0111))) // A real error reply.
                                assertEquals(client, flow.client)
                                proxy.close()
                                assertFalse(flow.channel.isOpen)
                            } finally {
                                timer.cancel()
                            }
                        }
                    }
                }
            }
        }
    }

    @Test fun freeOriginalPortIsKeptAndUnrelatedDatagramsAreExcluded() {
        val req = packet(7)
        assertTrue(StunBindingForwarder.isRequest(byteArrayOf(0, 0) + req, 2, req.size))
        assertFalse(StunBindingForwarder.isRequest(req, 1, req.size))
        assertFalse(StunBindingForwarder.isRequest(req, 0, 19))
        assertFalse(StunBindingForwarder.isRequest(packet(7, type = 0x0101), 0, 20))
        assertFalse(StunBindingForwarder.isRequest(ByteArray(20), 0, 20))
        DatagramSocket(0, loopback).use { remote ->
            val availablePort = DatagramSocket(0, loopback).use { it.localPort }
            val client = InetSocketAddress(loopback, availablePort)
            ReadinessSelector().use { selector ->
                StunBindingForwarder({ true }, { true }, { assertTrue(it) }).use { proxy ->
                    proxy.send(client, remote.localSocketAddress as InetSocketAddress, req, 0, req.size, selector)
                    assertEquals(availablePort, received(remote, req).port)
                }
            }
        }
    }
}
