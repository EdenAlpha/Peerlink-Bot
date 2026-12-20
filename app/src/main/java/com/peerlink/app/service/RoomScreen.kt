package com.peerlink.app.service

import com.peerlink.app.service.MatchControlChannel.Side
import kotlin.math.roundToInt

/**
 * Visual evidence from the standard 1 vs 1 room. Only a single marked
 * player row can be used. The modal belongs to the player who pressed
 * To Match. The unblocked room on the other phone shows the same row.
 */
internal object RoomScreen {
    enum class Kind { ENTER, LOBBY, WAITING }
    data class Crop(val x: Int, val y: Int, val width: Int, val height: Int)
    data class View(val kind: Kind, val readyRow: Side? = null, val number: Crop? = null)
    data class Reading(val view: View, val code: String? = null)

    private val roomNumber = Regex("""(?<![0-9])([0-9]{4})\s*[-‐‑–—−]\s*([0-9]{4})(?![0-9])""")
    fun parseNumber(text: String): String? {
        val found = roomNumber.findAll(text).map { it.groupValues[1] + it.groupValues[2] }.singleOrNull()
        return found?.takeUnless { it == "00000000" }
    }

    // Input is a small landscape preview. Ignore paired black matte bars.
    fun inspect(rgb: IntArray, width: Int, height: Int): View? {
        if (height !in 175..600 || width !in height..(height * 4) || rgb.size != width * height) return null
        fun bright(p: Int) = (p shr 16 and 255) + (p shr 8 and 255) + (p and 255) > 110
        fun row(y: Int) = (0 until width step 4).count { bright(rgb[y * width + it]) } > width / 140
        fun col(x: Int) = (0 until height step 3).count { bright(rgb[it * width + x]) } > height / 95
        val v = (0 until height / 4).firstOrNull { row(it) || row(height - it - 1) } ?: return null
        val u = (0 until width / 4).firstOrNull { col(it) || col(width - it - 1) } ?: return null
        val dy = if (v * 25 > height) v else 0
        val dx = if (u * 22 > width) u else 0
        val h = height - 2 * dy
        val w = width - 2 * dx
        if (w.toFloat() / h !in 1.55f..2.55f) return null
        fun x(a: Double) = dx + (a * w).roundToInt()
        fun y(a: Double) = dy + (a * h).roundToInt()
        fun box(l: Double, t: Double, r: Double, b: Double) =
            Crop(x(l), y(t), x(r) - x(l), y(b) - y(t))
        fun fraction(c: Crop, accept: (Int, Int, Int) -> Boolean): Double {
            if (c.x < 0 || c.y < 0 || c.x + c.width > width || c.y + c.height > height) return 0.0
            var hits = 0
            for (j in c.y until c.y + c.height) for (i in c.x until c.x + c.width) {
                val p = rgb[j * width + i]
                if (accept(p shr 16 and 255, p shr 8 and 255, p and 255)) hits++
            }
            return hits.toDouble() / (c.width * c.height).coerceAtLeast(1)
        }
        val white = { r: Int, g: Int, b: Int -> r >= 218 && g >= 218 && b >= 218 }
        val paleBlue = { r: Int, g: Int, b: Int -> r in 161..220 && g > r + 7 && b >= g + 7 && b >= 220 }
        val blue = { r: Int, g: Int, b: Int -> r < 80 && g >= 90 && b > 180 && b > g + 20 }
        val green = { r: Int, g: Int, b: Int -> g > 54 && 10 * r < 7 * g && 10 * b < 8 * g }
        val yellow = { r: Int, g: Int, b: Int -> r > 145 && g > 145 && b < 110 }
        // Require the full-height search sheet, the Enter button and the
        // number and capacity fields. Reject the keyboard and main menu.
        val k = h.toDouble() / w
        if (fraction(box(.39,.025,.61,.085),white) > .60 &&
            fraction(box(.36,.84,.64,.92),paleBlue) > .60 &&
            fraction(box(.37,.71,.63,.78),white) > .9 &&
            fraction(box(.36,.40,.64,.51),white) > .85) {
            val digits = box(.5 + .43*k,.407,.5 + .713*k,.503)
            val cap = box(.5 + .59*k,.526,.5 + .70*k,.61)
            val grey = { r: Int, g: Int, b: Int -> r in 76..193 && g in 76..193 && b in 76..207 }
            if (fraction(cap,grey) in .01..0.45 && fraction(digits,grey) in .01..0.35)
                return View(Kind.ENTER, number = digits)
        }
        val modal = fraction(box(.32,.20,.68,.585), white) > .79 &&
            fraction(box(.35,.67,.65,.75),paleBlue) > .61 &&
            fraction(box(.035,.15,.17,.25),white) < .05 &&
            fraction(box(.81,.91,.955,.96),blue) < .05
        val normal = !modal && fraction(box(.045,.14,.185,.26),white) > .53 &&
            fraction(box(.045,.4,.185,.53),white) > .53 &&
            fraction(box(.045,.67,.185,.79),white) > .53 &&
            fraction(box(.34,.135,.59,.26),yellow) > .016 &&
            fraction(box(.805,.91,.955,.96),blue) > .27
        if (!modal && !normal) return null
        val badge = box(.80,.002,.984,.074)
        val hasBadge = fraction(badge,white) > .14 && fraction(badge,green) > .004
        fun marked(top: Double) = fraction(box(.812,top,.976,top + .105),green) > .018
        val top = marked(.351)
        val bottom = marked(.549)
        val ready = if (!hasBadge || top == bottom) null else if (top) Side.HOME else Side.AWAY
        if (modal) return ready?.let { View(Kind.WAITING, it) }
        return View(Kind.LOBBY, ready, box(.33,.208,.68,.271))
    }
}
