package com.peerlink.app.bot

import org.junit.Assert.assertEquals
import org.junit.Test

class MatchPowerTest {
    @Test fun batteryAndPowerSavingAreIndependent() {
        assertEquals("batteryPct=5 charging=false powerSave=false", MatchPower.fields(5, false, false))
        assertEquals("batteryPct=1 charging=true powerSave=true", MatchPower.fields(1, true, true))
        assertEquals("batteryPct=0 charging=false powerSave=unknown", MatchPower.fields(0, false, null))
    }

    @Test fun aHotPhoneGetsCoolingAdviceBeforeAnyPowerSavingAdvice() {
        assertEquals(null, MatchPower.advice(null, null))
        assertEquals(null, MatchPower.advice(2, false))
        assertEquals(true, MatchPower.advice(null, true)?.contains("Power saving"))
        assertEquals(true, MatchPower.advice(3, true)?.contains("cool"))
        assertEquals(true, MatchPower.advice(4, true)?.contains("very hot"))
        assertEquals(true, MatchPower.advice(5, false)?.contains("very hot"))
    }

    @Test fun unavailableReadingsStayUnknown() {
        for (level in listOf(null, Int.MIN_VALUE, -1, 101)) {
            assertEquals("batteryPct=unknown charging=unknown powerSave=unknown", MatchPower.fields(level, null, null))
        }
    }
}
