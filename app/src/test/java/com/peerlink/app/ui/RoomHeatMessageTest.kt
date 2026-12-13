package com.peerlink.app.ui

import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomHeatMessageTest {
    @Test fun normalAndUnavailableReadingsStayQuiet() {
        for (status in listOf(null, -1, 0, 1, 2)) assertNull(roomHeatMessage(status))
    }

    @Test fun heatWarningChangesAtTheCriticalLevelAndClearsOnCooling() {
        assertTrue(roomHeatMessage(3)!!.contains("limiting performance"))
        for (status in 4..6) assertTrue(roomHeatMessage(status)!!.contains("Stop playing"))
        assertNull(roomHeatMessage(2))
    }
}
