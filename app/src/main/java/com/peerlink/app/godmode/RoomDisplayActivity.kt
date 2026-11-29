package com.peerlink.app.godmode

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.view.Gravity
import android.widget.TextView
import com.peerlink.app.bot.BotEngineService
import com.peerlink.app.core.AppState

/** A room status view on the private display, independent of the phone's main task. */
class RoomDisplayActivity : Activity() {
    private val token by lazy { intent.getStringExtra("room_token") }
    private var roomBinding = false
    private val bot = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) = record("connected")
        override fun onServiceDisconnected(name: ComponentName) = record("disconnected")
        override fun onBindingDied(name: ComponentName) {
            record("binding_died")
            releaseBot()
        }
    }

    private fun record(event: String) {
        AppState.appendFileOnly("[BOT-PRIORITY] roomActivityBinding=$event display=${displayId()}")
    }

    @Suppress("DEPRECATION")
    private fun displayId() = windowManager.defaultDisplay.displayId

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val room = OffscreenRoomProtection.roomOnDisplay(token, displayId())
        if (room == null) {
            finishAndRemoveTask()
            return
        }
        setContentView(TextView(this).apply {
            gravity = Gravity.CENTER
            text = "PeerLink room $room"
        })
    }

    override fun onResume() {
        super.onResume()
        val id = displayId()
        if (OffscreenRoomProtection.roomOnDisplay(token, id) == null) finishAndRemoveTask()
        else {
            if (!roomBinding) {
                // Only the room owner starts the engine. This connection follows the visible activity.
                val flags = Context.BIND_IMPORTANT or Context.BIND_ADJUST_WITH_ACTIVITY
                try {
                    roomBinding = bindService(Intent(this, BotEngineService::class.java), bot, flags)
                    record(if (roomBinding) "registered" else "unavailable")
                } catch (error: RuntimeException) {
                    record("unavailable_${error.javaClass.simpleName}")
                }
            }
            OffscreenRoomProtection.activityShown(token, id)
        }
    }

    private fun releaseBot() {
        if (!roomBinding) return
        roomBinding = false
        unbindService(bot)
        record("released")
    }

    override fun onStop() {
        releaseBot()
        super.onStop()
    }
}
