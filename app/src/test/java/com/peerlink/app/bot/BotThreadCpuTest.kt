package com.peerlink.app.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class BotThreadCpuTest {
    @Test fun parsesCpuAndStartTimeEvenWhenTheNameContainsClosingParentheses() {
        val stat = "123 (Worker ) A) R 1 2 3 4 5 6 7 8 9 10 37 19 11 12 13 14 15 16 12345 999"
        assertEquals(BotThreadCpu.ThreadCounter("Worker___A", 12345, 56), BotThreadCpu.parse(stat))
    }

    @Test fun skipsAnIncompleteRead() {
        assertNull(BotThreadCpu.parse("123 (Worker) R 1 2"))
    }
    @Test fun samplerReusesStorageWithoutStaleFieldsAndRejectsTruncation() {
        val file = File.createTempFile("task-reader", ".stat")
        try {
            val r = TaskCounterReader()
            for (row in listOf("12345678 87654 90", "1 2 3", "123 (a\nb) S 1 2")) {
                file.writeText("$row\n")
                assertEquals(row, r.read(file))
            }
            file.writeText("1 2 ")
            assertNull(r.read(file))
            file.writeText("1".repeat(2048) + "\n")
            assertNull(r.read(file))
        } finally { file.delete() }
    }
    @Test fun readsTheRealKernelCounter() {
        val file = File("/proc/self/stat")
        org.junit.Assume.assumeTrue(file.canRead())
        val read = requireNotNull(TaskCounterReader().read(file))
        val parsed = requireNotNull(BotThreadCpu.parse(read))
        val fields = read.substringAfterLast(") ").split(' ')
        assertEquals(fields[11].toLong() + fields[12].toLong(), parsed.cpuTicks)
        assertEquals(fields[19].toLong(), parsed.startTicks)
    }
}
