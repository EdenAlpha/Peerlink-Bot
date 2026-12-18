package com.peerlink.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiTrafficWindowTest {
    private val window = WifiTrafficWindow()

    @Test fun ignoreTotalsFromBeforeVerification() {
        assertFalse(window.read(100, 45_000, 40_000).strong)
        assertFalse(window.read(1100, 45_001, 40_001).strong)
        assertFalse(window.read(2100, 45_002, 40_002).strong)
    }

    @Test fun requireTwoConsecutiveBidirectionalIntervals() {
        window.read(0, 0, 0)
        assertFalse(window.read(1000, 0, 0).strong)
        assertFalse(window.read(2000, 80, 80).strong)
        assertTrue(window.read(3000, 90, 90).strong)
        assertFalse(window.read(4000, 100, 90).strong)
        assertFalse(window.read(5000, 120, 120).strong)
    }

    @Test fun oneWayTrafficCannotArmMatchControls() {
        repeat(10) { assertFalse(window.read(it * 1000L, it * 30L, 0).strong) }
    }

    @Test fun useElapsedTimeEvenIfPollingSlips() {
        window.read(0, 0, 0)
        window.read(1400, 9, 10)
        assertFalse(window.read(3000, 20, 20).strong)
        assertEquals(WifiTrafficWindow.Reading(8, 9, true), window.read(4400, 33, 37))
    }

    @Test fun resetsAfterPauseAndCounterRollback() {
        window.read(0, 0, 0)
        window.read(1000, 30, 30)
        assertTrue(window.read(2000, 60, 60).strong)
        assertFalse(window.read(6600, 400, 400).strong)
        assertFalse(window.read(7600, 430, 430).strong)
        assertFalse(window.read(8600, 460, 8).strong)
        assertFalse(window.read(9600, 490, 38).strong)
        assertTrue(window.read(10600, 520, 68).strong)
    }

    @Test fun treatInvalidCountersAndClockChangesAsNewBaselines() {
        window.read(1000, 0, 0)
        assertFalse(window.read(1000, 90, 90).strong)
        assertFalse(window.read(999, 180, 180).strong)
        assertFalse(window.read(2000, -1, -1).strong)
        assertFalse(window.read(3100, 90, 90).strong)
        assertFalse(window.read(4200, 110, 110).strong)
        assertTrue(window.read(5300, 150, 150).strong)
    }
}
