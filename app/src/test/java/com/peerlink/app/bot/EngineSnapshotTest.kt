package com.peerlink.app.bot

import org.junit.Assert.*
import org.junit.Test

class EngineSnapshotTest {
    private fun state() = LongArray(30).apply {
        this[2] = 4; this[3] = 4; this[4] = 4
        this[5] = 5; this[6] = 1
        this[8] = 17; this[9] = 54; this[10] = 22
        this[11] = 1; this[16] = 1; this[17] = 1
        this[29] = 1
    }
    @Test fun setupTimerOnlyRunsOnConfirmedConnectedPreMatchSnapshots() {
        val setup = state().copyOf(35).also { it[8] = 0; it[29] = 0 }
        fun ready(v: LongArray) = EngineSnapshot(v).waitingForSetup(false, false)
        assertTrue(ready(setup))
        assertFalse(ready(setup.copyOf(31)))
        assertFalse(EngineSnapshot(setup).waitingForSetup(true, false))
        assertFalse(EngineSnapshot(setup).waitingForSetup(false, true))
        for ((field, value) in listOf(2 to 0L, 3 to 0L, 4 to 0L, 5 to 0L, 6 to 0L, 7 to 1L,
            8 to 17L, 8 to 20L, 8 to 21L, 29 to 1L, 30 to 1L, 30 to -1L, 34 to 1L)) {
            assertFalse("field $field set to $value", ready(setup.copyOf().also { it[field] = value }))
        }
    }

    @Test fun connectionAndTeamsAloneDoNotAuthorizeGameplayInputs() {
        val values = state().apply { this[8] = 0; this[9] = 0; this[10] = 0; this[11] = 0 }
        val snapshot = EngineSnapshot(values)
        assertTrue(snapshot.connected)
        assertTrue(snapshot.metadataReady)
        assertFalse(snapshot.canTestPass)
    }
    @Test fun bothOriginalDataChannelsAndEnabledPresentControllerSettingsAreRequired() {
        assertTrue(EngineSnapshot(state()).canTestPass)
        for (field in listOf(3, 4, 16, 17)) {
            assertFalse(EngineSnapshot(state().apply { this[field] = 0 }).canTestPass)
        }
    }
    @Test fun absentOptionalSettingsDoNotDisableAnActiveOriginalController() {
        // Recorded Android/QEMU match: source is enabled, optional settings absent.
        val values = state().apply { this[17] = -1 }
        assertTrue(EngineSnapshot(values).canTestPass)
        for (field in listOf(2, 3, 4, 8, 9, 10, 11, 16)) {
            assertFalse(EngineSnapshot(values.copyOf().apply { this[field] = 0 }).canTestPass)
        }
        assertFalse(EngineSnapshot(values.copyOf().apply { this[17] = -2 }).canTestPass)
    }
    @Test fun offPitchTransitionSentinelsDoNotBecomeLivePlay() {
        val snapshot = EngineSnapshot(state().apply { this[11] = 0; this[14] = 100000 })
        assertTrue(snapshot.matchConstructed)
        assertFalse(snapshot.canTestPass)
    }
    @Test fun gameThreadRetainsItsBudgetDuringRecordedTransitionsAndReleasesItAtEnd() {
        val fields = state().copyOf(35)
        for (outer in listOf(17L, 20L, 17L, 21L)) {
            fields[8] = outer
            assertTrue(EngineSnapshot(fields).needsMatchCpu(true, false))
        }
        assertFalse(EngineSnapshot(fields).needsMatchCpu(false, false))
        assertFalse(EngineSnapshot(fields).needsMatchCpu(true, true))
        fields[2] = 0
        assertFalse(EngineSnapshot(fields).needsMatchCpu(true, false))
        fields[2] = 4
        fields[34] = 1
        assertFalse(EngineSnapshot(fields).needsMatchCpu(true, false))
    }
    @Test fun simulationKeepsItsSchedulingPriorityAcrossTheRecordedRestart() {
        val fields = state().copyOf(35)
        // On the phone the engine stayed connected through frames 2140 and 2151.
        for ((outer, core) in listOf(17L to 54L, 20L to 54L, 17L to 108L, 17L to 54L)) {
            fields[8] = outer
            fields[9] = core
            assertTrue(EngineSnapshot(fields).needsMatchCpu(played = true, terminal = false))
        }
        fields[9] = 108
        assertFalse(EngineSnapshot(fields).needsMatchCpu(played = false, terminal = false))
        assertFalse(EngineSnapshot(fields).needsMatchCpu(played = true, terminal = true))
    }
    @Test fun performanceHintsFollowLivePlayThroughRestartAndHalftime() {
        val fields = state().copyOf(35)
        fields[30] = 120
        assertTrue(EngineSnapshot(fields).needsMatchHints(played = false, terminal = false))
        fields[30] = 0
        assertFalse(EngineSnapshot(fields).needsMatchHints(played = false, terminal = false))
        for ((outer, core) in listOf(20L to 54L, 17L to 108L, 21L to 54L, 17L to 54L)) {
            fields[8] = outer
            fields[9] = core
            assertTrue(EngineSnapshot(fields).needsMatchHints(played = true, terminal = false))
        }
        assertFalse(EngineSnapshot(fields).needsMatchHints(played = true, terminal = true))
        fields[2] = 0
        assertFalse(EngineSnapshot(fields).needsMatchHints(played = true, terminal = false))
    }
    @Test fun recordedLoadedPitchStillWaitingAtFrameZeroCannotAuthorizePass() {
        // Physical 5.0.23: outer17/core54, 22 players, ball at centre and
        // controllers enabled, but commandFrame0/missingMask2/tickGate0.
        val snapshot = EngineSnapshot(state().apply { this[29] = 0 })
        assertTrue(snapshot.matchConstructed)
        assertTrue(snapshot.ballOnPitch)
        assertFalse(snapshot.canTestPass)
        assertEquals("Waiting for the match to be ready", snapshot.status())
    }
    @Test fun aTransientInputWaitAfterKickoffKeepsTheGameplayStatus() {
        val snapshot = EngineSnapshot(state().apply { this[29] = 0 })
        assertFalse(snapshot.canTestPass)
        assertEquals("Match in progress", snapshot.status(afterKickoff = true))
    }
    @Test fun missingReadinessFromAnOlderOrIncompleteSnapshotCannotAuthorizePass() {
        assertFalse(EngineSnapshot(state().copyOf(29)).canTestPass)
    }
    @Test fun aConnectedHalftimeDoesNotAuthorizePassOrLookLikeMatchClosure() {
        val values = state().apply { this[8] = 21; this[29] = 0 }
        val snapshot = EngineSnapshot(values)
        assertFalse(snapshot.canTestPass)
        assertEquals("Match paused — waiting for play to resume", snapshot.status(afterKickoff = true))
    }
    @Test fun continueIsAvailableOnlyAtAConfirmedHalftimeMenu() {
        val halftime = state().copyOf(33).apply { this[8] = 21 }
        for (menu in 0L..6L) {
            halftime[32] = menu
            val snapshot = EngineSnapshot(halftime)
            assertEquals(menu == 3L || menu == 5L, snapshot.halftimeCanConfirm)
            assertFalse(snapshot.canTestPass)
        }
        halftime[32] = 5
        assertFalse(EngineSnapshot(halftime.copyOf(32)).halftimeCanConfirm)
        assertFalse(EngineSnapshot(halftime.copyOf().apply { this[8] = 17 }).halftimeCanConfirm)
        assertFalse(EngineSnapshot(halftime.copyOf().apply { this[2] = 0 }).halftimeCanConfirm)
    }

    @Test fun resultAndFailureOverrideStaleReadyFlags() {
        for (index in listOf(34, 7)) {
            val end = EngineSnapshot(state().copyOf(35).apply { this[index] = 1 })
            assertNotNull(end.roundEnd)
            assertFalse(end.canEnterGameplay)
            assertFalse(end.canControlMatch)
            assertFalse(end.canTestPass)
            assertNotEquals("Match in progress", end.status(afterKickoff = true))
            val menu = EngineSnapshot(end.values.copyOf().apply { this[8] = 21; this[32] = 5 })
            assertFalse(menu.halftimeCanConfirm)
        }
    }

    @Test fun aStaleReadyBitCannotStartGameplayWithoutBothChannelsAndAnActiveMatch() {
        val playing = state().copyOf(35)
        assertTrue(EngineSnapshot(playing).canEnterGameplay)
        for (index in listOf(2, 3, 4, 8, 9, 10, 29)) {
            val waiting = playing.copyOf().also { it[index] = 0 }
            assertFalse("missing field $index", EngineSnapshot(waiting).canEnterGameplay)
        }
        assertFalse(EngineSnapshot(playing.copyOf(29)).canEnterGameplay)
    }

    @Test fun invalidSpeedDoesNotCountAsAStationaryBall() {
        val values = state().apply { this[15] = -1 }
        for (size in 12..15) assertFalse(EngineSnapshot(values.copyOf(size)).ballStationaryAtCentre)
        assertFalse(EngineSnapshot(values).ballStationaryAtCentre)
        values[15] = 0
        assertTrue(EngineSnapshot(values).ballStationaryAtCentre)
    }
}
