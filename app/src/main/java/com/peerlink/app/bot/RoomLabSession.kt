package com.peerlink.app.bot

/** Handle for the isolated test app; never populated in the production app. */
internal object RoomLabSession {
    @Volatile var gate: KgsGate? = null
    @Volatile var roomId: Long = 0

    fun clear() {
        gate = null
        roomId = 0
    }
}
