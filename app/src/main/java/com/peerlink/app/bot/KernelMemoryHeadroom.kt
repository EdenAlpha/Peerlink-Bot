package com.peerlink.app.bot

import java.io.File

internal data class KernelMemoryHeadroom(val availableKiB: Long, val swapFreeKiB: Long?, val swapTotalKiB: Long?) {
    fun reuseBlockReason(reserveKiB: Long): String? {
        if (reserveKiB <= 0) return null
        if (availableKiB <= reserveKiB) return "kernel_memory_pressure"
        // With little RAM above Android's reserve, avoid retaining freed native
        // pages if at most 1% of configured swap remains. A swapless device
        // or a healthy RAM margin still uses the normal allocator policy.
        if (availableKiB - reserveKiB <= reserveKiB && swapTotalKiB != null && swapTotalKiB > 0 &&
            swapFreeKiB != null && swapFreeKiB <= swapTotalKiB / 100) return "near_full_swap"
        return null
    }

    fun diagnostic(reserveKiB: Long) =
        "availableKiB=$availableKiB reserveKiB=$reserveKiB swapFreeKiB=$swapFreeKiB swapTotalKiB=$swapTotalKiB"

    companion object {
        fun read(): KernelMemoryHeadroom? = runCatching {
            File("/proc/meminfo").useLines { parse(it) }
        }.getOrNull()

        internal fun parse(lines: Sequence<String>): KernelMemoryHeadroom? {
            var available: Long? = null
            var swapFree: Long? = null
            var swapTotal: Long? = null
            for (line in lines) {
                if (line.startsWith("MemAvailable:")) available = valueKiB(line)
                if (line.startsWith("SwapFree:")) swapFree = valueKiB(line)
                if (line.startsWith("SwapTotal:")) swapTotal = valueKiB(line)
                if (available != null && swapFree != null && swapTotal != null) break
            }
            return available?.let { KernelMemoryHeadroom(it, swapFree, swapTotal) }
        }

        private fun valueKiB(line: String): Long? =
            line.substringAfter(':').trimStart().takeWhile(Char::isDigit).toLongOrNull()
    }
}
