package com.peerlink.app.godmode

import android.app.Activity
import android.os.Bundle
import android.os.PowerManager
import android.view.Gravity
import android.widget.TextView
import com.peerlink.app.core.AppState
import com.peerlink.app.core.PrimeGameplayTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The display and Wi-Fi VPN run in the same process. There is no separate
 * engine process to promote or bind, and no reason to start another service.
 */
class RoomDisplayActivity : Activity() {
    private val token by lazy { intent.getStringExtra("room_token") }
    private val owner = Any()
    private var power: Job? = null
    private var sustained = false

    companion object {
        const val SUSTAINED_MATCH_PREF = "prime_sustained_match"
    }

    @Suppress("DEPRECATION")
    private fun displayId() = windowManager.defaultDisplay.displayId

    private fun valid() = OffscreenRoomProtection.roomOnDisplay(token, displayId()) != null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!valid()) {
            finishAndRemoveTask()
            return
        }
        setContentView(TextView(this).apply {
            gravity = Gravity.CENTER
            text = "PeerLink · Wi-Fi"
        })
    }

    override fun onStart() {
        super.onStart()
        if (isFinishing || !valid()) return
        val supported = getSystemService(PowerManager::class.java)?.isSustainedPerformanceModeSupported == true
        val selected = getSharedPreferences("peerlink_prefs", MODE_PRIVATE).getBoolean(SUSTAINED_MATCH_PREF, false)
        if (supported && selected) power = CoroutineScope(Dispatchers.Main.immediate).launch {
            PrimeGameplayTracker.snapshot.map { it.matchActive }.distinctUntilChanged().collect {
                requestSustained(it && valid())
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing || !valid()) {
            finishAndRemoveTask()
            return
        }
        OffscreenRoomProtection.activityShown(token, displayId(), owner, true)
    }

    private fun requestSustained(enable: Boolean) {
        if (enable == sustained) return
        runCatching {
            window.setSustainedPerformanceMode(enable)
            sustained = enable
            AppState.appendFileOnly("[WIFI-PRIME] sustainedRequest=$enable")
        }.onFailure { AppState.appendFileOnly("[WIFI-PRIME] sustained mode unavailable") }
    }

    override fun onStop() {
        power?.cancel()
        power = null
        requestSustained(false)
        OffscreenRoomProtection.activityBindingReleased(token, owner)
        super.onStop()
    }
}
