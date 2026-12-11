package com.peerlink.app.bot

import org.junit.Assert.*
import org.junit.Test

class RoomSessionConnectionTest {
    private val samePorts = mapOf("address_ipv4" to mapOf("host_port" to 38845, "reflexive_port" to 38845))
    private val changedPorts = mapOf("address_ipv4" to mapOf("host_port" to 14967, "reflexive_port" to 60208))
    private val emptyReply = mapOf<String, Any?>("result" to "NOERR", "connecting_start_time" to 200L)
    private val direct = emptyReply + mapOf("game_sycom" to "P2P", "peer" to samePorts)
    private val relay = emptyReply + mapOf("game_sycom" to "SC",
        "gamerelay" to mapOf("ip_addr" to "192.0.2.9", "port" to "5001"))
    private val lines = mutableListOf<String>()
    private val statuses = mutableListOf<String>()
    private var pauses = 0

    private fun run(initial: Map<*, *>?, vararg replies: Map<*, *>, previous: Long? = null): RoomSessionConnection? {
        val remaining = replies.iterator()
        val result = RoomSessionConnection.await(initial, previous, { true },
            { check(remaining.hasNext()) { "Unexpected extra session read" }; remaining.next() },
            { it["peer"] as? Map<*, *> }, lines::add, statuses::add, { pauses++ })
        assertFalse("Not all expected reads were made", remaining.hasNext())
        return result
    }

    @Test fun confirmedDirectSessionStartsImmediatelyUsingItsOwnPeer() {
        val outcome = run(direct) as RoomSessionConnection.Direct
        assertSame(direct, outcome.session)
        assertSame(samePorts, outcome.opponent)
        assertEquals(0, pauses)
        assertTrue(lines.any { it.contains("mode=P2P") && it.contains("gamePort=preserved") })
    }

    @Test fun missingModeCanArriveLaterWithoutAssumingAnythingFromPortMapping() {
        val first = emptyReply + ("peer" to samePorts)
        val last = direct + ("peer" to changedPorts)
        val outcome = run(first, last) as RoomSessionConnection.Direct
        assertSame(last, outcome.session)
        assertSame(changedPorts, outcome.opponent)
        assertEquals(1, pauses)
        assertEquals(1, statuses.size)
        assertTrue(lines.any { it.contains("mode=<missing>") })
        assertTrue(lines.any { it.contains("mode=P2P") && it.contains("gamePort=changed") })
    }

    @Test fun threeIncompleteAnswersDoNotBecomeARelay() {
        val outcome = run(null, emptyReply, emptyReply + ("game_sycom" to null),
            emptyReply + ("game_sycom" to " ")) as RoomSessionConnection.Unavailable
        assertTrue(outcome.message.contains("hasn't confirmed"))
        assertFalse(outcome.relayAssigned)
        assertEquals(2, pauses)
        assertEquals(1, statuses.size)
        for (label in listOf("<missing>", "<null>", "<blank>")) assertTrue(lines.any { it.contains("mode=$label") })
    }

    @Test fun failedReadsAfterAnIncompleteReplyAlsoUseTheRetryBudget() {
        val failed = mapOf("result" to "_NET_FAIL")
        val outcome = run(emptyReply, failed, failed) as RoomSessionConnection.Unavailable
        assertTrue(outcome.message.contains("hasn't confirmed"))
        assertEquals(2, pauses)
    }

    @Test fun explicitRelayStopsEvenIfTheServerSuppliesNoPeer() {
        val outcome = run(relay) as RoomSessionConnection.Unavailable
        assertTrue(outcome.message.contains("assigned a relay"))
        assertTrue(outcome.relayAssigned)
        assertEquals(0, pauses)
        assertTrue(lines.any { it.contains("mode=SC relayEndpoint=true peerAddress=false") })
        assertFalse(lines.any { it.contains("192.0.2.9") })
    }

    @Test fun unassignedRelayAndUnknownModesReportWhatWasReturned() {
        val noEndpoint = relay + ("gamerelay" to mapOf("ip_addr" to "0.0.0.0", "port" to 0))
        val incomplete = run(noEndpoint) as RoomSessionConnection.Unavailable
        assertTrue(incomplete.message.contains("SC without a relay address"))
        assertFalse(incomplete.relayAssigned)
        val other = run(relay + ("game_sycom" to "NEW_MODE")) as RoomSessionConnection.Unavailable
        assertTrue(other.message.contains("NEW_MODE"))
        assertFalse(other.relayAssigned)
        assertFalse(other.message.contains("assigned a relay"))
        val malformed = run(relay + ("game_sycom" to "invalid\nprivate text")) as RoomSessionConnection.Unavailable
        assertTrue(malformed.message.contains("unrecognized"))
        assertFalse(lines.any { "private text" in it })
        assertEquals(0, pauses)
    }

    @Test fun directWaitsForAnAddressAndRematchesIgnoreAnOldReply() {
        val stale = relay + ("connecting_start_time" to 150L)
        val outcome = run(stale, emptyReply + ("game_sycom" to "P2P"), direct, previous = 150L)
            as RoomSessionConnection.Direct
        assertSame(direct, outcome.session)
        assertEquals(2, pauses)
    }

    @Test fun anAnswerFromAnotherMatchCannotCompleteAnIncompleteSession() {
        val outcome = run(emptyReply, direct + ("connecting_start_time" to 201L)) as RoomSessionConnection.Unavailable
        assertTrue(outcome.message.contains("different match"))
    }

    @Test fun aClosedRoomOrCancellationStopsFurtherReads() {
        val outcome = run(mapOf("result" to "ERR_ROOM_NOT_FOUND")) as RoomSessionConnection.Unavailable
        assertTrue(outcome.message.contains("closed"))
        var active = true
        val cancelled = RoomSessionConnection.await(null, null, { active }, { active = false; direct },
            { error("Cancelled session must not reach the engine") }, lines::add, statuses::add, { fail("Unexpected retry") })
        assertNull(cancelled)
        assertEquals(0, pauses)
    }
}
