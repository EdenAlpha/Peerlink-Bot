package com.peerlink.app.bot

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class RoomQualityMeasurementsTest {
    private val rows = listOf(
        BotRelayQuality.Row("first", "a:1/b:2/b:2^c:3"),
        BotRelayQuality.Row("second", "d:4"),
        BotRelayQuality.Row("unreachable", "e:5"),
        BotRelayQuality.Row("bad", "none/bad:70000/invalid:0/malformed:999999999999"),
        BotRelayQuality.Row("skip", "f:6@nogs"),
    )

    @Test fun recordsMeasuredMinimumPerRegionWithNoInventedLatencyOrDuplicates() {
        val hits = AtomicInteger()
        RoomQualityMeasurements(rows, 2, { _, port ->
            hits.incrementAndGet()
            listOf(null, 91, 44, null, 20, null)[port]
        }).use { work ->
            assertEquals(3,work.expected)
            assertEquals(listOf("second" to 20, "first" to 44), work.finish())
            assertEquals(5, hits.get())
            assertFalse(work.freshFor(rows))
        }
    }

    @Test fun alternativesOfOneSlowRegionCanRunTogetherWithinTheWorkerLimit() {
        val two = CountDownLatch(2)
        val running = AtomicInteger()
        val peak = AtomicInteger()
        RoomQualityMeasurements(rows.take(1), 2, { _, port ->
            val n = running.incrementAndGet()
            peak.updateAndGet { maxOf(it, n) }
            two.countDown()
            check(two.await(3, TimeUnit.SECONDS))
            running.decrementAndGet()
            port
        }).use {
            assertEquals(listOf("first" to 1), it.finish())
            assertEquals(2, peak.get())
        }
    }

    @Test fun neverUseAnOldMeasurementForAnotherListOrStalledEntry() {
        var clock = 0L
        RoomQualityMeasurements(rows, 1, { _, _ -> null }, { clock }).use {
            assertTrue(it.freshFor(rows))
            assertFalse(it.freshFor(rows.toList()))
            clock = 30_001
            assertFalse(it.freshFor(rows))
            assertTrue(it.finish().isEmpty())
        }
    }

    @Test fun closingRoundInterruptsOutstandingWorkAndDisallowsReuse() {
        val entered = CountDownLatch(1)
        val done = CountDownLatch(1)
        val batch = RoomQualityMeasurements(rows, 1, { _, _ ->
            entered.countDown()
            try { Thread.sleep(10_000) } finally { done.countDown() }
            null
        })
        batch.use { assertTrue(entered.await(3, TimeUnit.SECONDS)) }
        assertTrue(done.await(3, TimeUnit.SECONDS))
        assertFalse(batch.freshFor(rows))
    }
}
