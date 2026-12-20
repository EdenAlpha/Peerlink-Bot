package com.peerlink.app.service

/** Monotonic schedule. Poll only the in-memory timestamp while idle.
 * A recognized room keeps the fast cadence without a fixed expiry. */
internal class RoomWatch(startedAt: Long) {
    private var lastRead = -1L
    private var quickUntil = startedAt + 5_000L

    fun delayMs(now: Long, latestCue: Long): Long {
        if (latestCue in 0L..now) quickUntil = maxOf(quickUntil, latestCue + 16_000L)
        if (lastRead < 0L) return 0L
        val gap = if (now < quickUntil) 600L else 5_500L
        return (lastRead + gap - now).coerceIn(0L, 350L)
    }

    fun finished(now: Long, sawRoom: Boolean) {
        lastRead = now
        if (sawRoom) quickUntil = maxOf(quickUntil, now + 4_000L)
    }
}

/** A quiet link can mean many things. Probe only during unconfirmed setup,
 * then require repeated visual proof before discarding the current choice. */
internal class SetupReturn {
    private var quietSince = -1L
    private var lastSample = -1L
    private var firstSeen = -1L
    private var candidate: String? = null
    private var confirmed = false

    fun sample(now: Long, eligible: Boolean, outPps: Int, inPps: Int): Boolean {
        if (!eligible || maxOf(outPps, inPps) >= 9 || now - lastSample > 3_000L) {
            quietSince = -1L
            clearPictures()
        }
        lastSample = now
        if (!eligible || maxOf(outPps, inPps) >= 9) return false
        if (quietSince < 0L) quietSince = now
        return now - quietSince >= 4_000L
    }

    fun picture(reading: RoomScreen.Reading?, now: Long) {
        if (confirmed) return
        val code = reading?.code
        if (code == null || reading.view.kind == RoomScreen.Kind.WAITING) {
            clearPictures()
            return
        }
        val key = "${reading.view.kind}:$code"
        if (candidate != key || now - firstSeen !in 0L..5_000L) {
            candidate = key
            firstSeen = now
        } else if (now - firstSeen >= 350L) {
            confirmed = true
        }
    }

    fun verified() = confirmed

    private fun clearPictures() {
        candidate = null
        firstSeen = -1L
        confirmed = false
    }
}
