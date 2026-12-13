package com.peerlink.app.bot

import org.junit.Assert.*
import org.junit.Test

class MatchMediaTest {
    @Test fun preflightDistinguishesAnUnboundRoomFromAnIncompleteOrReadyBackend() {
        val messages=mutableListOf<String>()
        fun ready(mask:Int,timing:Boolean=true)=MatchMedia.preflight(mask,timing,messages::add)
        assertFalse(ready(-1))
        assertTrue(messages.last().endsWith("room_not_bound"))
        assertFalse(ready(9 or (3 shl 8)))
        assertTrue(messages.last().endsWith("missing_symbols"))
        assertFalse(ready(10 or (4 shl 8),false))
        assertTrue(messages.last().endsWith("timing_unavailable"))
        assertTrue(ready(10))
        assertTrue(ready(4 shl 8))
        assertTrue(ready(10 or (4 shl 8)))
        assertTrue(messages.last().endsWith("audio=10/10 video=4/4 result=ready"))
    }
    @Test fun pressureBeforeFirstComparisonCancelsAllOptionalChanges() {
        val r = Room()
        repeat(4) { r.next() }
        r.trial.onDeadlinePressure()
        repeat(24) { r.next() }
        assertTrue(r.trial.releasedForWorkers())
        assertEquals(0, r.changes)
        assertEquals(1, r.logs.count { "reason=deadline_pressure" in it })
    }

    @Test fun pressureDuringAnUnprovenTrialRestoresImmediately() {
        val r = Room()
        r.start()
        r.trial.onDeadlinePressure()
        assertFalse(r.active)
        assertTrue(r.trial.releasedForWorkers())
        r.fireTimer()
        assertFalse(r.active)
    }

    @Test fun pressureCannotStartWorkerTrialDuringFailedMediaRestore() {
        val r = Room()
        r.start()
        r.failRestore = true
        r.trial.onDeadlinePressure()
        assertFalse(r.trial.releasedForWorkers())
        r.failRestore = false
        repeat(2) { r.fireTimer() }
        assertTrue(r.trial.releasedForWorkers())
    }

    private class Room {
        var ms=0L
        var cpu=0L
        var frame=0L
        var active=false
        var changes=0
        var failRestore=false
        var response=7
        val logs=mutableListOf<String>()
        val timers=mutableListOf<Pair<Long,()->Unit>>()
        val trial=MatchMedia({ on ->
            if (on && !active) changes++
            if (!on && failRestore) -1 else {
                active=on
                if (on) response else 0
            }
        }, { ms }, { delay,f -> timers.add(ms+delay to f) }, logs::add)
        var token=trial.playing(81)
        fun next(cost:Long=2100, commands:Long=27, steps:Int=50, late:Int=8,
                 live:Boolean=true, age:Long=0, key:Long=token) {
            ms+=1000
            frame+=commands
            cpu+=cost
            trial.sample(key,81,ms-age,frame,cpu,"ticks=$steps overBudget=$late more=0",live)
        }
        fun start() {
            repeat(8) {next()}
            assertFalse(active)
            next()
            assertTrue(active)
        }
        fun fireTimer() {
            val (due,f)=timers.removeAt(0)
            ms=maxOf(due,ms)
            f()
        }
    }

    @Test fun unsuccessfulFirstPairRestoresBeforeWorkerTrialAndNeverRepeats() {
        val r = Room()
        r.start()
        assertFalse(r.trial.releasedForWorkers())
        repeat(8) { r.next(cost = 2240) }
        assertTrue(r.logs.any { "first_pair_no_gain" in it })
        assertTrue(r.trial.releasedForWorkers())
        repeat(30) { r.next() }
        assertFalse(r.active)
        assertEquals(1, r.changes)
    }

    @Test fun noWorkerTrialDuringComparisonOrAfterFailedRestore() {
        val r = Room()
        r.start()
        repeat(8) { r.next(cost = 1800) }
        assertFalse(r.active)
        assertFalse(r.trial.releasedForWorkers())
        repeat(8) { r.next() }
        r.failRestore = true
        repeat(8) { r.next(cost = 2150) }
        assertFalse(r.trial.releasedForWorkers())
        r.failRestore = false
        r.fireTimer()
        r.fireTimer()
        r.fireTimer()
        assertTrue(r.trial.releasedForWorkers())
    }

    @Test fun keepsOnlyRepeatedSavingsThenStopsWhenTheBenefitIsLost() {
        val r=Room()
        r.start()
        repeat(8){r.next(cost=1800)}
        assertFalse(r.active)
        repeat(8){r.next()}
        assertTrue(r.active)
        repeat(8){r.next(cost=1800)}
        assertTrue(r.logs.any { "comparison keep=true" in it })
        r.fireTimer()
        assertTrue(r.active)
        repeat(8){r.next()}
        assertTrue(r.logs.any { "reason=gain_lost" in it })
        assertFalse(r.active)
    }
    @Test fun oneGoodPeriodOrALowerUpdateRateIsInsufficient() {
        val scenarios=listOf<(Room)->Unit>(
            {it.next(cost=2080)}, {it.next(cost=1800,steps=45)},
            {it.next(cost=1800,commands=25)}, {it.next(cost=1800,late=12)},
            {it.next(cost=2100,commands=33,steps=60)})
        for (scenario in scenarios) {
            val r=Room()
            r.start()
            repeat(8){r.next(cost=1700)}
            repeat(8){r.next()}
            repeat(8){scenario(r)}
            assertTrue(r.logs.any { "comparison keep=false" in it })
            assertFalse(r.active)
            repeat(12){r.next()}
            assertEquals(2,r.changes)
        }
    }
    @Test fun CPURegressionOrSevereLateStepsBackOutBeforeTheWindowEnds() {
        for (bad in listOf<(Room)->Unit>({it.next(cost=2900)},{it.next(late=19)},{it.next(steps=39)})) {
            val r=Room()
            r.start()
            repeat(2){bad(r)}
            assertFalse(r.active)
            assertTrue(r.logs.any { "status=early_stop" in it })
        }
    }
    @Test fun timingSwingAllowsOneFreshComparisonAfterAStableBaselineOnly() {
        val r=Room()
        r.start()
        repeat(2) {r.next(cost=1800,late=19)}
        assertFalse(r.active)
        assertTrue(r.logs.any { "reason=timing_swing" in it })
        repeat(15) {r.next()}
        repeat(4) {r.next(steps=43)}
        repeat(4) {r.next()}
        assertFalse(r.active)
        repeat(4) {r.next()}
        assertTrue(r.active)
        repeat(2) {r.next(cost=1800,late=19)}
        repeat(45) {r.next()}
        assertFalse(r.active)
        assertEquals(2,r.changes)
    }
    @Test fun moreCPUOrSlowerCommandsRuleOutATimingRetry() {
        for (bad in listOf<(Room)->Unit>({it.next(cost=2600)},{it.next(commands=21)})) {
            val r=Room()
            r.start()
            repeat(2){bad(r)}
            repeat(45){r.next()}
            assertFalse(r.active)
            assertEquals(1,r.changes)
        }
    }
    @Test fun stopsIfNoActualMediaChangeCanBeVerified() {
        for (state in listOf(6, 6 or (2 shl 8))) {
            val r=Room()
            r.response=state
            r.start()
            repeat(8){r.next(cost=1500)}
            assertFalse(r.active)
            assertTrue(r.logs.any { "no_confirmed_change" in it })
        }
    }
    @Test fun playbackWithoutAWaveformIsRecognizedIndependentlyOfVideo() {
        val r=Room()
        r.response=2 or (1 shl 8) or (1 shl 16)
        r.start()
        repeat(24) {r.next(if (r.active) 1700 else 2100)}
        assertTrue(r.logs.any { "comparison keep=true" in it })
        r.trial.close()
        assertFalse(r.active)
    }
    @Test fun interruptionOrInvalidSampleAlwaysRequestsRestore() {
        for (pause in listOf<(Room)->Unit>({it.trial.playing(0)},{it.trial.playing(82)},
            {it.next(age=500)},{it.next(live=false)},{it.next(commands=0)},
            {it.next(commands=15)},{it.next(steps=0)},{it.next(cost=0)},
            {it.trial.close()},{it.fireTimer()})) {
            val r=Room()
            r.start()
            pause(r)
            assertFalse(r.active)
            assertTrue(r.logs.any { "status=restore" in it && "verified=true" in it })
        }
    }
    @Test fun sampleFromPreviousHalfCannotActivateTheNextHalf() {
        val r=Room()
        repeat(8){ r.next() }
        val old=r.token
        r.trial.playing(0)
        r.token=r.trial.playing(81)
        repeat(9){r.next(key=old)}
        assertFalse(r.active)
        r.start()
    }
    @Test fun noBackendAndPartialFailureAreSafe() {
        for (s in listOf(-1,0)) {
            val r=Room();r.response=s
            repeat(20){r.next()}
            assertFalse(r.active)
            assertEquals(1,r.changes)
        }
        val r=Room();r.start()
        r.failRestore=true
        r.trial.close()
        r.failRestore=false
        r.fireTimer() // stale active timer
        r.fireTimer()
        assertFalse(r.active)
        assertTrue(r.logs.any { "status=retry verified=true" in it })
    }

    @Test fun recordsAlreadySilentAndIndividuallyRestoredVoices() {
        val r = Room()
        r.response = 7 or (1 shl 3) or (2 shl 8)
        r.start()
        assertTrue(r.logs.any { "requested=2" in it && "alreadySilent=1" in it })
        r.response = 7 or (1 shl 3) or (1 shl 8) or (1 shl 16) or (1 shl 24)
        r.next()
        assertTrue(r.logs.any { "withoutVoice=1 requested=1" in it && "restoredStillMixing=1" in it })
        r.response = 7 or (2 shl 24)
        r.next()
        r.next()
        assertEquals(1, r.logs.count { "withoutVoice=0 requested=0" in it && "restoredStillMixing=2" in it })
        r.trial.close()
        assertFalse(r.active)
    }
}
