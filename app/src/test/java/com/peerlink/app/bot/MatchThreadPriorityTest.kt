package com.peerlink.app.bot

import org.junit.Assert.*
import org.junit.Test

class MatchThreadPriorityTest {
    @Test fun boostsAnAlreadyFavoredGameThreadAndRestoresItAtMatchEnd() {
        var nice = -10
        val events = mutableListOf<String>()
        val policy = MatchThreadPriority(-16, { nice }, { _, value -> nice = value },
            { it == 42 }, events::add, fallbackTargets = listOf(-14, -4))
        policy.update(42, 0)
        assertEquals(-16, nice)
        assertTrue(events.single().contains("beforeNice=-10 actualNice=-16 requestedNice=-16"))
        policy.update(0, 500)
        assertEquals(-10, nice)
    }

    @Test fun preservesTheOldBoostWhenAndroidRejectsTheStrongerOne() {
        val nice = mutableMapOf(21 to -10, 22 to 0)
        val requests = mutableListOf<Pair<Int, Int>>()
        val policy = MatchThreadPriority(-14, nice::getValue, { tid, value ->
            requests.add(tid to value)
            if (value == -14) throw SecurityException()
            nice[tid] = value
        }, nice::containsKey, {}, fallbackTargets = listOf(-4))
        policy.update(21, 0)
        policy.update(21, 5_000)
        assertEquals(-10, nice[21])
        policy.update(22, 6_000)
        assertEquals(-4, nice[22])
        policy.update(0, 6_500)
        assertEquals(0, nice[22])
        assertEquals(listOf(21 to -14, 22 to -14, 22 to -4, 22 to 0), requests)
    }

    @Test fun fallsBackToThePreviousBuildPriorityThenToTheCompatibilityValue() {
        val nice = mutableMapOf(21 to 0, 22 to -10, 23 to -18, 24 to 0)
        val requests = mutableListOf<Pair<Int, Int>>()
        val policy = MatchThreadPriority(-16, nice::getValue, { tid, value ->
            requests.add(tid to value)
            if (value == -16 || tid in listOf(22, 24) && value == -14) throw SecurityException()
            nice[tid] = value
        }, nice::containsKey, {}, fallbackTargets = listOf(-14, -4))
        policy.update(21, 0)
        assertEquals(-14, nice[21])
        policy.update(21, 5_000)
        policy.update(22, 6_000)
        assertEquals(0, nice[21])
        assertEquals(-10, nice[22])
        policy.update(23, 7_000)
        policy.update(24, 8_000)
        assertEquals(-18, nice[23])
        assertEquals(-4, nice[24])
        policy.update(0, 9_000)
        assertEquals(0, nice[24])
        assertEquals(listOf(21 to -16, 21 to -14, 21 to 0, 22 to -16, 22 to -14,
            24 to -16, 24 to -14, 24 to -4, 24 to 0), requests)
    }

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
