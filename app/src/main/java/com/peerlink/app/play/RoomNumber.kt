package com.peerlink.app.play

/** Validate the complete room number before displaying it or starting a match.
 * Keep it as text so that leading zeroes survive the trip to the clipboard.
 * A syntactically valid number on its own is never evidence of a live room.
 */
internal object RoomNumber {
    private val digits = Regex("[0-9]{8,9}")
    private val grouped = Regex("""([0-9]{4})[ \t]*[-‐‑–—−][ \t]*([0-9]{4})""")

    fun parse(raw: String): String? {
        val value = raw.trim()
        val number = if (digits.matches(value)) value else {
            val parts = grouped.matchEntire(value) ?: return null
            parts.groupValues[1] + parts.groupValues[2]
        }
        return number.takeUnless { it.all { digit -> digit == '0' } }
    }
}
