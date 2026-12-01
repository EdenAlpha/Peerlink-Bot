package com.peerlink.app.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BotThreadCpuTest {
    @Test fun parsesCpuAndStartTimeEvenWhenTheNameContainsClosingParentheses() {
        val stat = "123 (Worker ) A) R 1 2 3 4 5 6 7 8 9 10 37 19 11 12 13 14 15 16 12345 999"
        assertEquals(BotThreadCpu.ThreadCounter("Worker___A", 12345, 56), BotThreadCpu.parse(stat))
    }

    @Test fun skipsAnIncompleteRead() {
        assertNull(BotThreadCpu.parse("123 (Worker) R 1 2"))
    }
}
