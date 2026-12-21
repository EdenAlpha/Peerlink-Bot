package com.peerlink.app.bot

/** Confined to a single bot engine. A rematch gets a new engine process. */
internal class RoomWaiting(private val set: (alone: Boolean, retire: Boolean) -> Unit) {
    companion object {
        const val FINISHED = -1
    }

    private var retired = false
    private var waiting = false

    fun observe(users: Int, ageMs: Long) {
        if (retired) return
        when {
            users == FINISHED || users >= 2 -> finish()
            users == 1 && ageMs in 0..3_000L -> {
                waiting = true
                set(true, false)
            }
            waiting -> {
                waiting = false
                set(false, false)
            }
        }
    }

    fun finish() {
        if (retired) return
        retired = true
        set(false, true)
    }
}
