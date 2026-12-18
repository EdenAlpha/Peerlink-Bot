package com.peerlink.app.godmode

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.app.Activity
import com.peerlink.app.core.AppState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Keeps the room visible to Android on a shell-owned display during play. */
internal object OffscreenRoomProtection {
    const val ENABLED = "prime_wifi_display"
    private val message = MutableStateFlow("")
    val status = message.asStateFlow()
    @Volatile private var session: String? = null

    @Synchronized fun attach(ctx: Context, id: String, enabled: Boolean) {
        if (!enabled) return
        session = id
        message.value = if (canStartInBackground) "Starting off-screen display…"
            else "Tap Open eFootball to start background protection."
        startForRoom(ctx, id)
    }

    @Synchronized fun detach(id: String) {
        if (session != id) return
        session = null
        message.value = ""
        current?.takeIf { it.room == id }?.let(::stop)
    }

    @Synchronized private fun note(id: String, messageText: String) {
        if (session == id) message.value = messageText
    }

    // Android 14 and earlier need the calling task so Prime can restore focus
    // before we launch the game. Display failure must never block ordinary play.
    suspend fun beforeLaunch(activity: Activity): Boolean {
        val id = session ?: return true
        if (canStartInBackground) {
            startForRoom(activity, id)
            return true
        }
        try {
            prepare(activity, id, activity.taskId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            unavailable(id, error.javaClass.simpleName)
        }
        return !activity.isFinishing && !activity.isDestroyed && AppState.isRunning.get() &&
            (session == id || session == null)
    }

    private class Lease(val room: String, val packageName: String, val script: String) {
        val token = UUID.randomUUID().toString().replace("-", "")
        val shown = CompletableDeferred<Int>()
        val boundActivity = AtomicReference<Any?>(null)
        @Volatile var stopping = false
        @Volatile var sampler: Job? = null
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val operations = Mutex()
    @Volatile private var current: Lease? = null

    // Android 15 can give the room its own focus without taking the phone's input.
    val canStartInBackground: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM

    private fun startForRoom(ctx: Context, room: String) {
        if (!canStartInBackground) return
        val app = ctx.applicationContext
        scope.launch {
            try {
                prepare(app, room, mainTask = 0)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                unavailable(room, "error=${error.javaClass.simpleName}")
            }
        }
    }

    private suspend fun prepare(ctx: Context, room: String, mainTask: Int): Boolean = withContext(Dispatchers.IO) {
        operations.withLock {
            if (!roomReady(room) || mainTask < 0 || (mainTask == 0 && !canStartInBackground)) return@withLock false
            current?.let {
                if (it.room == room && !it.stopping && it.sampler?.isActive == true) {
                    if (it.boundActivity.get() != null) return@withLock true
                    log("Reopening Wi-Fi display after its activity stopped")
                }
                close(it)
            }
            if (!ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS)) {
                unavailable(room, "Android does not support activities on a second display")
                return@withLock false
            }
            val script = ctx.assets.open("prime-room-display.sh").bufferedReader().use { it.readText() }
            val lease = Lease(room, ctx.packageName, script)
            current = lease
            note(room, "Starting off-screen display…")
            var keep = false
            try {
                val apk = "'" + ctx.applicationInfo.sourceDir.replace("'", "'\"'\"'") + "'"
                val reply = command(lease, "start", 12_000, "$apk $mainTask")
                val id = reply?.lineSequence()?.firstOrNull { it.startsWith("DISPLAY_ID=") }
                    ?.substringAfter('=')?.toIntOrNull()?.takeIf { it > 0 }
                val shown = id != null && withTimeoutOrNull(1_500) { lease.shown.await() } == id
                keep = shown && lease.boundActivity.get() != null && !lease.stopping && roomReady(room)
                if (!keep) {
                    if (!lease.stopping && roomReady(room)) {
                        val error = reply?.lineSequence()?.firstOrNull { it.startsWith("DISPLAY_ERROR ") }
                            ?.removePrefix("DISPLAY_ERROR ") ?: if (reply == null) "Prime did not respond"
                                else "display=${id ?: "unavailable"} activityStarted=$shown activityVisible=${lease.boundActivity.get() != null}"
                        unavailable(room, error)
                    }
                    return@withLock false
                }
                log("Off-screen display $id opened for Wi-Fi")
                lease.sampler = scope.launch { sample(lease) }
                publishBindingState(lease)
                true
            } finally {
                if (!keep) withContext(NonCancellable) { close(lease) }
            }
        }
    }

    fun roomOnDisplay(token: String?, display: Int): String? = current?.takeIf {
        display > 0 && !it.stopping && it.token == token && roomReady(it.room)
    }?.room

    fun activityShown(token: String?, display: Int, owner: Any, bound: Boolean) {
        val lease = current ?: return
        if (lease.token != token || lease.stopping || display <= 0 || !roomReady(lease.room)) return
        if (bound) {
            lease.boundActivity.set(owner)
            publishBindingState(lease)
        } else {
            activityBindingReleased(token, owner)
        }
        lease.shown.complete(display)
    }

    fun activityBindingReleased(token: String?, owner: Any) {
        val lease = current ?: return
        if (lease.token != token || !lease.boundActivity.compareAndSet(owner, null)) return
        publishBindingState(lease)
    }

    // Activity callbacks on the main thread may arrive during setup on the IO
    // worker. Always publish the latest owner after both sides are ready.
    private fun publishBindingState(lease: Lease) = synchronized(lease) {
        if (current === lease && !lease.stopping && lease.sampler?.isActive == true) {
            note(lease.room, if (lease.boundActivity.get() != null)
                "Off-screen display active" else "Off-screen display disconnected")
        }
    }

    private fun stop(lease: Lease) {
        lease.stopping = true
        scope.launch {
            operations.withLock {
                if (current === lease) close(lease)
            }
        }
    }

    private suspend fun sample(lease: Lease) {
        delay(3_000)
        var missed = 0
        while (currentCoroutineContext().isActive && !lease.stopping && roomReady(lease.room)) {
            val line = command(lease, "sample", 5_500, android.os.Process.myPid().toString())
                ?.lineSequence()?.firstOrNull { it.startsWith("DISPLAY_SAMPLE ") }
            if (lease.stopping || !roomReady(lease.room)) break
            if (line == null) {
                if (++missed == 2) {
                    unavailable(lease.room, "Display lease renewal failed")
                    break
                }
            } else {
                missed = 0
                AppState.appendFileOnly("[WIFI-PRIME] ${line.removePrefix("DISPLAY_SAMPLE ")}")
            }
            delay(20_000)
        }
        if (current === lease && !lease.stopping) stop(lease)
    }

    private fun close(lease: Lease) {
        lease.stopping = true
        lease.sampler?.cancel()
        val closed = command(lease, "stop", 4_000)?.lineSequence()?.any { it == "DISPLAY_CLOSED" } == true
        if (current === lease) current = null
        log(if (closed) "Off-screen display closed" else "Display lease renewal ended; Android will release it on expiry")
    }

    private fun command(lease: Lease, mode: String, timeout: Int, args: String = ""): String? =
        PrimeClient.executeQuiet("set -- $mode ${lease.token} ${lease.packageName} $args\n${lease.script}", timeout)

    private fun roomReady(id: String): Boolean =
        session == id && AppState.isRunning.get() && AppState.isGodModeActive.get()

    private fun unavailable(room: String, reason: String) {
        note(room, "Off-screen display unavailable")
        log(reason)
    }

    private fun log(message: String) = AppState.appendLog("[WIFI-PRIME] $message")
}
