package com.peerlink.app.service

import org.junit.Assert.*
import org.junit.Test

class MatchScreenProbeTest {
    private fun minute(n: Int, slow: Boolean = false) = MatchScreenProbe.Sample(n, false, slow)
    private val blank = MatchScreenProbe.Sample(null, false)
    private val board = MatchScreenProbe.Sample(null, true)

    @Test fun regulationStoppageAndExtraTimeUseClockOnlyForCadence() {
        val s = MatchScanSchedule()
        assertEquals(2_000L, s.observe(0, minute(79)).intervalMs)
        assertEquals(1_000L, s.observe(2_000, minute(80)).intervalMs)
        for (i in 81..87) assertFalse(s.observe((i-78)*1_000L, minute(i)).readBoard)
        for (i in 88..94) {
            val plan = s.observe((i-78)*1_000L, minute(i))
            assertEquals(300L, plan.intervalMs)
            assertFalse(plan.readBoard)
        }
        val end = s.observe(16_300, blank)
        assertTrue(end.readBoard)
        assertEquals(300L, end.intervalMs)
        assertTrue(s.observe(16_600, board).readBoard)
        assertTrue(s.observe(16_900, board, recheck = true).readBoard)
        s.observe(30_000, minute(105))
        assertEquals(2_000L, s.observe(31_000, minute(105)).intervalMs)
        s.observe(70_000, minute(118))
        assertEquals(300L, s.observe(71_000, minute(118)).intervalMs)
    }

    @Test fun missingClockAndHalfTimeDoNotCauseUnlimitedFullFramePolling() {
        val s = MatchScanSchedule()
        s.observe(0, minute(45))
        assertTrue(s.observe(2_000, blank).readBoard)
        assertFalse(s.observe(3_000, blank).readBoard)
        assertEquals(300L, s.observe(4_000, board).intervalMs)
        for (at in 4_300L..6_700L step 300L) s.observe(at, board)
        assertFalse(s.observe(7_000, board).readBoard)
        assertTrue(s.observe(7_300, board, true).readBoard)
        assertFalse(s.observe(8_000, minute(45)).readBoard)
        assertEquals(2_000L, s.observe(10_000, minute(46)).intervalMs)
    }

    @Test fun aBadMinuteOrUnavailableCaptureNeverForcesAResult() {
        val s = MatchScanSchedule()
        s.observe(0, minute(31))
        assertEquals(1_000L, s.observe(2_000, minute(90)).intervalMs)
        assertEquals(31, s.minute)
        assertEquals(2_000L, s.observe(3_000, minute(32)).intervalMs)
        assertFalse(s.observe(5_000, null, true).readBoard)
        assertEquals(1_000L, s.observe(6_000, minute(89, true)).intervalMs)
        assertEquals(1_000L, s.observe(7_000, minute(89, true)).intervalMs)
        assertFalse(s.observe(8_000, null).readBoard)
        assertTrue(s.observe(9_000, board).readBoard)
        assertNull(MatchScanSchedule().minute)
    }

    @Test fun visiblePlayNeedsFreshConsecutiveReadsAndForgetsRoomChanges() {
        val gate = VisibleKickoff()
        gate.observe(1, 1_000)
        assertFalse(gate.seen(1_100))
        gate.observe(2, 2_000)
        assertTrue(gate.seen(2_010))
        gate.observe(null, 2_500)
        assertFalse(gate.seen(2_510))
        gate.observe(90, 3_000)
        gate.observe(4, 4_000)
        assertFalse(gate.seen(4_100))
        gate.observe(5, 5_000)
        assertFalse(gate.seen(9_000))
    }

    // Hand-drawn monochrome digits, independent of the contrast bank.
    private val glyphs = mapOf(
        '0' to "3c7e66666666667e3c", '1' to "387838181818181818",
        '4' to "1c3c6c6cccfeff0c0c", '5' to "7e7e607c7e06067e7c",
        '8' to "3c7ee7663c66e77e3c", '9' to "3c7ee7c37e3e0c1c38"
    )
    private fun clock(text: String, scale: Int, left: Int, top: Int, colon: Boolean = true): MatchScreenProbe.Sample {
        val width = 640*scale + 2*left
        val height = 120*scale + top
        val pixels = IntArray(width*height) { 0xff000060.toInt() }
        fun paint(x: Int, y: Int, value: Int) {
            for (v in 0 until scale) for (u in 0 until scale) {
                pixels[(top+y*scale+v)*width+left+x*scale+u] = value
            }
        }
        for (x in 0..39) for (y in 9..28) {
            paint(58+x, y, 0xffffef00.toInt())
            paint(140+x, y, 0xffffef00.toInt())
        }
        for ((i,c) in text.withIndex()) {
            val mask = glyphs.getValue(c)
            for (j in 0..8) {
                val bits = mask.substring(j*2,j*2+2).toInt(16)
                for (k in 0..7) if (bits and (128 shr k) != 0) {
                    paint(intArrayOf(142,150,162,170)[i]+k, 13+j, 0xff000040.toInt())
                }
            }
        }
        if (colon) for (u in 159..160) for (v in intArrayOf(15,16,20,21)) paint(u,v,0xff000040.toInt())
        return MatchScreenProbe.read(pixels,width,height)
    }

    @Test fun readSyntheticLateClocksAtDifferentSizesAndInsets() {
        for (s in 1..3) for (text in listOf("8000","8851","9010","9100")) {
            assertEquals("scale=$s clock=$text", text.take(2).toInt(), clock(text,s,s*24,15*s).minute)
        }
        assertNull(clock("9010",2,60,40,false).minute)
        assertNull(clock("9081",1,0,0).minute)
        assertNull(MatchScreenProbe.read(IntArray(360*80),360,80).minute)
        assertNull(MatchScreenProbe.read(IntArray(1),Int.MAX_VALUE,80).minute)
    }
}
