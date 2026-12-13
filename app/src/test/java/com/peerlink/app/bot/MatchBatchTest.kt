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
                 gen: Long=token, waitMs: Long=100, gaps: Int=0) {
            now += 1000
            frame += commands
            ticks += worker
            wait += waitMs*1_000_000
            cpu += used
            engine.sample(gen,777,now-delayed,frame,cpu,wait,"ticks=$steps overBudget=$late gapSamples=$steps startGapsOver1p5Budget=$gaps",live)
        }
        fun start() {
            repeat(4) { step(); assertFalse(enabled) }
            step()
            assertTrue(enabled)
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
}
