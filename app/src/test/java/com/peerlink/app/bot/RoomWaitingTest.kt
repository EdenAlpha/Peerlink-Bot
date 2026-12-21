package com.peerlink.app.bot

import org.junit.Assert.*
import org.junit.Test

class RoomWaitingTest {
    @Test fun everyEngineMessageHasAnUnambiguousId() {
        val messages = EngineProtocol::class.java.declaredFields
            .filter { it.type == Int::class.javaPrimitiveType && java.lang.reflect.Modifier.isStatic(it.modifiers) }
        assertTrue(messages.any { it.name == "ROOM_OCCUPANCY" })
        val collisions = messages.groupBy { it.getInt(null) }.values.filter { it.size > 1 }
        assertTrue("Repeated engine command ids: $collisions", collisions.isEmpty())
    }

    @Test fun onlyOneVerifiedRoomOccupantRenewsAndUnknownReleasesImmediately() {
        val calls = mutableListOf<Pair<Boolean, Boolean>>()
        val mode = RoomWaiting { alone, retired -> calls += alone to retired }
        mode.observe(0, 100)
        mode.observe(1, 3001)
        mode.observe(1, -1)
        assertTrue(calls.isEmpty())
        mode.observe(1, 20)
        mode.observe(1, 3000)
        mode.observe(0, 10)
        mode.observe(1, 10)
        mode.observe(1, 3001)
        assertEquals(listOf(true, true, false, true, false), calls.map { it.first })
        assertTrue(calls.none { it.second })
    }

    @Test fun joiningStoppingAndSessionCommandsAllPermanentlyEndPacing() {
        for (end in listOf(2, 3, RoomWaiting.FINISHED, null)) {
            val calls = mutableListOf<Pair<Boolean, Boolean>>()
            val mode = RoomWaiting { alone, retired -> calls += alone to retired }
            mode.observe(1, 1)
            if (end == null) mode.finish() else mode.observe(end, 9999)
            repeat(3) {
                mode.observe(1, 1)
                mode.finish()
            }
            assertEquals(listOf(true to false, false to true), calls)
        }
    }

    @Test fun aFullRoomNeverStartsTheLimiterAndNewEnginesAreIndependent() {
        val calls = mutableListOf<Pair<Boolean, Boolean>>()
        fun engine() = RoomWaiting { alone, retired -> calls += alone to retired }
        val first = engine()
        first.finish()
        first.observe(1, 0)
        val second = engine()
        second.observe(1, 1)
        assertEquals(listOf(false to true, true to false), calls)
    }
}
