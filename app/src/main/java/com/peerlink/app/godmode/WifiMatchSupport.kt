package com.peerlink.app.godmode

import android.content.Context
import android.os.Build
import android.os.SystemClock
import com.peerlink.app.core.AppState
import com.peerlink.app.core.PrimeGameplayTracker
import com.peerlink.app.tunnel.NativeBackendStats
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One owner per Wi-Fi connection. The stats callback only updates state.
 * All communication with Prime runs outside the tunnel and its stats thread. */
internal object WifiMatchSupport {
    const val CAPTURE = "wifi_packet_capture"
    private const val QUIET = "wifi_quiet_apps"
    private const val INTERNET = "wifi_match_internet"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val holds = Mutex()
    private val recovered = AtomicBoolean()
    private var current: Session? = null

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("peerlink_prefs", Context.MODE_PRIVATE)
    fun recordPackets(ctx: Context) = prefs(ctx).getBoolean(CAPTURE, false)
    fun quietSelected(ctx: Context) = prefs(ctx).getBoolean(QUIET, false)
    fun internetSelected(ctx: Context) = Build.VERSION.SDK_INT >= 33 && prefs(ctx).getBoolean(INTERNET, false)
    fun setQuiet(ctx: Context, value: Boolean) = prefs(ctx).edit().putBoolean(QUIET, value).apply()
    fun setInternet(ctx: Context, value: Boolean) = prefs(ctx).edit().putBoolean(INTERNET, value).apply()

    private class Session(val owner: Context) {
        val app = owner.applicationContext
        val id = UUID.randomUUID().toString()
        val display = prefs(app).getBoolean(OffscreenRoomProtection.ENABLED, true)
        val quiet = quietSelected(app)
        val internet = internetSelected(app)
        var attached = false
        var work: Job? = null
    }

    @Synchronized fun begin(owner: Context, stats: NativeBackendStats) {
        current?.let { stop(it.owner) }
        PrimeGameplayTracker.beginNative(SystemClock.elapsedRealtime(), stats.tunnelOutPackets, stats.tunnelInPackets)
        val session = Session(owner)
        current = session
        update(session)
    }

    @Synchronized fun sample(owner: Context, stats: NativeBackendStats) {
        val session = current?.takeIf { it.owner === owner } ?: return
        PrimeGameplayTracker.noteNative(SystemClock.elapsedRealtime(), stats.tunnelOutPackets, stats.tunnelInPackets)
        update(session)
    }

    private fun update(session: Session) {
        val prime = AppState.isRunning.get() && AppState.isGodModeActive.get() && AppState.primeServerAlive
        if (session.attached != (prime && session.display)) {
            session.attached = prime && session.display
            if (session.attached) OffscreenRoomProtection.attach(session.app, session.id, true)
            else OffscreenRoomProtection.detach(session.id)
        }
        if (!prime || !PrimeGameplayTracker.isMatchProtected() || !(session.quiet || session.internet)) {
            session.work?.cancel()
            session.work = null
        } else if (session.work == null) {
            // One attempt per match. A failed privilege request must not become
            // a retry loop during play. Finish restoration before the next hold.
            session.work = scope.launch {
                holds.withLock {
                    try {
                        WifiMatchHold.run(session.app, session.quiet, session.internet)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AppState.appendLog("[WIFI] Optional match controls unavailable (${e.javaClass.simpleName})")
                    } finally {
                        recovered.set(false)
                    }
                }
            }
        }
    }

    @Synchronized fun stop(owner: Context) {
        val session = current?.takeIf { it.owner === owner } ?: return
        current = null
        session.work?.cancel()
        PrimeGameplayTracker.reset()
        OffscreenRoomProtection.detach(session.id)
    }

    fun recoverFrozenApps(ctx: Context) {
        if (!holds.tryLock()) return
        try {
            if (!recovered.compareAndSet(false, true)) return
            val result = runCatching {
                val script = ctx.assets.open("prime-match-freeze.sh").bufferedReader().use { it.readText() }
                PrimeClient.executeQuiet("$script\nrecover_match_freeze", 90_000)
            }.getOrNull()
            if (result == null || result.contains("store busy")) recovered.set(false)
        } finally {
            holds.unlock()
        }
    }
}
