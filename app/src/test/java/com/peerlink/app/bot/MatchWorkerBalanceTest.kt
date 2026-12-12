package com.peerlink.app.bot

import org.junit.Assert.*
import org.junit.Test

class MatchWorkerBalanceTest {
    private class Fake : BotWorkers {
        var calls = 0
        var attempts = 0
        var allowed = true
        var activeNow = false
        var missing = false
        var uneven = false
        var failedRestores = 0
        var now = 0L
        var frame = 0L
        var waited = 0L
        var used = 0L
        val log = mutableListOf<String>()
        val timers = mutableListOf<Pair<Long, () -> Unit>>()
        val engine = MatchWorkerBalance(this, { now }, { delay, fn -> timers.add(now + delay to fn) }, log::add)
        var token = engine.playing(123)
        override fun counters(game: Int, discover: Boolean, active: Boolean): LongArray? {
            calls++
            assertEquals(123,game)
            assertEquals(active,activeNow)
            if (missing) return null
            return LongArray(9) { when {
                it == 0 -> 100L
                it == 8 && uneven -> now / 1000
                else -> now / 100
            } }
        }
        override fun equalize(game: Int): Boolean {
            assertFalse(activeNow)
            attempts++
            activeNow = true
            return allowed
        }
        override fun restore(): Boolean {
            if (failedRestores > 0) { failedRestores--; return false }
            activeNow = false
            return true
        }
        fun add(wait: Long = 250, late: Int = 15, frames: Long = 27,
                cpu: Long = 2100, live: Boolean = true, age: Long = 0, steps: Int = 50) {
            now += 1000
            waited += wait * 1_000_000
            frame += frames
            used += cpu
            engine.sample(token,123,now-age,frame,waited,used,"ticks=$steps overBudget=$late other=2",live)
        }
        fun start() {
            repeat(3) { add() }
            assertTrue(activeNow)
        }
        fun advanceTimer() {
            val (whenDue, fn) = timers.removeAt(0)
            now = maxOf(whenDue, now)
            fn()
        }
    }
    @Test fun requiresWaitAndMissesInTwoConsecutiveLiveWindows() {
        val a = Fake()
        repeat(4) { a.add(wait=400, late=1); a.add(wait=10,late=20) }
        assertEquals(0, a.calls)
        a.add()
        assertFalse(a.activeNow)
        a.add()
        assertTrue(a.activeNow)
        assertEquals(1, a.attempts)
    }
    @Test fun noMatchOrUnevenWorkerLoadLeavesPrioritiesAlone() {
        for (a in listOf(Fake().apply { missing=true },Fake().apply { uneven=true })) {
            repeat(5) { a.add() }
            assertEquals(0,a.attempts)
        }
    }
    @Test fun measureBothLateStepsAndQueueTimeAndStopAtTimeLimit() {
        val a = Fake()
        a.start()
        repeat(11) { a.add(wait=100,late=8);assertTrue(a.activeNow) }
        a.add(wait=100,late=8)
        assertFalse(a.activeNow)
        assertTrue(a.log.any { "trial_limit" in it })
        repeat(8) { a.add() }
        assertFalse(a.activeNow)
    }
    @Test fun regressionsRestoreImmediatelyAndDisableFurtherLiveChanges() {
        val regressions = listOf<(Fake)->Unit>(
            { it.add(wait=500) }, { it.add(late=24) }, { it.add(frames=22) },
            { it.add(cpu=2800) }, { it.add(age=600) }, { it.missing=true;it.add() })
        for(fail in regressions) {
            val a = Fake()
            a.start()
            fail(a)
            assertFalse(a.activeNow)
            repeat(18){ a.add(live=false) }
            assertEquals(1,a.attempts)
        }
    }
    @Test fun noGainOrHigherCpuCostIsNotAccepted() {
        for (test in listOf<(Fake)->Unit>({it.add()},{it.add(wait=100,late=9,cpu=2350)},
            {it.add(wait=260,late=8)}, {it.add(late=14,wait=100)})) {
            val a = Fake()
            a.start()
            repeat(2) { test(a) }
            assertFalse(a.activeNow)
            repeat(25) { a.add() }
            assertEquals(1,a.attempts)
        }
    }
    @Test fun fewerSimulationStepsMustNotLookLikeAnImprovement() {
        for (steps in listOf(40,46)) {
            val a = Fake()
            a.start()
            a.add(wait=110, late=4, steps=steps)
            assertEquals(steps == 46, a.activeNow)
            a.add(wait=110, late=4, steps=steps)
            assertFalse(a.activeNow)
        }
    }
    @Test fun noSamplerStillRestoresAndAnOldTimerCannotChangeANewSession() {
        val a = Fake()
        a.start()
        a.advanceTimer()
        assertFalse(a.activeNow)
        assertTrue(a.log.any { "expired" in it })
        val b = Fake()
        b.start()
        b.engine.playing(0)
        assertFalse(b.activeNow)
        b.token = b.engine.playing(123)
        // Ten seconds of cooldown and a second busy sample start a new trial.
        // A further two unimproved samples would correctly end it.
        repeat(10) { b.add() }
        assertFalse(b.activeNow)
        b.add()
        assertEquals(2,b.attempts)
        assertTrue(b.activeNow)
        repeat(2) { b.add(wait=100,late=8) }
        assertTrue(b.log.any { "status=review improved=true" in it })
        assertTrue(b.activeNow)
        b.advanceTimer()
        assertTrue(b.activeNow)
        b.engine.close()
        assertFalse(b.activeNow)
    }
    @Test fun aPauseOrThreadReplacementInvalidatesPendingSample() {
        for(tid in listOf(0,777)) {
            val a = Fake()
            a.add();a.add()
            a.engine.playing(tid)
            a.engine.playing(123)
            a.add()
            assertEquals(0,a.attempts)
        }
    }
    @Test fun partialChangeIsRolledBackAndRetriedOnAFailedRestore() {
        val a = Fake()
        a.allowed=false
        a.failedRestores=1
        repeat(3){a.add()}
        assertTrue(a.activeNow)
        a.advanceTimer()
        assertFalse(a.activeNow)
        assertTrue(a.log.any { "restore_retry verified=true" in it })
    }
}
