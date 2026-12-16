package com.peerlink.app.tunnel

import java.io.IOException
import java.net.DatagramPacket
import java.net.NoRouteToHostException
import java.net.PortUnreachableException
import java.nio.channels.DatagramChannel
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

    @Test fun staleOpenSocketIsReplacedOnceWithoutRestartingTheRoom() {
        for (ip in listOf("127.0.0.1", "::1")) {
            val host = InetAddress.getByName(ip)
            val sockets = mutableListOf<DatagramSocket>()
            var attempts = 0
            val recovered = mutableListOf<String>()
            ReadinessSelector().use { selector ->
                StunBindingForwarder({ sockets.add(it) }, { true }, {}, onRecovered = recovered::add, write = { channel, bytes, target ->
                    attempts++
                    if (channel.socket() === sockets.first()) throw NoRouteToHostException()
                    channel.send(bytes, target)
                }).use { proxy ->
                    DatagramSocket(0, host).use { a ->
                        DatagramSocket(0, host).use { b ->
                            val client = InetSocketAddress(host, 53)
                            var observed: InetSocketAddress? = null
                            repeat(6) { i ->
                                val server = if (i < 3) a else b
                                val request = packet(200 + i)
                                val frame = ByteArray(28) + request
                                assertTrue(proxy.send(client, server.localSocketAddress as InetSocketAddress,
                                    frame, 28, request.size, selector))
                                val source = received(server, request)
                                if (observed == null) observed = source
                                assertEquals(observed, source)
                            }
                            assertEquals(7, attempts)
                            assertEquals(listOf("NoRouteToHostException"), recovered)
                            assertEquals(2, sockets.size)
                            assertTrue(sockets.first().isClosed)
                        }
                    }
                }
                assertTrue(sockets.all { it.isClosed })
            }
        }
    }

    @Test fun persistentFailureIsBoundedAndCannotPoisonTheNextCheck() {
        val channels = mutableListOf<DatagramChannel>()
        ReadinessSelector().use { selector ->
            StunBindingForwarder({ true }, { true }, {}, write = { channel, _, _ ->
                channels.add(channel)
                throw NoRouteToHostException()
            }).use { proxy ->
                val client = InetSocketAddress(loopback, 53)
                val server = InetSocketAddress(loopback, 55555)
                repeat(2) { i ->
                    try {
                        proxy.send(client, server, packet(i), 0, 20, selector)
                        fail("a failed write must not be reported as sent")
                    } catch (_: NoRouteToHostException) { }
                    assertEquals(2 * (i + 1), channels.distinct().size)
                    assertTrue(channels.none { it.isOpen })
                }
            }
        }
    }

    @Test fun shutdownServerRejectionAndFailedProtectionNeverCauseExtraTraffic() {
        for (condition in listOf("stop", "unreachable", "denied")) {
            val sockets = mutableListOf<DatagramSocket>()
            var active = true
            var writes = 0
            ReadinessSelector().use { selector ->
                StunBindingForwarder({
                    sockets.add(it)
                    condition != "denied" || sockets.size == 1
                }, { active }, {}, onRecovered = { fail("false recovery") }, write = { _, _, _ ->
                    writes++
                    if (condition == "stop") active = false
                    if (condition == "unreachable") throw PortUnreachableException()
                    throw NoRouteToHostException()
                }).use { proxy ->
                    try {
                        proxy.send(InetSocketAddress(loopback, 53), InetSocketAddress(loopback, 55555),
                            packet(1), 0, 20, selector)
                        fail("failed write")
                    } catch (_: IOException) { }
                    assertEquals(1, writes)
                    assertEquals(if (condition == "denied") 2 else 1, sockets.size)
                }
                assertTrue(sockets.all { it.isClosed })
            }
        }
    }

    @Test fun anotherPendingCheckKeepsItsReplySocketOnALaterError() {
        var writes = 0
        val sockets = mutableListOf<DatagramSocket>()
        ReadinessSelector().use { selector ->
            StunBindingForwarder({ sockets.add(it) }, { true }, {}, write = { channel, bytes, server ->
                if (++writes == 2) throw NoRouteToHostException()
                channel.send(bytes, server)
            }).use { proxy ->
                DatagramSocket(0, loopback).use { server ->
                    val client = InetSocketAddress(loopback, 53)
                    val target = server.localSocketAddress as InetSocketAddress
                    proxy.send(client, target, packet(1), 0, 20, selector)
                    val first = received(server, packet(1))
                    try {
                        proxy.send(client, target, packet(2), 0, 20, selector)
                        fail("failed second request")
                    } catch (_: NoRouteToHostException) { }
                    assertEquals(1, sockets.size)
                    assertFalse(sockets.single().isClosed)
                    proxy.send(client, target, packet(3), 0, 20, selector)
                    assertEquals(first, received(server, packet(3)))
                    assertEquals(3, writes)
                }
            }
        }
    }

    @Test fun genuineRepliesFromNewAddressesFollowTheOriginalRequest() {
        val other = InetAddress.getByName("127.0.0.2")
        val client = InetSocketAddress(loopback, 53)
        ReadinessSelector().use { selector ->
            var outbound: DatagramChannel? = null
            StunBindingForwarder({ true }, { true }, {}, write = { channel, bytes, target ->
                outbound = channel
                channel.send(bytes, target)
            }).use { proxy ->
                DatagramSocket(0, loopback).use { a ->
                    DatagramSocket(0, other).use { b ->
                        val from = a.localSocketAddress as InetSocketAddress
                        val alternate = b.localSocketAddress as InetSocketAddress
                        val request = packet(400, change = 6)
                        proxy.send(client, from, request, 0, request.size, selector)
                        val seen = received(a, request)
                        val response = packet(400, type = 0x0101)
                        b.send(DatagramPacket(response, response.size, seen))
                        val timer = java.util.Timer(true)
                        timer.schedule(object : java.util.TimerTask() {
                            override fun run() { selector.wakeup() }
                        }, 1600)
                        val deadline = System.nanoTime() + 1_500_000_000L
                        try {
                            while (selector.select() <= 0) check(System.nanoTime() < deadline)
                            val flow = selector.selectedKeys().single().attachment() as StunBindingForwarder.Flow
                            val data = ByteBuffer.allocate(128)
                            val actual = flow.channel.receive(data)
                            assertSame(outbound, flow.channel)
                            assertEquals(alternate, actual)
                            assertFalse(flow.accepts(alternate, packet(500, type = 0x0101)))
                            assertTrue(flow.accepts(alternate, data.array().copyOf(data.position())))
                            assertFalse(flow.accepts(alternate, response))
                        } finally {
                            timer.cancel()
                        }
                    }
                }
            }
        }
    }
}
