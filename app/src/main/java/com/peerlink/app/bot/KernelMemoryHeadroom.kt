package com.peerlink.app.bot

import java.io.File

internal data class KernelMemoryHeadroom(val availableKiB: Long, val swapFreeKiB: Long?) {
    fun belowReserve(reserveKiB: Long): Boolean = reserveKiB > 0 && availableKiB <= reserveKiB

    companion object {
        fun read(): KernelMemoryHeadroom? = runCatching {
            File("/proc/meminfo").useLines { parse(it) }
        }.getOrNull()

        internal fun parse(lines: Sequence<String>): KernelMemoryHeadroom? {
            var available: Long? = null
            var swapFree: Long? = null
            for (line in lines) {
                if (line.startsWith("MemAvailable:")) available = valueKiB(line)
                if (line.startsWith("SwapFree:")) swapFree = valueKiB(line)
                if (available != null && swapFree != null) break
            }
            return available?.let { KernelMemoryHeadroom(it, swapFree) }
        }

        private fun valueKiB(line: String): Long? =
            line.substringAfter(':').trimStart().takeWhile(Char::isDigit).toLongOrNull()
    }
}
