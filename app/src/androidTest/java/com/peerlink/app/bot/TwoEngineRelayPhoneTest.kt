package com.peerlink.app.bot

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TwoEngineRelayPhoneTest {
    @Test(timeout = 20_000)
    fun forwardsEachDirectionWithoutChangingPayload() {
        repeat(2) { channel ->
            TwoEngineRelay().use { relay ->
                DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { a ->
                    DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { b ->
                        a.soTimeout = 3_000
                        b.soTimeout = 3_000
                        val address = InetAddress.getByName(if (channel == 0) "127.0.0.1" else "127.0.0.2")
                        val fromA = byteArrayOf(1, channel.toByte(), 3)
                        val fromB = byteArrayOf(4, channel.toByte(), 6)
                        a.send(DatagramPacket(fromA, fromA.size, InetSocketAddress(address, relay.port(0, channel))))
                        b.send(DatagramPacket(fromB, fromB.size, InetSocketAddress(address, relay.port(1, channel))))
                        val toA = DatagramPacket(ByteArray(16), 16)
                        val toB = DatagramPacket(ByteArray(16), 16)
                        a.receive(toA)
                        b.receive(toB)
                        assertArrayEquals(fromB, toA.data.copyOf(toA.length))
                        assertArrayEquals(fromA, toB.data.copyOf(toB.length))
                        assertEquals(relay.port(0, channel), toA.port)
                        assertEquals(relay.port(1, channel), toB.port)
                    }
                }
                val counts = relay.counts()
                assertEquals(listOf(1L, 1L, 1L, 1L), counts.toList())
                val status = relay.diagnostic()
                assertTrue(status, status.contains("received=1,1 forwarded=1,1 dropped=0,0"))
                assertTrue(status, status.contains("workerFailed=false"))
                assertTrue(status, !status.contains("AgeMs=unknown"))
            }
        }
    }
}
