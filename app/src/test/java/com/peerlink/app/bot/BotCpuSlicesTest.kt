package com.peerlink.app.bot

import org.junit.Assert.*
import org.junit.Test

class BotCpuSlicesTest {
    private fun rows(n: Long) = longArrayOf(
        100, 390, 0, 0,
        10, 12, n*220, 0, 11, 12, n*170, 1, 12, 18, n*50, 2, 13, 44, n*39, 3,
        14, 22, n*13, 4, 15, 41, n*9, 5, 16, 17, n*45, 6,
        17, n + 90, n*72, 1 // recreated thread, exclude
    )

    @Test fun limitedSamplesUseMatchingThreadsAndProcessTotals() {
        var calls = 0L
        val sampler = BotCpuSlices { rows(++calls) }
        val log = (0L..300L).mapNotNull { sampler.sample(it*1000, 1+27*it, 2000*it, 10, true) }
        assertEquals(6L, calls)
        assertEquals(3, log.size)
        for (line in log) {
            assertTrue(line.contains("processMs=8000 matchedMs=5460 matchedThreads=7"))
            assertTrue(line.contains("gameMs=2200 numbered6to13Ms=1700 videoMs=500 audioMs=390"))
            assertTrue(line.contains("renderMs=130 taskGraphMs=90 otherMs=450"))
        }
    }
    @Test fun preserveBoundedPartialRowsWhenDescheduledWithoutExtraScans() {
        var calls = 0L
        val sampler = BotCpuSlices { rows(++calls).apply { this[1] = 4_010; this[2] = 1 } }
        val sample = (0L..4L).mapNotNull { sampler.sample(it*1000, 1+27*it, 2000*it, 10, true) }.single()
        assertEquals(2L, calls)
        assertTrue(sample.contains("status=measured"))
        assertTrue(sample.contains("complete=false scanFlags=1,1"))
        assertTrue(sample.contains("readUs=4010,4010"))
        val stale = BotCpuSlices { rows(0).apply { this[1] = 20_000; this[2] = 1 } }
        assertTrue(stale.sample(1000, 27, 2000, 10, true)!!.contains("status=unavailable"))
    }

    @Test fun neverCompareAcrossAStoppageOrLongGap() {
        var calls = 0L
        val sampler = BotCpuSlices { rows(++calls) }
        for (it in listOf(0L,1,2,3,4,5,11,12,13,14)) {
            assertNull(sampler.sample(it*1000, 1+27*it, 2000*it, 10, it!=2L))
        }
        val result = sampler.sample(15000, 406, 30000, 10, true)!!
        assertTrue(result.contains("firstFrame=298 lastFrame=406"))
    }
    @Test fun missingLateAndInvalidCountersSkipEachAffectedWindow() {
        for (data in listOf(null, longArrayOf(1), rows(0).also { it[1] = 4000 })) {
            var calls = 0
            val sampler = BotCpuSlices { ++calls; data }
            val log = (0L..200L).mapNotNull { sampler.sample(it*1000, 1+27*it, 2000*it, 10, true) }
            assertEquals(3, calls)
            assertEquals(3, log.size)
            assertTrue(log.all { it.contains("status=unavailable") })
        }
    }

    @Test fun failedSecondReadingWaitsForTheNextPlannedWindow() {
        val reads = mutableListOf<Long>()
        var second = 0L
        val sampler = BotCpuSlices { reads.add(second); if (second == 4L) null else rows(reads.size.toLong()) }
        val log = (0L..200L).mapNotNull {
            second = it
            sampler.sample(it*1000, 1+27*it, 2000*it, 10, true)
        }
        assertEquals(listOf(0L, 4L, 60L, 64L, 120L, 124L), reads)
        assertTrue(log.first().contains("status=unavailable"))
        assertEquals(2, log.count { it.contains("status=measured") })
    }

    @Test fun partialSnapshotsKeepTotalAndShowMissingCpuSeparately() {
        var n = 0L
        val sampler = BotCpuSlices {
            n++
            // The second reading is cut short after the first worker.
            if (n == 1L) rows(n) else rows(n).copyOf(12).also { it[2] = 1 }
        }
        val line = (0L..4L).mapNotNull { sampler.sample(it*1000, 1+27*it, 2000*it, 10, true) }.single()
        assertTrue(line.contains("matchedMs=3900 matchedThreads=2"))
        assertTrue(line.contains("nonMainMs=5800 residualMs=4100 complete=false scanFlags=0,1"))
    }

    @Test fun coversDiagnosticsAndControlWithoutAssigningRoundingToAWorker() {
        var n = 0L
        val sampler = BotCpuSlices {
            n++
            longArrayOf(100, 390, 0, 0, 7, 18, 7*n, 7, 10, 12, n*220, 0, 25, 98, 24*n, 8)
        }
        val line = (0L..4L).mapNotNull { sampler.sample(it*1000, 1+27*it, 625*it, 10, true) }.single()
        assertTrue(line.contains("diagnosticsMs=70 controlMs=240 nonMainMs=300 residualMs=-10 complete=true"))
    }

    @Test fun reusedGameTidNeverProducesACpuEstimate() {
        var n = 0L
        val sampler = BotCpuSlices { rows(++n).also { it[5] = n } }
        val line = (0L..4L).mapNotNull { sampler.sample(it*1000, 1+27*it, 2000*it, 10, true) }.single()
        assertTrue(line.contains("reason=thread_changed"))
    }

    @Test fun singleWorkerUsesRegistrationAcrossBothSamplesAndKeepsTotal() {
        fun measure(atStart: Int, atEnd: Int): String {
            var calls = 0L
            val sampler = BotCpuSlices { rows(++calls) }
            return (0L..4L).mapNotNull { sampler.sample(it*1000, 1+27*it, 2000*it, 10, true,
                if (it == 0L) atStart else atEnd) }.single()
        }
        val registered = measure(16, 16)
        assertTrue(registered.contains("matchWorkerMs=450"))
        assertTrue(registered.contains("otherMs=1700"))
        assertTrue(registered.contains("matchedMs=5460"))
        for (sample in listOf(measure(-1,-1),measure(-1,16),measure(17,17),measure(10,10))) {
            assertTrue(sample.contains("matchWorkerMs=unknown"))
            assertFalse(sample.contains("numbered6to13Ms="))
            assertTrue(sample.contains("otherMs=2150"))
            assertTrue(sample.contains("matchedMs=5460"))
        }
    }

    @Test fun probeChecksTheActualWorkerOnlyDuringInitialSamples() {
        val probe = MatchWorkerProbe()
        assertNull(probe.observe(0) { error("no match") })
        assertNull(probe.observe(8) { it })
        assertNull(probe.observe(8) { 0 })
        assertTrue(probe.observe(8) { 9 }!!.contains("status=verified created=1 issued=1"))
        assertEquals(9, probe.thread)
        assertNull(probe.observe(8) { error("already verified") })
        val missing = MatchWorkerProbe()
        repeat(4) { assertNull(missing.observe(8) { 0 }) }
        assertTrue(missing.observe(8) { 0 }!!.contains("status=unverified"))
        assertNull(missing.observe(8) { error("bounded") })
        assertEquals(-1, missing.thread)
    }
}
