package com.peerlink.app.bot

import org.junit.Assert.*
import org.junit.Test

class MatchWorkerBalanceTest {
    private class Fake(val media: MatchMedia? = null) : BotWorkers {
        var calls = 0
        var attempts = 0
        var allowed = true
        var activeNow = false
        var missing = false
        var uneven = false
        var readDelay = 0L
        var failedRestores = 0
        var now = 0L
        var frame = 0L
        var waited = 0L
        var used = 0L
        val log = mutableListOf<String>()
        val timers = mutableListOf<Pair<Long, () -> Unit>>()
        val engine = MatchWorkerBalance(this, { now }, { delay, fn -> timers.add(now + delay to fn) }, log::add, media)
        var token = engine.playing(123)
        override fun counters(game: Int, discover: Boolean, active: Boolean): LongArray? {
            calls++
            assertEquals(123,game)
            assertEquals(active,activeNow)
            if (missing) return null
            now += readDelay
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
                cpu: Long = 2100, live: Boolean = true, age: Long = 0, steps: Int = 50,
                mediaToken: Long? = null) {
            now += 1000
            waited += wait * 1_000_000
            frame += frames
            used += cpu
            engine.sample(token,123,now-age,frame,waited,used,"ticks=$steps overBudget=$late other=2",live,mediaToken)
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
    @Test fun preview28RepeatedMissesStartATrialBeforeTheFirstMediaChange() {
        val trace = mutableListOf<String>()
        var now = 0L
        val media = MatchMedia({ error("media change overlapped balancing") }, {now},
            { _, _ -> error("media timer") }, trace::add)
        val a = Fake(media)
        val at = longArrayOf(0,1007,2028,3026,4035,5046,6060)
        val frames = longArrayOf(104,131,158,184,212,239,267)
        val wait = longArrayOf(15728467002,15841458538,15997404114,16189829193,
            16316073188,16416597611,16585596928)
        val cpu = longArrayOf(163653,165656,167984,170110,172541,174805,177183)
        val steps = listOf(60,54,60,39,50,58,57)
        val late = listOf(0,2,4,14,10,2,4)
        for (i in at.indices) {
            now = at[i]
            a.now = now
            val key = media.playing(123)
            val timing = "ticks=${steps[i]} overBudget=${late[i]}"
            a.engine.sample(a.token,123,now,frames[i],wait[i],cpu[i],timing,true,key)
            media.sample(key,123,now,frames[i],cpu[i],timing,true)
            assertEquals(i == 6,a.activeNow)
        }
        assertTrue(media.releasedForWorkers())
        assertTrue(trace.any { "reason=worker_pressure" in it })
        assertTrue(a.log.any { "pattern=recurring" in it && "ticks=318 late=36" in it })
        assertEquals(1,a.attempts)
        a.engine.close()
        assertFalse(a.activeNow)
    }

    @Test fun failedPriorityChangeLeavesTheMediaTrialAvailable() {
        val m = MatchMedia({ 7 }, { 0 }, { _, _ -> }, {})
        val key = m.playing(123)
        val a = Fake(m).apply { allowed = false }
        repeat(7) { a.add(wait=130, late=3, mediaToken=key) }
        assertEquals(1, a.attempts)
        assertFalse(a.activeNow)
        assertFalse(m.releasedForWorkers())
        assertTrue(m.allowWorkers(key,123,release=false))
    }

    @Test fun slowWorkerReadCannotBecomeTheBaselineForALaterTrial() {
        val a = Fake()
        repeat(3) { a.add(wait=125, late=3) }
        a.readDelay = 401
        a.add(wait=125, late=3)
        a.readDelay = 0
        repeat(6) { a.add(wait=125, late=3) }
        assertEquals(0, a.attempts)
        a.add(wait=125, late=3)
        assertTrue(a.activeNow)
    }

    @Test fun aStaleMediaTokenOrUnevenGroupCannotCancelTheFirstComparison() {
        val m = MatchMedia({ 7 }, { 0 }, { _, _ -> }, {})
        val key = m.playing(123)
        m.playing(0)
        val current = m.playing(123)
        val a = Fake(m)
        repeat(8) { a.add(wait=130,late=3,mediaToken=key) }
        assertEquals(0,a.calls)
        a.uneven = true
        repeat(8) { a.add(wait=130,late=3,mediaToken=current) }
        assertTrue(a.calls > 0)
        assertEquals(0,a.attempts)
        assertFalse(m.releasedForWorkers())
    }

    @Test fun trialCannotOverlapMediaOrAnUnconfirmedRestore() {
        var now = 0L
        val media = MatchMedia({ on -> if (on) 7 else -1 }, { now }, { _, _ -> }, {})
        val key = media.playing(123)
        val a = Fake(media)
        repeat(9) {
            now += 1000
            media.sample(key,123,now,27L*it,2000L*it,"ticks=60 overBudget=0",true)
        }
        repeat(8) { a.add(wait=130,late=3,mediaToken=key) }
        media.onDeadlinePressure()
        repeat(8) { a.add(mediaToken=key) }
        assertFalse(media.releasedForWorkers())
        assertEquals(0,a.calls)
    }

    @Test fun detectionSlidesAcrossEverySampleAlignmentAndUsesMatchingCpuCounters() {
        for (offset in 0..5) {
            val a = Fake()
            repeat(offset + 1) { a.add(wait=0, late=0) }
            repeat(5) { a.add(wait=105,late=3) }
            assertEquals(0,a.attempts)
            a.add(wait=105,late=3)
            assertEquals(1,a.attempts)
            assertTrue(a.log.any { "groupLastMs=2400" in it && "ms=6000" in it })
            repeat(2) { a.add(wait=60,late=1) }
            assertTrue(a.activeNow)
            assertTrue(a.log.any { "status=review improved=true" in it })
            a.engine.playing(0)
            assertFalse(a.activeNow)
        }
    }

    @Test fun repeatedDelaysCannotBridgeAStaleReadOrAShortPauseOnTheSameThread() {
        for (mode in 0..4) {
            val a = Fake()
            repeat(6) { a.add(wait=130,late=3) }
            when (mode) {
                0 -> a.add(wait=130,late=3,age=401)
                1 -> {
                    a.engine.playing(0)
                    val fresh = a.engine.playing(123)
                    a.add(wait=130,late=3)
                    a.token = fresh
                }
                2 -> a.add(wait=-1,late=3)
                3 -> a.add(wait=130,late=3,frames=0)
                else -> a.add(wait=130,late=3,steps=0)
            }
            repeat(6) { a.add(wait=130,late=3) }
            assertEquals(0,a.attempts)
            a.add(wait=130,late=3)
            assertTrue(a.activeNow)
            a.advanceTimer()
            assertFalse(a.activeNow)
        }
    }

    @Test fun acuteDelaysKeepTheShortPath() {
        val a = Fake()
        a.start()
        assertTrue(a.log.any { "pattern=acute" in it })
        assertEquals(2,a.calls)
    }

    @Test fun persistentJitterRequiresTwoFreshBlocksBusyWorkersAndAMeasuredImprovement() {
        val a = Fake()
        repeat(5) { a.add(wait=125, late=3) }
        a.add(live=false)
        repeat(6) { a.add(wait=125, late=3) }
        assertFalse(a.activeNow)
        a.add(wait=125,late=3)
        assertTrue(a.activeNow)
        repeat(2) { a.add(wait=125,late=3) }
        assertFalse(a.activeNow)
        assertTrue(a.log.any { "no_gain" in it })
        val b = Fake().apply { uneven=true }
        repeat(20) { b.add(wait=125,late=3) }
        assertEquals(0,b.attempts)
        assertTrue(b.log.any { "uneven_group" in it })
    }

    @Test fun singleSpikeScatteredWaitOrSlowCommandRateCannotStartATrial() {
        for (scenario in 0..3) {
            val a = Fake()
            repeat(19) { i ->
                when (scenario) {
                    0 -> a.add(wait=120, late=if (i%3==0) 14 else 0)
                    1 -> a.add(wait=if (i%2==0) 250 else 5, late=if (i%2==0) 0 else 9)
                    2 -> a.add(wait=140,late=6,frames=17)
                    else -> a.add(wait=45,late=6)
                }
            }
            assertEquals(0,a.attempts)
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
