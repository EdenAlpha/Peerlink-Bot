package com.peerlink.app.godmode

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.view.Gravity
import android.widget.TextView
import com.peerlink.app.bot.BotEngineService
import com.peerlink.app.bot.EngineHost
import com.peerlink.app.core.AppState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** A room status view on the private display, independent of the phone's main task. */
class RoomDisplayActivity : Activity() {
    private val token by lazy { intent.getStringExtra("room_token") }
    private var roomBinding = false
    private val bindingOwner = Any()
    private var powerObservation: Job? = null
    private var sustainedRequested = false

    companion object {
        const val SUSTAINED_MATCH_PREF = "prime_sustained_match"
    }

    private fun setSustainedRequest(enable: Boolean) {
        if (enable == sustainedRequested) return
        window.setSustainedPerformanceMode(enable)
        sustainedRequested = enable
        AppState.appendFileOnly("[BOT-POWER] sustainedRequest=$enable display=${displayId()}")
    }

    override fun onStart() {
        super.onStart()
        if (isFinishing || OffscreenRoomProtection.roomOnDisplay(token, displayId()) == null) return
        val supported = getSystemService(PowerManager::class.java)?.isSustainedPerformanceModeSupported == true
        val selected = getSharedPreferences("peerlink_prefs", MODE_PRIVATE).getBoolean(SUSTAINED_MATCH_PREF, false)
        AppState.appendFileOnly("[BOT-POWER] sustainedSupported=$supported selected=$selected display=${displayId()}")
        if (supported && selected) powerObservation = CoroutineScope(Dispatchers.Main.immediate).launch {
            EngineHost.activeMatch.collect { setSustainedRequest(it) }
        }
    }

    private val bot = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            // bindService returning true only confirms registration. Wait for the
            // engine's Binder before reporting a connected display to the room.
            if (!roomBinding) return
            record("connected")
            OffscreenRoomProtection.activityShown(token, displayId(), bindingOwner, true)
        }
        override fun onServiceDisconnected(name: ComponentName) {
            // Android retains the registration and may reconnect this client.
            record("disconnected")
            OffscreenRoomProtection.activityBindingReleased(token, bindingOwner)
        }
        override fun onNullBinding(name: ComponentName) {
            record("null_binding")
            releaseBot()
        }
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
            if (!roomBinding) OffscreenRoomProtection.activityShown(token, id, bindingOwner, false)
        }
    }

    private fun releaseBot() {
        if (!roomBinding) return
        roomBinding = false
        OffscreenRoomProtection.activityBindingReleased(token, bindingOwner)
        unbindService(bot)
        record("released")
    }

    override fun onStop() {
        powerObservation?.cancel()
        powerObservation = null
        setSustainedRequest(false)
        releaseBot()
        super.onStop()
    }
}
