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
        assertEquals(4L, calls)
        assertEquals(2, log.size)
        for (line in log) {
            assertTrue(line.contains("processMs=8000 matchedMs=5460 matchedThreads=7"))
            assertTrue(line.contains("gameMs=2200 numbered6to13Ms=1700 videoMs=500 audioMs=390"))
            assertTrue(line.contains("renderMs=130 taskGraphMs=90 otherMs=450"))
        }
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
            assertEquals(2, calls)
            assertEquals(2, log.size)
            assertTrue(log.all { it.contains("status=unavailable") })
        }
    }

    @Test fun failedSecondReadingWaitsForTheNextPlannedWindow() {
        val reads = mutableListOf<Long>()
        var second = 0L
        val sampler = BotCpuSlices { reads.add(second); if (second == 14L) null else rows(reads.size.toLong()) }
        val log = (0L..200L).mapNotNull {
            second = it
            sampler.sample(it*1000, 1+27*it, 2000*it, 10, true)
        }
        assertEquals(listOf(10L, 14L, 60L, 64L), reads)
        assertTrue(log.first().contains("status=unavailable"))
        assertEquals(1, log.count { it.contains("status=measured") })
    }

    @Test fun preselectedTasksAreNeverLabelledAsAllProcessWork() {
        var n = 0L
        val sampler = BotCpuSlices { rows(++n).also { it[2] = 3 } }
        val result = (0L..14L).mapNotNull { sampler.sample(it*1000, 1+27*it, 2000*it, 10, true) }.single()
        assertTrue(result.contains("numbered6to13Ms=1700"))
        assertTrue(result.contains("residualMs=2540 complete=false scanFlags=3,3"))
    }

    @Test fun partialSnapshotsKeepTotalAndShowMissingCpuSeparately() {
        var n = 0L
        val sampler = BotCpuSlices {
            n++
            // The second reading is cut short after the first worker.
            if (n == 1L) rows(n) else rows(n).copyOf(12).also { it[2] = 1 }
        }
        val line = (0L..14L).mapNotNull { sampler.sample(it*1000, 1+27*it, 2000*it, 10, true) }.single()
        assertTrue(line.contains("matchedMs=3900 matchedThreads=2"))
        assertTrue(line.contains("nonMainMs=5800 residualMs=4100 complete=false scanFlags=0,1"))
    }

    @Test fun coversDiagnosticsAndControlWithoutAssigningRoundingToAWorker() {
        var n = 0L
        val sampler = BotCpuSlices {
            n++
            longArrayOf(100, 390, 0, 0, 7, 18, 7*n, 7, 10, 12, n*220, 0, 25, 98, 24*n, 8)
        }
        val line = (0L..14L).mapNotNull { sampler.sample(it*1000, 1+27*it, 625*it, 10, true) }.single()
        assertTrue(line.contains("diagnosticsMs=70 controlMs=240 nonMainMs=300 residualMs=-10 complete=true"))
    }

    @Test fun reusedGameTidNeverProducesACpuEstimate() {
        var n = 0L
        val sampler = BotCpuSlices { rows(++n).also { it[5] = n } }
        val line = (0L..14L).mapNotNull { sampler.sample(it*1000, 1+27*it, 2000*it, 10, true) }.single()
        assertTrue(line.contains("reason=thread_changed"))
    }

    @Test fun fullMatchReservesLateComparisonsAndNeverCrossesHalftime() {
        val reads = mutableListOf<Long>()
        var second = 0L
        val sampler = BotCpuSlices { reads.add(second); rows(reads.size.toLong()) }
        val log = (0L..700L).mapNotNull {
            second = it
            sampler.sample(it*1000, 1+27*it, 2000*it, 10, it !in 210L..279L, it >= 270L)
        }
        assertEquals(listOf(10L, 14L, 60L, 64L, 340L, 344L, 460L, 464L), reads)
        assertEquals(2, log.count { it.contains("half=2") && it.contains("status=measured") })
        assertEquals(4, log.size)
    }

    @Test fun abortedFirstPairAndRepeatedBreakFlagsCannotConsumeTheSecondHalfBudget() {
        var second = 0L
        val reads = mutableListOf<Long>()
        val sampler = BotCpuSlices { reads.add(second); rows(reads.size.toLong()) }
        val log = (0L..650L).mapNotNull {
            second = it
            val play = it != 11L && it != 13L && it !in 100L..179L
            sampler.sample(it*1000, 1+27*it, 2000*it, 10, play, it >= 165L && it != 243L)
        }
        assertEquals(listOf(10L, 12L, 60L, 64L, 240L, 244L, 360L, 364L), reads)
        assertEquals(3,log.size)
    }
}
