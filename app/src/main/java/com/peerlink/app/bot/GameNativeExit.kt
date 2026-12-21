package com.peerlink.app.bot

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/** A dumpsys exit identifies the victim. Android's crash logger has a different PID. */
internal data class GameNativeExit(val pid: Int, val time: LocalDateTime) {
    fun excerptCommand(script: String): String {
        // Both Android reports print local wall time. Real tombstones can take time to write.
        val first = time.minusMinutes(2).format(seconds)
        val last = time.plusMinutes(2).format(seconds)
        return "set -- $pid '$first' '$last'\n$script"
    }

    companion object {
        private val seconds = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss", Locale.ROOT)
        private val entry = Regex("""(?m)^\s*ApplicationExitInfo #\d+:""")
        private val gameCrash = Regex("""\bprocess=jp\.konami\.pesam\s+reason=5\b""")
        private val identity = Regex("""\btimestamp=(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}(?:\.\d{1,9})?)\s+pid=(\d+)\b""")

        fun latest(history: String): GameNativeExit? = entry.split(history).asSequence().drop(1)
            .filter { gameCrash.containsMatchIn(it) }
            .mapNotNull { record ->
                val match = identity.find(record) ?: return@mapNotNull null
                val pid = match.groupValues[2].toIntOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
                try {
                    GameNativeExit(pid, LocalDateTime.parse(match.groupValues[1].replace(' ', 'T')))
                } catch (_: DateTimeParseException) {
                    null
                }
            }.maxByOrNull { it.time }
    }
}
