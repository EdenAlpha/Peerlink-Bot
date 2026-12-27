package com.peerlink.app.play

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.peerlink.app.bot.BotMatchDriver
import com.peerlink.app.bot.BotHeapRecording
import com.peerlink.app.bot.BotMatchDiagnostics
import com.peerlink.app.bot.BotMode
import com.peerlink.app.bot.EngineHost
import com.peerlink.app.bot.PeerSlot
import com.peerlink.app.core.AppState
import com.peerlink.app.godmode.BotRoomProtection
import com.peerlink.app.godmode.GodModeManager
import com.peerlink.app.godmode.PrimeClient
import com.peerlink.app.service.PeerBotService
import com.peerlink.app.service.PeerLinkVpnService
import android.content.Intent

/**
 * Backend that actually creates a Konami match room on the bot's behalf.
 *
 * The bot is the room HOST: it logs into Konami's gate (the same protocol
 * `chain3.py` drives) and asks for a room, which comes back with a room
 * number. That number is what the user types into their own eFootball — on the
 * same phone, behind the PeerLink VPN — to join the bot.
 *
 * This interface is the seam so the UI is built to the correct contract now,
 * while the gate client itself is ported. It is `suspend` because the gate
 * call is network I/O.
 */
/** The bot's room service: creates the room and returns its number. */
interface BotRoomBackend {
    /** Create a room as the bot; returns the room number to show the user. */
    suspend fun createRoom(ctx: Context, allowResourceDownload: Boolean = false,
                           verifyEngine: ((Int) -> Unit)? = null,
                           onMatchStarting: (() -> Unit)? = null, phoneNetwork: Boolean = false): String
}

/**
 * State of the bot-hosted room.
 *
 * Flow (correct direction): the BOT creates the room, PeerLink shows the
 * number, the user's own eFootball joins it. The code goes
 * bot → user → into eFootball, never the other way.
 */
sealed interface RoomState {
    /** No room yet. */
    data object Idle : RoomState

    /** The bot is creating a room at Konami's gate. */
    data class Creating(val note: String) : RoomState

    /** The bot has a room; [number] is shown copyable to type into eFootball. */
    data class Ready(val number: String, val note: String = "", val diagnosticsNote: String? = null,
                     val recoveryReason: String? = null, val offscreenNote: String? = null,
                     val offerPhoneNetwork: Boolean = false,
                     val primeConnectedForRoom: Boolean = false) : RoomState {
        fun canUseRoomDisplay(primeActive: Boolean) =
            recoveryReason == null && (primeConnectedForRoom || primeActive)
    }

    /** Room creation failed (gate down, not logged in, …). */
    data class Failed(val reason: String, val clearRamOnRetry: Boolean = false) : RoomState

    data class FilesNeeded(val missingFiles: Int, val missingBytes: Long, val totalFiles: Int,
                           val clearRamOnRetry: Boolean = false) : RoomState

    /** The local bot and its connection are still shutting down. */
    data object Ending : RoomState
}

/**
 * Drives the Play PeerLink room flow. Owns the room number end-to-end: the bot
 * creates the room at the gate, this holds the number and hands it to the UI
 * copyable, and clears it when the match is done.
 */
object PlayRoomController {
    private data class RoomOptions(val allowResourceDownload: Boolean, val recordMemory: Boolean,
                                   val clearRam: Boolean, val phoneNetwork: Boolean = false)


    private val io = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
    )
    private val _state = MutableStateFlow<RoomState>(RoomState.Idle)
    val state: StateFlow<RoomState> = _state.asStateFlow()

    /** Set once the bot's gate room-service is wired in. */
    @Volatile
    var backend: BotRoomBackend? = null

    @Volatile
    private var appContext: Context? = null
    private var roomOptions = RoomOptions(allowResourceDownload = false, recordMemory = false, clearRam = false)

    /** Attach the bot's room service (called once the UI context exists). */
    fun attach(b: BotRoomBackend, ctx: Context) {
        backend = b
        appContext = ctx.applicationContext
    }

    fun createRoomForPlay(clearRam: Boolean) {
        val detailed = clearRam && appContext?.let(BotHeapRecording::enabledForRooms) == true
        createRoom(recordMemory = detailed, clearRam = clearRam)
    }

    /**
     * Ask the bot to create a room: login at the gate, CMD_CREATEJOIN_ROOM,
     * surface the returned number. Never invents one on failure.
     */
    fun createRoom(allowResourceDownload: Boolean = false, recordMemory: Boolean = false, clearRam: Boolean = recordMemory) {
        createRoom(RoomOptions(allowResourceDownload, recordMemory, clearRam || recordMemory))
    }

    @Synchronized private fun createRoom(options: RoomOptions) {
        if (_state.value is RoomState.Creating || _state.value is RoomState.Ready || _state.value is RoomState.Ending) return
        val be = backend
        val ctx = appContext
        if (be == null || ctx == null) {
            _state.value = RoomState.Failed(
                "The bot's room service isn't linked in yet. This needs the bot " +
                    "logged into Konami's gate — the next piece of work."
            )
            return
        }
        val cleanup = options.clearRam
        roomOptions = options
        _state.value = RoomState.Creating("Checking eFootball compatibility…")
        io.launch {
            val cleanupId = if (cleanup) BotHeapRecording.newId() else null
            val recording = cleanupId?.takeIf { options.recordMemory }
            var heapVerified = false
            var cleanupNote: String? = null
            var heapNote: String? = null
            var opened = false
            try {
                // Reject unready versions before contacting Prime or clearing RAM.
                if (be === com.peerlink.app.bot.BotRoomService) {
                    try {
                        be.requireRoomBuild(ctx)
                    } catch (error: com.peerlink.app.bot.EngineBridge.InstallationUnavailable) {
                        AppState.appendLog("[BOT-ROOM] installation=unavailable signIn=not_attempted")
                        _state.value = RoomState.Failed(error.message ?: "Compatibility check failed before sign-in.")
                        return@launch
                    }
                }
                preparationNote(if (cleanup) "Freeing RAM before loading the bot…" else "Preparing the bot…")
                // A paired helper can be connected for this room while the global
                // Prime switch is off. Reuse the same decision for the guard and
                // display. Cleanup verifies the connection itself below.
                val roomPrime = cleanupId != null || PrimeClient.isAlive(timeoutMs = 350)
                if (cleanupId != null) {
                    GodModeManager.connectForRoomCleanup(::preparationNote)
                    when (BotMatchDiagnostics.reclaimBeforeRoom(ctx, cleanupId)) {
                        BotMatchDiagnostics.RamCleanup.PRIME_UNAVAILABLE ->
                            error("Activate Prime in Settings, then tap Clear RAM and create room.")
                        BotMatchDiagnostics.RamCleanup.INCOMPLETE ->
                            cleanupNote = "RAM cleanup was incomplete. See Export diagnostics for details."
                        BotMatchDiagnostics.RamCleanup.COMPLETED -> Unit
                    }
                    BotMatchDiagnostics.startMemoryGuard(ctx, cleanupId, io)
                    preparationNote(cleanupNote ?: "Opening the bot’s room…")
                } else if (roomPrime) {
                    BotMatchDiagnostics.startMemoryGuard(ctx, BotHeapRecording.newId(), io, reclaim = false)
                }
                val verify: ((Int) -> Unit)? = recording?.let { id ->
                    heapNote = BotHeapRecording.prepare(ctx, id)
                    preparationNote(heapNote ?: cleanupNote ?: "Opening the bot’s room…")
                    if (heapNote != null) return@let null
                    val attach: (Int) -> Unit = { pid ->
                        preparationNote("Checking the bot's memory recording…")
                        heapNote = BotHeapRecording.startAndVerify(ctx, id, pid) { EngineHost.probeHeapRecording(pid) }
                        check(pid > 0 && EngineHost.isReady && EngineHost.enginePid == pid) {
                            EngineHost.lastError.ifBlank { "The bot engine stopped during room setup." }
                        }
                        heapVerified = heapNote == null
                        heapNote?.let { preparationNote(it) }
                    }
                    attach
                }
                val startScheduler = recording?.let { id ->
                    val start: () -> Unit = {
                        val pid = EngineHost.enginePid
                        io.launch {
                            if (EngineHost.isReady && pid == EngineHost.enginePid &&
                                !BotMatchDiagnostics.startScheduler(ctx, id, pid, heapVerified))
                                preparationNote("Scheduler recording failed. Export diagnostics for details.")
                        }
                    }
                    start
                }
                val number = be.createRoom(ctx, options.allowResourceDownload, verify, startScheduler, options.phoneNetwork)
                val diagnosticsNote = listOfNotNull(cleanupNote, heapNote).joinToString(" ").ifBlank { null }
                val ready = _state.confirmCreatedRoom(number, diagnosticsNote, roomPrime, cleanup)
                    ?: return@launch
                opened = true
                val active = AppState.isGodModeActive.get()
                val eligible = ready.canUseRoomDisplay(active)
                AppState.appendFileOnly("[BOT-PRIORITY] sdk=${android.os.Build.VERSION.SDK_INT} " +
                    "roomPrime=$roomPrime globalPrime=$active clearRam=$cleanup eligible=$eligible " +
                    "automatic=${eligible && BotRoomProtection.canStartInBackground}")
                val current = _state.value as? RoomState.Ready
                if (eligible && current?.number == ready.number && current.recoveryReason == null) {
                    BotRoomProtection.startForRoom(ctx, ready.number)
                }
            } catch (missing: com.peerlink.app.bot.GameResourcePacks.MissingResources) {
                _state.value = RoomState.FilesNeeded(missing.missingFiles, missing.missingBytes, missing.totalFiles, cleanup)
            } catch (t: Throwable) {
                _state.value = RoomState.Failed(t.message ?: "Room creation failed.", cleanup)
            } finally {
                if (!opened) {
                    BotMatchDiagnostics.stopMemoryGuard()
                    recording?.let { id -> runCatching { BotHeapRecording.finish(ctx, id, "preparation_ended") } }
                }
            }
        }
    }

    /** Called by the wiring when room creation failed. */
    fun onRoomFailed(reason: String) {
        _state.value = RoomState.Failed(reason)
        BotRoomProtection.stop()
        BotMatchDiagnostics.stopMemoryGuard()
    }

    fun preparationNote(note: String) {
        _state.update { current ->
            when (current) {
                is RoomState.Creating -> current.copy(note = note)
                is RoomState.Ready -> current.copy(note = note)
                else -> current
            }
        }
    }

    internal fun offscreenNote(number: String, note: String) {
        _state.update { current ->
            if (current is RoomState.Ready && current.number == number && current.recoveryReason == null)
                current.copy(offscreenNote = note)
            else current
        }
    }

    @Synchronized internal fun roomRecovery(number: String, reason: String?, offerPhoneNetwork: Boolean = false) {
        val code = RoomNumber.parse(number) ?: return
        _state.update { current ->
            if (current is RoomState.Ready && current.number == code) current.copy(
                recoveryReason = reason, offerPhoneNetwork = reason != null && offerPhoneNetwork && !roomOptions.phoneNetwork,
            )
            else current
        }
    }

    @Synchronized internal fun replaceRoom(number: String) {
        val current = _state.value as? RoomState.Ready ?: return
        if (current.number == number && current.recoveryReason != null)
            stopSession(replacement = roomOptions.copy(phoneNetwork = current.offerPhoneNetwork))
    }

    /** End the local bot session before allowing another room to be opened. */
    @Synchronized fun endSession() = stopSession()

    private fun stopSession(replacement: RoomOptions? = null) {
        if (_state.value is RoomState.Creating || _state.value is RoomState.Ending) return
        val ctx = appContext ?: return
        _state.value = RoomState.Ending
        BotRoomProtection.stop()
        BotMatchDiagnostics.stopMemoryGuard()
        io.launch {
            try {
                if (BotMode.active) {
                    // This is a deliberate end, so a later service restart
                    // must not resurrect the old VPN session.
                    ctx.getSharedPreferences(PeerLinkVpnService.SESSION_STATE_PREFS, Context.MODE_PRIVATE)
                        .edit().clear().commit()
                }
                val vpnClosed = withContext(Dispatchers.Main.immediate) {
                    PeerLinkVpnService.closeBotRoomVpn()
                }
                val serviceRunning = PeerBotService.running
                PeerBotService.stop(ctx)
                if (!serviceRunning) {
                    BotMatchDriver.stop("user_end_session")
                    PeerSlot.disarm("user_end_session")
                    if (BotMode.active) ctx.stopService(Intent(ctx, PeerLinkVpnService::class.java))
                    BotMode.stop()
                    if (EngineHost.isReady) EngineHost.stop("user_end_session")
                }
                val stopped = withTimeoutOrNull(45_000L) {
                    vpnClosed?.await()
                    while (PeerBotService.running || EngineHost.isReady || !BotMatchDriver.isIdle) delay(100L)
                    true
                } == true
                synchronized(this@PlayRoomController) {
                    _state.value = if (stopped) RoomState.Idle
                    else RoomState.Failed("The bot is still closing. Wait a moment, then try again.",
                        clearRamOnRetry = replacement?.clearRam == true)
                    if (stopped && replacement != null) createRoom(replacement)
                }
            } catch (error: Exception) {
                _state.value = RoomState.Failed(error.message ?: "Couldn't end the bot session.",
                    clearRamOnRetry = replacement?.clearRam == true)
            }
        }
    }

    /** Copy the room number so it can be typed into eFootball. */
    fun copyNumber(ctx: Context, number: String) {
        val clip = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clip.setPrimaryClip(ClipData.newPlainText("peerlink-room", number))
    }
}

/** Only complete a pending creation. A failure or a closed session must stay closed. */
internal fun MutableStateFlow<RoomState>.confirmCreatedRoom(
    raw: String, diagnosticsNote: String?, primeConnected: Boolean, clearRam: Boolean,
): RoomState.Ready? {
    val code = RoomNumber.parse(raw)
    val next = if (code == null) {
        RoomState.Failed("No valid room number was returned. Try creating the room again.", clearRam)
    } else {
        RoomState.Ready(code, diagnosticsNote = diagnosticsNote, primeConnectedForRoom = primeConnected)
    }
    while (true) {
        val pending = value as? RoomState.Creating ?: return null
        if (compareAndSet(pending, next)) return next as? RoomState.Ready
    }
}
