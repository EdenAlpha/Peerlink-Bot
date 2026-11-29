package com.peerlink.app.bot

import org.junit.Assert.*
import org.junit.Test

class MatchThreadPriorityTest {
    @Test fun maintainsOneThreadAndRestoresOnlyChangesThatItOwns() {
        val nice = mutableMapOf(21 to 0, 22 to -10, 23 to 3)
        val writes = mutableListOf<Pair<Int, Int>>()
        val policy = MatchThreadPriority(-4, nice::getValue, { tid, value ->
            nice[tid] = value
            writes.add(tid to value)
        }, nice::containsKey, {})
        policy.update(21, 0)
        nice[21] = 2
        policy.update(21, 1_000)
        assertEquals(2, nice[21])
        policy.update(21, 5_000)
        policy.update(22, 6_000)
        policy.update(23, 7_000)
        nice[23] = -10
        policy.update(0, 8_000)
        assertEquals(listOf(21 to -4, 21 to -4, 21 to 2, 23 to -4), writes)
        assertEquals(-10, nice[22])
        assertEquals(-10, nice[23])
        policy.update(99, 9_000)
        assertFalse(nice.containsKey(99))
    }

    @Test fun aDeniedFirstRequestCanRecoverWithoutRetryingEveryPoll() {
        var nice = 0
        var attempts = 0
        val events = mutableListOf<String>()
        val policy = MatchThreadPriority(-4, { nice }, { _, value ->
            if (++attempts == 1) throw SecurityException()
            nice = value
        }, { true }, { events.add(it) })
        policy.update(42, 0)
        policy.update(42, 500)
        policy.update(42, 5_000)
        policy.update(42, 10_000)
        assertEquals(-4, nice)
        assertEquals(2, attempts)
        assertEquals(2, events.size)
        policy.update(0, 10_001)
        assertEquals(0, nice)
    }
}
