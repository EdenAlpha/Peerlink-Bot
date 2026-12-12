package com.peerlink.app.bot

import org.junit.Assert.*
import org.junit.Test

class BotCpuSlicesTest {
    private fun rows(n: Long) = longArrayOf(
        100, 390,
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
    @Test fun neverCompareAcrossAStoppageOrLongGap() {
        var calls = 0L
        val sampler = BotCpuSlices { rows(++calls) }
        for (it in listOf(0L,1,2,3,4,5,11,12,13,14)) {
            assertNull(sampler.sample(it*1000, 1+27*it, 2000*it, 10, it!=2L))
        }
        val result = sampler.sample(15000, 406, 30000, 10, true)!!
        assertTrue(result.contains("firstFrame=298 lastFrame=406"))
    }
    @Test fun missingLateAndInvalidCountersStopTheSampler() {
        for (data in listOf(null, longArrayOf(1), rows(0).also { it[1] = 4000 })) {
            var calls = 0
            val sampler = BotCpuSlices { ++calls; data }
            val log = (0L..200L).mapNotNull { sampler.sample(it*1000, 1+27*it, 2000*it, 10, true) }
            assertTrue(log.single().contains("status=unavailable"))
            assertEquals(1, calls)
        }
    }
}
