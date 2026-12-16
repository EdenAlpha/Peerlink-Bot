package com.peerlink.app.service

import org.junit.Assert.*
import org.junit.Test

class VpnShutdownTest {
    @Test fun doesNotDisconnectARegularPeerVpn() {
        val peer = VpnShutdown()
        assertNull(peer.closeRoom { fail("peer tunnel must stay active") })
        peer.cleanedUp()
        assertFalse(peer.complete)
        peer.serviceDestroyed()
        assertTrue(peer.complete)
    }

    @Test fun retryWaitsForBothSignalsInEitherOrder() {
        for (cleanupFirst in listOf(true, false)) {
            val old = VpnShutdown().apply { markRoom() }
            var calls = 0
            val ticket = checkNotNull(old.closeRoom { calls++ })
            assertSame(ticket, old.closeRoom { calls++ })
            assertEquals(1, calls)
            assertFalse(ticket.isCompleted)
            if (cleanupFirst) old.cleanedUp() else old.serviceDestroyed()
            assertFalse(ticket.isCompleted)
            if (cleanupFirst) old.serviceDestroyed() else old.cleanedUp()
            assertTrue(ticket.isCompleted)
            assertTrue(old.complete)
            assertSame(ticket, old.closeRoom { fail() })
        }
    }

    @Test fun aLateShutdownFromTheOldRoomCannotReleaseItsReplacement() {
        val old = VpnShutdown().apply { markRoom() }
        val next = VpnShutdown().apply { markRoom() }
        old.serviceDestroyed()
        val oldTicket = checkNotNull(old.closeRoom { fail() })
        val nextTicket = checkNotNull(next.closeRoom { next.cleanedUp() })
        old.cleanedUp()
        old.serviceDestroyed()
        assertTrue(oldTicket.isCompleted)
        assertFalse(nextTicket.isCompleted)
        next.serviceDestroyed()
        assertTrue(nextTicket.isCompleted)
    }
}
