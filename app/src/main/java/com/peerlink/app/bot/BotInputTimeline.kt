package com.peerlink.app.bot

/** The control worker polls more frequently than a slow game advances. Never
 * treat a repeated frame as a second touch, even after a long stall. */
internal class BotInputTimeline {
    enum class Event { PLAY, WAIT, RELEASE, RESET }

    var frame = 0
        private set
    private var side = -1
    private var lastPoll = -1L
    private var advancedAt = -1L

    fun clear() {
        frame = 0
        side = -1
        lastPoll = -1L
        advancedAt = -1L
    }

    fun observe(sample: BotPlayState?, now: Long): Event {
        if (now < 0L || now < lastPoll) {
            clear()
            return Event.RESET
        }
        lastPoll = now
        // The opening pass can be sent before the first tactical sample.
        // Its stick must still time out if no sample ever arrives.
        if (frame == 0 && advancedAt < 0L) advancedAt = now
        if (sample == null || sample.frame <= 0 || sample.side !in 0..1) return gap(now)
        val discontinuity = sample.frame < frame || (side >= 0 && sample.side != side)
        // A change to free-kick control must release a held input even when
        // the engine has not advanced the tactical frame yet.
        if (discontinuity || sample.defendingFreeKick) {
            frame = sample.frame
            side = sample.side
            advancedAt = -1L
            return Event.RESET
        }
        if (sample.frame == frame) return gap(now)
        frame = sample.frame
        side = sample.side
        advancedAt = now
        return Event.PLAY
    }

    private fun gap(now: Long): Event =
        if (advancedAt >= 0L && now - advancedAt >= 250L) Event.RELEASE else Event.WAIT
}
