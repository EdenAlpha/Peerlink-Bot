package com.peerlink.app.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred

/** A new room must wait for both the old VPN's descriptors and the service instance. */
internal class VpnShutdown {
    private val finished = CompletableDeferred<Unit>()
    private var room = false
    private var stopping = false
    private var cleaned = false
    private var destroyed = false

    @Synchronized fun markRoom() { room = true }

    // The controller takes a ticket for this instance only. A normal peer VPN
    // is never owned by the room and must not receive a stop request.
    fun closeRoom(stop: () -> Unit): Deferred<Unit>? {
        val request = synchronized(this) {
            if (!room) return null
            val needed = !stopping && !cleaned && !destroyed
            stopping = true
            needed
        }
        if (request) stop()
        return finished
    }

    @Synchronized fun cleanedUp() {
        cleaned = true
        if (destroyed) finished.complete(Unit)
    }

    @Synchronized fun serviceDestroyed() {
        destroyed = true
        if (cleaned) finished.complete(Unit)
    }

    val complete: Boolean get() = finished.isCompleted
}
