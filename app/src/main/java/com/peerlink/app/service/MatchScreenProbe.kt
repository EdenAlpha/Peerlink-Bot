package com.peerlink.app.service

import kotlin.math.roundToInt

/**
 * Reads a small upper strip in Prime. The clock controls sampling ONLY.
 * Neither this gate nor a missing clock can verify a goal, side or result.
 */
internal object MatchScreenProbe {
    data class Sample(val minute: Int?, val possibleBoard: Boolean, val slow: Boolean = false)

    // Each row describes the contrast of one digit on an 8 x 9 grid. These
    // averages include the antialiasing in the small yellow match clock.
    private val digits = arrayOf(
        "016996000799996019912991398009923980099239800992199129910799997001799610", // 0
        "037992000599920002299200000992000009920000099200000992000009920000099200", // 1
        "049983003999991037409930000199200006980000699100069910004999883049999940", // 2
        "048983003999991014208930002799100049970000018930263079505999992005998400", // 3
        "002999000089990003959900099199004950990069889970699999900000990000009900", // 4
        "299999202998881029800000299862002999992000018950254079505999992005998300", // 5
        "001994000079700003991000089998302998899139800993399119921999999002799720", // 6
        "699999606998996069407950342199100005970000089400002990000069600000993000", // 7
        "038997102998998039801990189789500699993039813990498019902999998003899710", // 8
        "027997201999999039901992498009932997899103899970000299200008960000599100", // 9
    ).map { pattern -> IntArray(72) { pattern[it] - '0' } }

    private fun yellow(c: Int): Boolean {
        val r = c shr 16 and 255
        val g = c shr 8 and 255
        val b = c and 255
        return r > 140 && g > 140 && minOf(r, g) - b > 78
    }

    /** h is the height of the strip, not the display. Search for matching
     * score/clock panels so letterboxing or a cutout can move the banner. */
    fun read(pixels: IntArray, w: Int, h: Int): Sample {
        if (w !in 240..4096 || h !in 24..1024 || pixels.size != w * h) return Sample(null, false)
        val end = w / 2
        val minWidth = maxOf(23, w / 42)
        val maxWidth = minOf(144, w / 8)
        for (y in 0 until h - 12) {
            var x = 0
            while (x < end) {
                if (!yellow(pixels[y*w+x])) { x++; continue }
                val start = x
                while (x < end && yellow(pixels[y*w+x])) x++
                val size = x - start
                if (size !in minWidth..maxWidth || start < 2*size) continue
                // On scaled screens an antialiased edge often contains gaps.
                // Only reject a duplicate scanline if the entire preceding
                // run had the same width and was fully yellow.
                if (y > 0 && (start until x).all { yellow(pixels[(y-1)*w + it]) }) continue
                // The other yellow block is the score two panel widths to the left.
                val left = start - (size*2.05f).roundToInt()
                if (left < 0) continue
                val row = (y + size/12).coerceAtMost(h-1)*w
                if (!yellow(pixels[row+left+size/4]) || !yellow(pixels[row+left+3*size/4])) continue
                var bottom = y
                while (bottom < h && bottom-y <= size*2/3) {
                    val base = bottom*w + start
                    if (!yellow(pixels[base+size/40]) && !yellow(pixels[base+size-1-size/40])) break
                    bottom++
                }
                val height = bottom - y
                if (height * 100 !in size*41..size*61 || bottom >= h) continue
                val minute = decode(pixels, w, start, y, size, height)
                    ?: if (size >= 32 && start > 0 && size+start < w) {
                        // Recover a column lost to display scaling/colour subsampling.
                        decode(pixels, w, start-1, y, size+1, height)
                            ?: decode(pixels, w, start, y, size+1, height)
                    } else null
                if (minute != null) return Sample(minute, false)
            }
        }
        // Deliberately permissive. Only the full reader can certify the
        // banner and the statistics. Avoid full-frame transfers of the pitch.
        var hits = 0
        val need = maxOf(16, w*h/4_000)
        for (y in 0 until h step 2) for (x in w*35/100 until w*65/100 step 2) {
            if (yellow(pixels[y*w+x]) && ++hits >= need) return Sample(null, true)
        }
        return Sample(null, false)
    }

    private fun decode(p: IntArray, stride: Int, x: Int, y: Int, w: Int, h: Int): Int? {
        // Locate the two colon dots, then read fixed-pitch digits relative
        // to them. A single minute digit shifts the entire string by half a slot.
        val ink = IntArray(40*9)
        for (j in 0..8) for (i in 0..39) {
            val sx = x + (2*i+1)*w/80
            val sy = y + (2*j+9)*h/40
            ink[j*40+i] = ((235-(p[sy*stride+sx] shr 8 and 255)+11)/23).coerceIn(0,9)
        }
        fun digit(offset: Int, minutes: Boolean = true): Int {
            var best = Int.MAX_VALUE
            var second = Int.MAX_VALUE
            var value = -1
            for (n in digits.indices) {
                val template = digits[n]
                var cost = 0
                for (j in 0..8) for (i in 0..7) {
                    val delta = ink[j*40+offset+i] - template[j*8+i]
                    cost += delta*delta
                }
                if (cost < best) {
                    second = best
                    best = cost
                    value = n
                } else if (cost < second) second = cost
            }
            return if (best <= 680 && (!minutes || second-best >= 38)) value else -1
        }
        for (shift in intArrayOf(0,-1,1)) {
            for (center in intArrayOf(20,16)) {
                val c = center + shift
                fun dot(j: Int) = ink[j*40+c-1] + ink[j*40+c]
                if (dot(2)+dot(3) < 17 || dot(7)+dot(8) < 17 || dot(5) > 7 || dot(0) > 8) continue
                val ones = digit(c-10)
                if (ones < 0 || digit(c+2, false) !in 0..5 || digit(c+10, false) < 0) continue
                val tens = if (center == 16) 0 else digit(c-18)
                if (tens >= 0) return tens*10 + ones
            }
        }
        return null
    }
}

/** A new instance is created for each match. Use start-to-start intervals
 * and never try to catch up on missed reads. */
internal class MatchScanSchedule {
    var minute: Int? = null
        private set
    private var lateCandidate: Int? = null
    private var lastBoardProbe = -1L
    private var lastClock = -1L
    private var missingSince = -1L
    private var recentBoard = -1L
    private var headerSince = -1L

    data class Plan(val intervalMs: Long, val readBoard: Boolean)
    fun observe(now: Long, sample: MatchScreenProbe.Sample?, recheck: Boolean = false): Plan {
        if (sample == null) return Plan(1_000, false) // unavailable, portrait or another app
        val seen = sample.minute
        if (seen != null) {
            val last = minute
            // A single bad read must not start a long rapid polling cycle.
            if (last != null && seen in last..last+2 || last == null && seen < 80 ||
                lateCandidate?.let { seen in it..it+1 } == true) {
                minute = seen
                lateCandidate = null
            } else lateCandidate = seen
            lastClock = now
            missingSince = -1L
        } else if (missingSince < 0) missingSince = now
        val m = minute ?: -1
        val near = (m in 88..99 || m >= 118) && lastClock >= 0 && now-lastClock <= 90_000
        val approaching = m in 80..87 || m in 110..117 || lateCandidate != null
        if (sample.possibleBoard || recheck) {
            if (recentBoard < 0 || now-recentBoard > 2_500 || recheck) headerSince = now
            recentBoard = now
        } else if (seen != null) {
            headerSince = -1L
            recentBoard = -1L
        }
        // A pause or half-time board can stay visible for a minute. Only
        // verified final candidates deserve continuous high resolution.
        val staleHeader = headerSince >= 0 && now-headerSince >= 2_400
        val check = recentBoard >= 0 && now - recentBoard < 1_200 && !staleHeader
        val missing = seen == null
        // Also look after a disappearing clock even if a colour change
        // defeats the cheap header gate. Slow down during long pauses.
        val elapsed = if (lastBoardProbe < 0) Long.MAX_VALUE else now - lastBoardProbe
        val fallback = missing && elapsed >= when {
            near && now-missingSince < 5_000 -> 900L
            near -> 1_800L
            else -> 6_000L
        }
        val board = recheck || missing && (check || fallback)
        if (board) lastBoardProbe = now
        val period = when {
            sample.slow -> 1_000L
            near || check -> 300L
            approaching || missing -> 1_000L
            else -> 2_000L
        }
        return Plan(period, board)
    }
}
