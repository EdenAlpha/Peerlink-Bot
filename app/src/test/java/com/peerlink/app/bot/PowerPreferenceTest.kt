package com.peerlink.app.bot

import org.junit.Assert.*
import org.junit.Test

class PowerPreferenceTest {
    private val frame = 16_666_666L
    @Test fun needsConsecutiveFastSamplesAndWithdrawsAtMostOnce() {
        val policy = PowerPreference()
        repeat(179) { assertNull(policy.sample((it+1)*frame, frame/2, frame)) }
        assertEquals(true, policy.sample(180*frame, frame/2, frame))
        assertNull(policy.sample(181*frame, frame*3/4, frame))
        assertEquals(false, policy.sample(182*frame, frame*3/4+1, frame))
        repeat(400) { assertNull(policy.sample((it+183)*frame, 10, frame)) }
    }
    @Test fun lostSamplesTargetChangesAndBadDurationsCancelTheTrial() {
        for ((start,elapsed,budget) in listOf(
            Triple(180*frame,1L,frame), Triple(182*frame,1L,frame),
            Triple(181*frame,1L,frame*2), Triple(181*frame,1L,0L),
            Triple(181*frame,0L,frame), Triple(181*frame,frame+1,frame))) {
            val policy = PowerPreference()
            repeat(180) { policy.sample((it+1)*frame,100,frame) }
            assertEquals(false,policy.sample(start,elapsed,budget))
        }
    }
    @Test fun slowWarmupOrLongFrameNeverTurnsOnEfficiency() {
        val policy = PowerPreference()
        repeat(2000) { assertNull(policy.sample((it+1)*frame, if (it%150==0) frame/2+1 else 10, frame)) }
        repeat(2000) { assertNull(policy.sample((it+5000)*frame, 10, 200_000_000L)) }
    }
}
