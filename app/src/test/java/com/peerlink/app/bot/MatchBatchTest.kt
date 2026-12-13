package com.peerlink.app.bot

import org.junit.Assert.*
import org.junit.Test

class MatchBatchTest {
    private class Driver : BatchControl {
        var now = 4000L
        var wait = 0L
        var cpu = 0L
        var ticks = 0L
        var frame = 0L
        var reads = 0
        var calls = 0
        var restores = 0
        var enabled = false
        var failStart = false
        var unavailable = false
        var problem = "first_job_pending"
        override fun readFailure() = problem
        var brokenTimer = false
        var width = 1L
        var size = 8L
        val log = mutableListOf<String>()
        val timers = mutableListOf<() -> Unit>()
        val engine = MatchBatch(this, {now}, { _, fn ->
            check(!brokenTimer)
            timers.add(fn)
        }, log::add)
        var token = engine.playing(777)
        override fun read(game: Int): LongArray? {
            assertEquals(777,game)
            reads++
            if (unavailable) return null
            return longArrayOf(size,if (enabled) width else size,0L,100L,ticks)
        }
        override fun start(game: Int): Boolean {
            assertFalse(enabled)
            calls++
            enabled = true
            return !failStart
        }
        override fun release(): Boolean { restores++; enabled = false; return true }
        fun step(commands: Long=27L, steps: Int=59, late: Int=1,
                 used: Long=if (enabled) 1600L else 2000L,
                 worker: Long=if (enabled) 35 else 72, delayed: Long=0L, live: Boolean=true,
                 gen: Long=token, waitMs: Long=100, gaps: Int=0, ready: Boolean=live) {
            now += 1000
            frame += commands
            ticks += worker
            wait += waitMs*1_000_000
            cpu += used
            engine.sample(gen,777,now-delayed,frame,cpu,wait,"ticks=$steps overBudget=$late gapSamples=$steps startGapsOver1p5Budget=$gaps",live,ready)
        }
        fun start() {
            repeat(4) { step(); assertFalse(enabled) }
            step()
            assertTrue(enabled)
        }
    }

    @Test fun earlyUninitializedTableWaitsForFreshChecksAndFullBaseline() {
        for (failure in listOf("owner_pending","first_job_pending","id_pending","renderer_pending","task_read")) {
            val d = Driver()
            d.problem = failure
            d.unavailable = true
            d.step()
            assertTrue(d.log.single().contains("status=deferred reason=$failure"))
            d.engine.playing(0)
            d.token = d.engine.playing(777)
            d.unavailable = false
            d.step()
            assertEquals(1,d.reads)
            d.start()
            assertEquals(3,d.reads)
            d.engine.close()
            assertEquals(1,d.restores)
        }
    }

    @Test fun retriesStayBoundedAcrossBreaksAndRejectUnknownOrUnsafeStates() {
        for (failure in listOf("first_job_pending","pool_changed","pool_layout","foreign_limit","image_check","duplicate_id","unknown")) {
            val d = Driver()
            d.problem = failure
            d.unavailable = true
            repeat(16) {
                d.engine.playing(0)
                d.token = d.engine.playing(777)
                d.step()
            }
            d.unavailable = false
            repeat(10) { d.step() }
            assertEquals(if (failure=="first_job_pending") 4 else 1,d.reads)
            assertTrue(d.log.last().contains("status=skipped reason=unverified_pool detail=$failure"))
            assertEquals(0,d.calls)
            assertEquals(0,d.restores)
        }
    }

    @Test fun noRetryAfterLosingAnAlreadyVerifiedGroup() {
        for (started in listOf(false,true)) {
            val d = Driver()
            if (started) d.start() else d.step()
            d.unavailable = true
            repeat(4) { d.step() }
            d.unavailable = false
            repeat(8) { d.step() }
            assertFalse(d.enabled)
            assertEquals(if (started) 1 else 0,d.calls)
            assertEquals(d.calls,d.restores)
        }
    }

    @Test fun recoveryNeedsAWholeFreshBaselineAndNeverStartsInSustainedSlowdown() {
        for (recover in listOf(false,true)) {
            val d = Driver()
            d.step()
            repeat(if (recover) 8 else 12) { d.step(steps=37); assertFalse(d.enabled) }
            repeat(3) { d.step(); assertFalse(d.enabled) }
            d.step()
            assertEquals(recover,d.enabled)
            if (recover) assertTrue(d.log.last().contains("ticks=236"))
            else assertTrue(d.log.last().contains("status=skipped reason=baseline_slow"))
            d.engine.close()
        }
    }

    @Test fun confirmsActualWidthAndCpuGainsThroughFullPlayThenReleases() {
        val d = Driver()
        d.start()
        repeat(60) { d.step(); assertTrue(d.enabled) }
        assertEquals(1,d.calls)
        assertEquals(17,d.reads)
        assertTrue(d.log.any { "confirmedWidth=1 keep=true" in it })
        d.engine.close()
        d.engine.close()
        assertFalse(d.enabled)
        assertEquals(1,d.restores)
    }

    @Test fun failsClosedOnMissingOrChangedPoolAndFailedStartOrWatchdog() {
        for (case in 0..6) {
            val d=Driver()
            when(case) {
                0 -> d.unavailable=true
                1 -> d.size=1
                2 -> d.size=17
                3 -> d.failStart=true
                4 -> d.brokenTimer=true
                5 -> d.width=3
                else -> d.width=0
            }
            repeat(20) { d.step() }
            assertFalse(d.enabled)
            assertEquals(if (case<3) 0 else 1,d.calls)
            assertEquals(d.calls,d.restores)
        }
    }

    @Test fun noBenefitOrSmootherButSlowerCannotStayOn() {
        for (mode in 0..4) {
            val d=Driver()
            d.start()
            repeat(4) {
                when (mode) {
                    0 -> d.step(worker=71)
                    1 -> d.step(used=1970)
                    2 -> d.step(commands=25,late=0)
                    3 -> d.step(steps=54)
                    else -> d.step(late=2)
                }
            }
            assertFalse(d.enabled)
            repeat(15) { d.step() }
            assertEquals(1,d.calls)
            assertEquals(1,d.restores)
        }
    }

    @Test fun stopsImmediatelyOnBadTimingEvenAfterAnEarlierGain() {
        for (mode in 0..10) {
            val d=Driver()
            d.start()
            repeat(8){ d.step() }
            assertTrue(d.enabled)
            when(mode) {
                0 -> d.step(steps=38)
                1 -> d.step(late=12)
                2 -> d.step(commands=18)
                3 -> d.step(delayed=501)
                4 -> d.step(live=false)
                5 -> d.step(commands=0)
                6 -> d.step(waitMs=310)
                7 -> d.step(used=2430)
                8 -> d.step(gaps=11)
                9 -> d.step(gaps=70)
                else -> { d.now+=5000; d.timers.first().invoke() }
            }
            assertFalse(d.enabled)
            assertEquals(1,d.restores)
        }
    }

    @Test fun rejectMoreLongGapsEvenWithUnchangedAverageRate() {
        val d = Driver()
        d.start()
        repeat(4) { d.step(gaps=2) }
        assertFalse(d.enabled)
        assertTrue(d.log.any { "keep=false" in it })
    }

    @Test fun expiredMeasurementsAndTimersCannotAffectNextHalf() {
        val d = Driver()
        d.start()
        val old = d.token
        d.engine.playing(0)
        assertFalse(d.enabled)
        d.token = d.engine.playing(777)
        repeat(8) { d.step(gen=old) }
        assertEquals(1,d.calls)
        d.start()
        d.timers.first().invoke()
        assertTrue(d.enabled)
        d.engine.close()
        assertEquals(2,d.restores)
        repeat(8) { d.step() }
        assertEquals(2,d.calls)
    }

    @Test fun controlBeforePlayableInputDoesNotSpendAnAttempt() {
        val d = Driver()
        d.unavailable = true
        repeat(7) { d.step(ready = false) }
        assertEquals(0,d.reads)
        assertEquals(BatchOutcome.CHECKING,d.engine.outcome)
        d.unavailable = false
        d.start()
        assertEquals(BatchOutcome.TESTING,d.engine.outcome)
        repeat(4) { d.step() }
        assertEquals(BatchOutcome.KEPT,d.engine.outcome)
        d.engine.close()
        assertEquals(BatchOutcome.RESTORED,d.engine.outcome)
    }

    @Test fun onlySafeTerminalStartupRejectionOpensTheBackupPath() {
        for (failure in listOf("first_job_pending","task_read","pool_layout","image_check","foreign_limit","pool_changed","unknown")) {
            val d = Driver()
            d.problem = failure
            d.unavailable = true
            repeat(9) { d.step() }
            val safe = failure in setOf("first_job_pending","task_read","pool_layout","image_check")
            val expected = if (safe) BatchOutcome.SKIPPED else BatchOutcome.BLOCKED
            assertEquals(expected,d.engine.outcome)
            d.unavailable = false
            d.engine.playing(0)
            d.token = d.engine.playing(777)
            repeat(15) { d.step() }
            d.engine.close()
            assertEquals(0,d.calls)
            assertEquals(expected,d.engine.outcome)
        }
    }

    @Test fun attemptedChangeOrLostIdentityNeverOpensTheBackupPath() {
        val d = Driver()
        d.failStart = true
        repeat(8) { d.step() }
        assertEquals(BatchOutcome.BLOCKED,d.engine.outcome)
        assertEquals(1,d.restores)
        val lost = Driver()
        lost.step()
        lost.unavailable = true
        repeat(5) { lost.step() }
        assertEquals(BatchOutcome.BLOCKED,lost.engine.outcome)
        val regressed = Driver()
        regressed.start()
        regressed.step(late=30)
        assertEquals(BatchOutcome.RESTORED,regressed.engine.outcome)
        regressed.engine.close()
        assertEquals(BatchOutcome.RESTORED,regressed.engine.outcome)
    }

    @Test fun backupSummaryDistinguishesAvailableFromActuallyTested() {
        val skip = BatchOutcome.SKIPPED
        assertTrue("No backup" in skip.summary(false,false))
        assertTrue("available" in skip.summary(true,true))
        assertFalse("ran" in skip.summary(true,true))
        assertTrue("balancing test ran" in skip.summary(true,true,triedBalance=true))
        assertTrue("media test ran" in skip.summary(true,true,triedMedia=true))
        assertTrue("ran separately" in skip.summary(true,true,true,true))
        assertEquals("One worker is unavailable. Optional changes paused for safety.",
            BatchOutcome.BLOCKED.summary(true,true))
    }
}
