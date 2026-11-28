package com.peerlink.app.bot

import org.junit.Assert.assertTrue
import org.junit.Test

class SchedulerTraceSamplesTest {
    @Test fun metadataWithoutCpuSwitchesIsReported() {
        val metadataOnly = byteArrayOf(10, 2, 64, 1)
        val coverage = SchedulerTraceSamples.inspect(metadataOnly.inputStream(), 21).summary(21)
        assertTrue(coverage, coverage.contains("Android returned no CPU switches"))
    }

    @Test fun ordinarySwitchCountsEvenIfTheTargetDidNotRun() {
        // Trace.packet.ftrace_events.event.sched_switch.next_pid = 42
        val raw = byteArrayOf(10, 8, 10, 6, 18, 4, 34, 2, 48, 42)
        val coverage = SchedulerTraceSamples.inspect(raw.inputStream(), 21).summary(21)
        assertTrue(coverage, coverage.contains("switches=1 gameTid=21 scheduled=0"))
        assertTrue(coverage, coverage.contains("game thread was not observed running"))
    }
}
