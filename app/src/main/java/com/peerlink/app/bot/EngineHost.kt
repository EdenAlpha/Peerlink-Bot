package com.peerlink.app.bot

import android.content.*
import android.os.*
import com.peerlink.app.core.AppState
import com.peerlink.app.service.PeerBotService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger

/** Main-process client. Native addresses and game memory never cross this boundary. */
object EngineHost {
    const val RECORD_SIZE = 0x218
    @Volatile var isReady = false
        private set
    @Volatile var lastError = ""
        private set
    @Volatile internal var startupRetryable = true
        private set
    @Volatile internal var savedDatabaseSha256: String? = null
        private set
    @Volatile private var ownerUid = 0L
    @Volatile private var engineInstallation: EngineBridge.GameInstallation? = null
    @Volatile private var service: Messenger? = null
    @Volatile private var lastRoundEnd: Pair<Int, RoomRoundEnd>? = null
    @Volatile private var pitchLoadedPid = 0
    private val playingEngine = MutableStateFlow(0)
    private val matchInProgress = MutableStateFlow(false)
    internal val activeMatch = matchInProgress.asStateFlow()
    private val kickoffTransitionEngine = MutableStateFlow(0)
    @Volatile private var checkResultPid = 0
    private var context: Context? = null
    @Volatile var enginePid = 0
        private set
    @Volatile private var engineStartedAt = 0L
    @Volatile private var stopRequestedAt = 0L
    private var nextFlowReportAt = 0L
    private var binding: CountDownLatch? = null
    private var bound = false
    private var foregroundStartRequested = false
    private val preparation = Any()
    private val lateForwards = LateForwardBurst()
    private val pending = ConcurrentHashMap<Int, CompletableFuture<Bundle>>()
    private val sequence = AtomicInteger()
    private val replyThread = HandlerThread("bot-engine-replies").apply { start() }
    private val replies = Messenger(object : Handler(replyThread.looper) {
        override fun handleMessage(message: Message) {
            val data = message.data
            if (message.what == EngineProtocol.ROUND_ENDED) {
                val pid = data.getInt("pid")
                if (pid == enginePid && pid > 0 && stopRequestedAt == 0L)
                    RoomRoundEnd.entries.firstOrNull { it.name == data.getString("end") }?.let {
                        lastRoundEnd = pid to it
                        matchInProgress.value = false
                        lateForwards.clear()
                    }
            } else if (message.what == EngineProtocol.PRE_KICKOFF) {
                val pid = data.getInt("pid")
                if (pid > 0 && pid == enginePid && stopRequestedAt == 0L && lastRoundEnd == null) {
                    kickoffTransitionEngine.value = pid
                    if (service != null) matchInProgress.value = true
                }
            } else if (message.what == EngineProtocol.STATUS) {
                if (data.getInt("pid") != enginePid || stopRequestedAt != 0L) return
                val line = data.getString("status").orEmpty()
                if (line.isNotBlank()) PeerBotService.status(line)
            } else if (message.what == EngineProtocol.NATIVE_STATE) {
                val pid = data.getInt("pid")
                if (pid != enginePid || stopRequestedAt != 0L) return
                checkResultPid = if (data.getBoolean("checkResult")) pid else 0
                data.getLongArray("state")?.let { values ->
                    val state = EngineSnapshot(values)
                    val pitchLoaded = state.matchConstructed
                    if (state.roundEnd != null) matchInProgress.value = false
                    if (data.getBoolean("playing") && lastRoundEnd == null && state.roundEnd == null) {
                        playingEngine.value = pid
                        if (service != null) matchInProgress.value = true
                        lateForwards.arm(pid, values.getOrElse(33) { 0L }, System.nanoTime())
                    }
                    if (pitchLoaded) pitchLoadedPid = pid
                    AppState.appendLog("[BOT-NATIVE] state=${values.contentToString()} (frame counter at index 20)")
                    if (pitchLoaded && BotHeapRecording.observing(pid)) {
                        context?.let { BotHeapRecording.completed(it, pid, "pitch_loaded") }
                    }
                }
            } else if (message.what == EngineProtocol.CPU_WAIT) {
                val pid = data.getInt("pid")
                val tid = data.getLong("tid")
                val owner = context
                val accepted = pid > 0 && stopRequestedAt == 0L && roundEnd(pid) == null && owner != null
                AppState.appendFileOnly("[BOT-DIAG] CPU_WAIT_SIGNAL pid=$pid tid=$tid accepted=$accepted " +
                    "enginePid=$enginePid ready=$isReady stopRequestedAtMs=$stopRequestedAt " +
                    "primeModeActive=${AppState.isGodModeActive.get()}")
                if (accepted && owner != null) {
                    BotMatchDiagnostics.captureCpuWait(owner, pid, tid, engineStartedAt,
                        data.getString("trigger").orEmpty())
                }
            } else if (message.what == EngineProtocol.DIAGNOSTIC) {
                val line = data.getString("line").orEmpty()
                if (line.startsWith("[BOT-FILES]")) {
                    AppState.appendLog(line)
                    return
                }
                val firstFailure = data.getBoolean("firstFailure")
                val observedAt = data.getLong("observedAtMs")
                AppState.appendLog("[BOT-DIAG] ${data.getString("line")} " +
                    "hostStopRequestedAtMs=$stopRequestedAt receivedAtMs=${SystemClock.elapsedRealtime()}")
                if (firstFailure || observedAt >= nextFlowReportAt) {
                    nextFlowReportAt = observedAt + 5000
                    PeerSlot.logFlow(if (firstFailure) "first_native_failure" else "native_monitor")
                }
                if (firstFailure) context?.let { BotMatchDiagnostics.completed(it, enginePid, "match_disconnected") }
            } else pending.remove(message.arg1)?.complete(data)
        }
    })
    private var connection: ServiceConnection? = null
    private fun newConnection(): ServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            synchronized(this@EngineHost) {
                if (!bound || connection !== this) return
                service = Messenger(binder)
                binding?.countDown()
            }
        }
        override fun onServiceDisconnected(name: ComponentName) = disconnected(this, "onServiceDisconnected")
        override fun onBindingDied(name: ComponentName) = disconnected(this, "onBindingDied")
        override fun onNullBinding(name: ComponentName) = disconnected(this, "onNullBinding")
    }
    @Synchronized private fun disconnected(lost: ServiceConnection, callback: String) {
        if (connection !== lost) return
        AppState.appendLog("[BOT-DIAG] ENGINE_SERVICE_LOST callback=$callback observedAtMs=${SystemClock.elapsedRealtime()} " +
            "hostStopRequestedAtMs=$stopRequestedAt; checking Android process exit record")
        PeerSlot.logFlow("engine_service_lost")
        val lostPid = enginePid
        val since = engineStartedAt
        context?.let { owner ->
            if (BotHeapRecording.observing(lostPid)) BotHeapRecording.completed(owner, lostPid, "bot_process_ended")
            BotMatchDiagnostics.completed(owner, lostPid, "bot_process_ended")
            EngineProcessExitReports.observe(owner, lostPid, since) { line ->
                AppState.appendLog("[BOT-DIAG] $line")
            }
        }
        service = null
        matchInProgress.value = false
        isReady = false
        engineInstallation = null
        savedDatabaseSha256 = null
        PeerSlot.engineAttached = false
        lastError = "Bot engine stopped"
        PeerBotService.status(lastError)
        releaseService()
        for ((id, future) in pending) if (pending.remove(id, future))
            future.completeExceptionally(IllegalStateException(lastError))
    }

    @Synchronized private fun releaseService() {
        service = null
        matchInProgress.value = false
        lateForwards.clear()
        binding?.countDown()
        binding = null
        val owner = context ?: return
        val previous = connection
        connection = null
        if (bound && previous != null) {
            bound = false
            runCatching { owner.unbindService(previous) }
        }
        if (foregroundStartRequested) {
            foregroundStartRequested = false
            runCatching { owner.stopService(Intent(owner, BotEngineService::class.java)) }
        }
    }

    private fun bind(owner: Context) {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Prepare the bot on a worker thread" }
        val latch = synchronized(this) {
            val app = owner.applicationContext
            context = app
            if (service != null) return
            binding ?: CountDownLatch(1).also {
                binding = it
                val intent = Intent(app, BotEngineService::class.java)
                val next = newConnection()
                connection = next
                bound = app.bindService(intent, next, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)
                if (!bound) {
                    releaseService()
                    error("Could not start the bot engine service")
                }
                foregroundStartRequested = try {
                    app.startForegroundService(intent) != null
                } catch (error: RuntimeException) {
                    AppState.appendLog("[BOT-DIAG] ENGINE_FOREGROUND_START unavailable=${error.javaClass.simpleName}")
                    false
                }
            }
        }
        check(latch.await(20, TimeUnit.SECONDS) && service != null) { "Bot engine service did not start" }
    }
    private fun request(command: Int, arguments: Bundle = Bundle(), timeout: Long = 30): Bundle {
        val endpoint = service ?: error("Bot engine is not running")
        val id = sequence.incrementAndGet()
        val response = CompletableFuture<Bundle>()
        pending[id] = response
        try {
            endpoint.send(Message.obtain(null, command).apply { arg1 = id; data = arguments; replyTo = replies })
            val result = response.get(timeout, TimeUnit.SECONDS)
            result.getString("error")?.let { error(it) }
            return result
        } finally { pending.remove(id) }
    }
    private fun isPreparedFor(installation: EngineBridge.GameInstallation, uid: Long, database: String?): Boolean =
        isReady && engineInstallation == installation && ownerUid == uid && savedDatabaseSha256 == database

    internal fun reuseForInstallation(owner: Context, installation: EngineBridge.GameInstallation, uid: Long): Boolean =
        synchronized(preparation) {
            if (!isReady) return false
            val selected = GameDatabaseUpdate.selectedPack(owner, installation.versionName)?.fingerprint?.sha256
            EngineBridge.checkInstallation(owner, installation)
            if (isPreparedFor(installation, uid, selected)) return true
            finishRound("bot_session_inputs_changed")
            false
        }

    internal fun stopIfInstallationChanged(installation: EngineBridge.GameInstallation?) = synchronized(preparation) {
        if (engineInstallation != null && engineInstallation != installation) finishRound("installed_game_changed")
    }

    internal fun reportInstallationFailure(error: EngineBridge.InstallationUnavailable) {
        startupRetryable = false
        lastError = error.message.orEmpty()
        PeerBotService.status(lastError)
    }

    /** A one-shot host startup check. It neither signs in nor creates a room. */
    internal fun bootBeforeAccountLab(owner: Context, originalLifecycle: Boolean = false): Boolean = synchronized(preparation) {
        if (!EngineBridge.updatedRoomLab(owner)) {
            lastError = "The pre-account engine check is available only in the isolated test build."
            return false
        }
        if (service != null || isReady) {
            lastError = "Stop the current bot process before the engine startup check."
            return false
        }
        try {
            val installation = EngineBridge.requireSupportedInstallation(owner)
            if (!EngineBridge.stageEngine(owner)) {
                lastError = "The installed game engine could not be staged for the startup check."
                return false
            }
            EngineBridge.checkInstallation(owner, installation)
            engineInstallation = installation
            stopRequestedAt = 0L
            enginePid = 0
            engineStartedAt = System.currentTimeMillis()
            bind(owner)
            enginePid = request(EngineProtocol.PROCESS_INFO, timeout = 10).getInt("pid")
            val result = request(EngineProtocol.LAB_PRE_ACCOUNT_HOST, Bundle().apply {
                putBoolean("originalLifecycle", originalLifecycle)
                putBoolean("singleWorker", MatchWork.single(owner))
                putBoolean("frameRest", MatchWork.frameRest(owner))
                putBoolean("lightGraphics", MatchWork.single(owner) &&
                    BotRendering.skipPitch(owner) && MatchWork.lightGraphics(owner))
            }, 300)
            EngineBridge.checkInstallation(owner, installation)
            startupRetryable = false
            val ready = result.getBoolean("ok")
            if (!ready) {
                lastError = result.getString("reason").orEmpty().ifBlank {
                    "The game engine did not start before account setup."
                }
                runCatching { finishRound("pre_account_host_failed") }
            }
            ready
        } catch (error: Exception) {
            startupRetryable = false
            lastError = error.cause?.message ?: error.message ?: "Engine startup check failed."
            runCatching { finishRound("pre_account_host_failed") }
            false
        }
    }

    fun prepare(owner: Context, uid: Long): Boolean {
        val installation = try {
            EngineBridge.requireSupportedInstallation(owner)
        } catch (error: EngineBridge.InstallationUnavailable) {
            reportInstallationFailure(error)
            return false
        }
        return prepare(owner, uid, installation)
    }

    internal fun prepare(owner: Context, uid: Long, installation: EngineBridge.GameInstallation): Boolean = synchronized(preparation) {
        try {
            EngineBridge.checkInstallation(owner, installation)
            val selected = GameDatabaseUpdate.selectedPack(owner, installation.versionName)?.fingerprint?.sha256
            if (isReady) return isPreparedFor(installation, uid, selected)
            startupRetryable = true
            engineInstallation = installation
            stopRequestedAt = 0
            enginePid = 0
            lateForwards.clear()
            lastRoundEnd = null
            pitchLoadedPid = 0
            playingEngine.value = 0
            matchInProgress.value = false
            kickoffTransitionEngine.value = 0
            checkResultPid = 0
            engineStartedAt = System.currentTimeMillis()
            bind(owner)
            val process = request(EngineProtocol.PROCESS_INFO, timeout = 10)
            enginePid = process.getInt("pid")
            AppState.appendLog("[BOT-DIAG] ENGINE_PROCESS pid=$enginePid " +
                "foreground=${process.getString("foreground")} importance=${process.getInt("importance")}")
            EngineBridge.checkInstallation(owner, installation)
            val result = request(EngineProtocol.PREPARE, Bundle().apply {
                putLong("uid", uid)
                putBoolean("detailedMemory", BotHeapRecording.requested)
                putBoolean("singleWorker", installation.versionName == GameDatabaseSchema.CURRENT_VERSION &&
                    MatchWork.single(owner))
                putBoolean("frameRest", installation.versionName == GameDatabaseSchema.CURRENT_VERSION &&
                    MatchWork.frameRest(owner))
                putBoolean("preferEfficient", installation.versionName == GameDatabaseSchema.CURRENT_VERSION &&
                    MatchWork.efficient(owner))
                putBoolean("lightGraphics", installation.versionName == GameDatabaseSchema.CURRENT_VERSION &&
                    MatchWork.single(owner) && BotRendering.skipPitch(owner) && MatchWork.lightGraphics(owner))
            }, 300)
            EngineBridge.checkInstallation(owner, installation)
            startupRetryable = result.getBoolean("retryable", true)
            savedDatabaseSha256 = result.getString("savedDatabaseSha256")
            val prepared = result.getBoolean("ok") && savedDatabaseSha256 == selected
            if (prepared) ownerUid = uid
            isReady = prepared
            if (!prepared) lastError = result.getString("reason") ?: if (result.getBoolean("ok"))
                "The selected eFootball data changed. Start a new bot session."
            else "The bot simulation did not start"
            isReady
        } catch (error: Exception) {
            if (error is EngineBridge.InstallationUnavailable) {
                reportInstallationFailure(error)
                return false
            }
            if (error is GameDatabaseUpdate.UnsupportedArchive) startupRetryable = false
            engineInstallation = null
            releaseService()
            lastError = error.cause?.message ?: error.message ?: "Bot startup failed"
            PeerBotService.status(lastError)
            false
        }
    }
    fun buildPeerRecord(peerId: Long, v4Host: String, v4HostPort: Int, v4Reflexive: String,
                        v4ReflexivePort: Int, v4NatType: Long, v6Host: String, v6HostPort: Int,
                        v6Reflexive: String, v6ReflexivePort: Int, v6NatType: Long): ByteArray? =
        request(EngineProtocol.PEER_RECORD, Bundle().apply {
            putLong("peer", peerId)
            putStringArray("addresses", arrayOf(v4Host, v4Reflexive, v6Host, v6Reflexive))
            putIntArray("ports", intArrayOf(v4HostPort, v4ReflexivePort, v6HostPort, v6ReflexivePort))
            putLongArray("nat", longArrayOf(v4NatType, v6NatType))
        }).getByteArray("record")
    // Best effort, no blocking request on the room driver. A delayed report
    // for a previous process must never slow a new match.
    internal fun roomOccupancy(pid: Int, users: Int) {
        val endpoint = service ?: return
        if (pid <= 0 || pid != enginePid || !isReady || stopRequestedAt != 0L) return
        try {
            endpoint.send(Message.obtain(null, EngineProtocol.ROOM_OCCUPANCY, pid, users).apply {
                data = Bundle().apply { putLong("observedAt", SystemClock.elapsedRealtime()) }
            })
        } catch (_: RemoteException) {
            // The automatic expiry and the connection commands also cancel it.
        }
    }
    fun setPeers(record: ByteArray): Boolean = record.size == RECORD_SIZE &&
        request(EngineProtocol.SET_PEERS, Bundle().apply { putByteArray("record", record) }).getBoolean("ok")
    fun openSession(peerUid: Long, connectingStart: Long): Boolean = request(EngineProtocol.OPEN_SESSION,
        Bundle().apply { putLong("peer", peerUid); putLong("connectingStart", connectingStart) }).getBoolean("ok")
    internal fun beginIntroduction(peerUid: Long, connectingStart: Long): Boolean = request(EngineProtocol.BEGIN_INTRODUCTION,
        Bundle().apply { putLong("peer", peerUid); putLong("connectingStart", connectingStart) }).getBoolean("ok")
    internal fun transportIoReady(): Int = request(EngineProtocol.TRANSPORT_IO_READY).getInt("state")
    internal fun userSyncLab(start: Boolean): Int = request(EngineProtocol.LAB_USER_SYNC,
        Bundle().apply { putBoolean("start", start) }).getInt("state", -1)
    internal fun contextProbeLab(): Int = request(EngineProtocol.LAB_CONTEXT_PROBE).getInt("state", -1)
    internal fun bindLoginUidLab(): Int = request(EngineProtocol.LAB_BIND_LOGIN_UID).getInt("state", -1)
    internal fun matchResourcesLab(): Int = request(EngineProtocol.LAB_MATCH_RESOURCES).getInt("state", -1)
    internal fun matchContextLab(input: ByteArray): Long = request(EngineProtocol.LAB_MATCH_CONTEXT,
        Bundle().apply { putByteArray("input", input) }).getLong("state", -100L)
    internal fun matchRulesLab(input: ByteArray): Long = request(EngineProtocol.LAB_MATCH_RULES,
        Bundle().apply { putByteArray("input", input) }).getLong("state", -100L)
    internal fun settingsSyncLab(start: Boolean): Int = request(EngineProtocol.LAB_SETTINGS_SYNC,
        Bundle().apply { putBoolean("start", start) }).getInt("state", -1)
    internal fun matchReportingLab(start: Boolean): Int = request(EngineProtocol.LAB_MATCH_REPORTING,
        Bundle().apply { putBoolean("start", start) }).getInt("state", -1)
    internal fun preMenuLab(start: Boolean): Int = request(EngineProtocol.LAB_PRE_MENU,
        Bundle().apply { putBoolean("start", start) }).getInt("state", -1)
    internal fun previewLab(diagnostics: Boolean): Long = request(EngineProtocol.LAB_PREVIEW,
        Bundle().apply { putBoolean("diagnostics", diagnostics) }).getLong("state", -1L)
    internal fun introLab(diagnostics: Boolean, startPitch: Boolean = false): Long =
        request(EngineProtocol.LAB_INTRO, Bundle().apply {
            putBoolean("diagnostics", diagnostics)
            putBoolean("startPitch", startPitch)
        }).getLong("state", -1L)
    internal fun passLab(down: Boolean): Boolean = request(EngineProtocol.LAB_PASS,
        Bundle().apply { putBoolean("down", down) }).getBoolean("ok")
    internal fun databaseDiagnosticsLab(): String = request(EngineProtocol.LAB_DATABASE_DIAGNOSTICS)
        .getString("details").orEmpty()
    internal fun configureServerSettings(settings: MatchServerSettings): Boolean = request(EngineProtocol.SERVER_SETTINGS,
        Bundle().apply {
            putBoolean("revisionCheck", settings.revisionCheck)
            putString("protocolOptions", settings.protocolOptions)
            putString("onlineOptions", settings.onlineOptions)
            putIntArray("slowdownThresholds", settings.slowdownThresholds.toIntArray())
        }).getBoolean("ok")
    internal fun configureTurn(input: ByteArray): Boolean = request(EngineProtocol.CONFIGURE_TURN,
        Bundle().apply { putByteArray("input", input) }).getBoolean("ok")
    internal fun verifySavedDatabase(): Boolean =
        request(EngineProtocol.VERIFY_SAVED_DATABASE).getBoolean("ok")
    internal fun turnRequest(): ByteArray = requireNotNull(
        request(EngineProtocol.TURN_REQUEST).getByteArray("request")) { "The engine's transport account parameters are unavailable" }
    internal fun turnAddress(): ByteArray? = request(EngineProtocol.TURN_ADDRESS).getByteArray("address")
    internal fun peerTurnAddress(address: ByteArray): Boolean = request(EngineProtocol.PEER_TURN_ADDRESS,
        Bundle().apply { putByteArray("address", address) }).getBoolean("ok")
    fun check(): Long = if (!isReady) 0 else runCatching { request(EngineProtocol.CHECK).getLong("verdict") }.getOrDefault(0)
    fun setupMatch(peer: Long, gameId: Long, sid: String, squad: ByteArray, roomRules: ByteArray): Boolean {
        val installation = engineInstallation ?: return false
        val protocol = GateProtocol.forGameVersionOrNull(installation.versionName) ?: return false
        val owner = context ?: return false
        return request(EngineProtocol.SETUP_MATCH, Bundle().apply {
            putBoolean("detailedChecks", BotHeapRecording.enabledForRooms(owner))
            putBoolean("reduceBackgroundWork", MatchWork.reduced(owner))
            val privateBot = com.peerlink.app.BuildConfig.UPDATED_ENGINE_ROOM_LAB &&
                installation.versionName == GameDatabaseSchema.CURRENT_VERSION && BotRendering.headless(owner)
            putBoolean("extraSetupTime", com.peerlink.app.BuildConfig.UPDATED_ENGINE_ROOM_LAB &&
                installation.versionName == GameDatabaseSchema.CURRENT_VERSION && MatchWork.extraSetupTime(owner))
            val trimMedia = privateBot && MatchWork.trimMedia(owner)
            putBoolean("trimMedia", trimMedia)
            // Avoid a simultaneous change to CPU weights during the media comparison.
            putBoolean("balanceWorkers", privateBot && MatchWork.balance(owner))
            putBoolean("skipPitch", installation.versionName == GameDatabaseSchema.CURRENT_VERSION && BotRendering.skipPitch(owner))
            putLong("peer", peer); putLong("gameId", gameId); putString("sid", sid)
            putString("keyword", GateCodec.sKeyword(protocol.clientVersion, protocol.build)); putByteArray("squad", squad)
            putByteArray("roomRules", roomRules)
        }, 60).getBoolean("ok")
    }
    fun prepareChannels(peer: Long, squad: ByteArray, homeUid: Long = ownerUid): Boolean = request(EngineProtocol.PREPARE_CHANNELS,
        Bundle().apply { putLong("peer", peer); putLong("homeUid", homeUid); putByteArray("squad", squad) }, 60).getBoolean("ok")
    fun snapshot(): EngineSnapshot = EngineSnapshot(request(EngineProtocol.SNAPSHOT).getLongArray("state") ?: LongArray(19))
    internal fun loadingDiagnostics(): String = request(EngineProtocol.LOADING_DIAGNOSTICS).getString("details").orEmpty()
    fun startInputTest(controllerAllowed: Boolean, automatic: Boolean = true): Boolean = request(EngineProtocol.START_TEST,
        Bundle().apply {
            putBoolean("controllerAllowed", controllerAllowed)
            putBoolean("automatic", automatic)
        }).getBoolean("ok")
    fun pass(): Boolean = request(EngineProtocol.PASS).getBoolean("ok")
    internal fun probeController(): Boolean = request(EngineProtocol.PROBE_CONTROLLER).getBoolean("ok")
    internal fun probeHeapRecording(pid: Int): Boolean =
        isReady && pid > 0 && pid == enginePid && request(EngineProtocol.HEAP_RECORDING_PROBE,
            Bundle().apply { putInt("pid", pid) }, timeout = 3).getBoolean("ok")
    internal fun probePreviewCallback(): Boolean = request(EngineProtocol.PROBE_PREVIEW).getBoolean("ok")
    internal fun observeLateForward(ctx: Context, received: Long, sent: Long, senderTid: Int) {
        val match = lateForwards.late(received, sent, System.nanoTime()) ?: return
        if (roundEnd(match.pid) == null && stopRequestedAt == 0L) {
            val detail = "senderTid=$senderTid forwardUs=${(sent - received) / 1000} sentMonoNs=$sent"
            BotMatchDiagnostics.captureLateForwards(ctx, match.pid, match.gameTid, detail) {
                lateForwards.startFailed(match, System.nanoTime())
            }
        }
    }

    internal fun needsResultCheck(pid: Int) = pid > 0 && checkResultPid == pid
    internal fun isPitchLoaded(pid: Int) = pid > 0 && pitchLoadedPid == pid
    internal fun isPlaying(pid: Int) = pid > 0 && playingEngine.value == pid
    internal suspend fun awaitKickoffTransition(pid: Int) { kickoffTransitionEngine.first { it == pid && pid > 0 } }
    internal suspend fun awaitGameplay(pid: Int) { playingEngine.first { it == pid && pid > 0 } }

    internal fun roundEnd(pid: Int): RoomRoundEnd? = when {
        !isReady || enginePid != pid -> RoomRoundEnd.ENGINE_STOPPED
        else -> lastRoundEnd?.takeIf { it.first == pid }?.second
    }

    /** Wait for this private process to exit before binding a fresh engine in the same room. */
    internal fun finishRound(reason: String = "room_rematch"): Unit = synchronized(preparation) {
        val binder = service?.binder ?: return
        val exited = CountDownLatch(1)
        val death = IBinder.DeathRecipient { exited.countDown() }
        val linked = try { binder.linkToDeath(death, 0); true } catch (_: DeadObjectException) { false }
        try {
            stop(reason)
            if (linked && binder.isBinderAlive && !exited.await(15, TimeUnit.SECONDS)) {
                throw EngineBridge.InstallationUnavailable("The previous bot engine is still closing.")
            }
        } finally {
            if (linked) runCatching { binder.unlinkToDeath(death, 0) }
        }
    }

    fun stop(reason: String = "engine_host_stop") = synchronized(preparation) {
        context?.let { owner ->
            if (BotHeapRecording.observing(enginePid)) BotHeapRecording.completed(owner, enginePid, "bot_stopped")
            BotMatchDiagnostics.completed(owner, enginePid, "bot_stopped")
        }
        stopRequestedAt = SystemClock.elapsedRealtime()
        matchInProgress.value = false
        AppState.appendLog("[BOT-DIAG] PEERLINK_STOP component=engine_host reason=$reason observedAtMs=$stopRequestedAt")
        PeerSlot.logFlow("engine_host_stop")
        runCatching { request(EngineProtocol.STOP) }
        isReady = false
        engineInstallation = null
        savedDatabaseSha256 = null
        ownerUid = 0
        releaseService()
    }
}

internal object EngineProtocol {
    const val PREPARE = 1
    const val PEER_RECORD = 2
    const val SET_PEERS = 3
    const val OPEN_SESSION = 4
    const val CHECK = 5
    const val SETUP_MATCH = 6
    const val SNAPSHOT = 7
    const val START_TEST = 8
    const val PASS = 9
    const val STOP = 10
    const val PROBE_CONTROLLER = 11
    const val PREPARE_CHANNELS = 12
    const val CONFIGURE_TURN = 13
    const val TURN_ADDRESS = 14
    const val PEER_TURN_ADDRESS = 15
    const val TURN_REQUEST = 16
    const val BEGIN_INTRODUCTION = 17
    const val TRANSPORT_IO_READY = 18
    const val SERVER_SETTINGS = 19
    const val LOADING_DIAGNOSTICS = 20
    const val PROBE_PREVIEW = 21
    const val PROCESS_INFO = 22
    const val HEAP_RECORDING_PROBE = 23
    const val VERIFY_SAVED_DATABASE = 24
    const val STATUS = 100
    const val LAB_USER_SYNC = 25
    const val LAB_CONTEXT_PROBE = 26
    const val LAB_BIND_LOGIN_UID = 27
    const val LAB_MATCH_RESOURCES = 28
    const val LAB_MATCH_CONTEXT = 29
    const val LAB_MATCH_RULES = 30
    const val LAB_SETTINGS_SYNC = 31
    const val LAB_MATCH_REPORTING = 32
    const val LAB_PRE_MENU = 33
    const val LAB_DATABASE_DIAGNOSTICS = 34
    const val LAB_PREVIEW = 35
    const val LAB_INTRO = 36
    const val LAB_PASS = 37
    const val ROOM_OCCUPANCY = 38
    const val LAB_PRE_ACCOUNT_HOST = 39
    const val NATIVE_STATE = 101
    const val DIAGNOSTIC = 102
    const val ROUND_ENDED = 103
    const val CPU_WAIT = 104
    const val PRE_KICKOFF = 105
}

data class EngineSnapshot(val values: LongArray) {
    private fun field(index: Int) = values.getOrElse(index) { 0 }
    internal val roundEnd: RoomRoundEnd? get() = when {
        field(34) == 1L -> RoomRoundEnd.RESULT
        nativeFailed -> RoomRoundEnd.DISCONNECTED
        else -> null
    }
    internal fun needsResultCheck(played: Boolean, previousFrame: Long) =
        played && !matchAtBreak && (!matchConstructed || commandFrame > 0 && commandFrame == previousFrame)

    val sessionConnected get() = field(2) == 4L
    // The configured TURN session owns its connection verdict. The NTL
    // fallback uses the separate original SDK verdict as well.
    val transportConnected get() = sessionConnected && (field(21) == 2L || field(1) == 1L)
    val configuredTurnTransport get() = field(21) == 2L
    val connected get() = sessionConnected && field(3) == 4L && field(4) == 4L
    val metadataReady get() = field(5) == 5L && field(6) == 1L && field(7) == 0L
    val matchConstructed get() = field(8) == 17L && field(9) == 54L && field(10) == 22L
    // A connected room can spend time waiting for team setup at 60 Hz.
    // A new engine owns every round. Never count breaks as setup.
    internal fun waitingForSetup(played: Boolean, terminal: Boolean): Boolean =
        !played && !terminal && values.size >= 35 && roundEnd == null && connected && metadataReady &&
            field(8) == 0L && commandFrame == 0L && !simulationInputReady

    internal fun needsMatchCpu(played: Boolean, terminal: Boolean): Boolean =
        !terminal && roundEnd == null && (matchConstructed || played && connected)
    internal fun needsMatchHints(played: Boolean, terminal: Boolean): Boolean =
        connected && (played || commandFrame > 0) && needsMatchCpu(played, terminal)
    val matchAtBreak get() = connected && field(8) == 21L && field(9) == 54L && field(10) == 22L
    val halftimeMenu get() = field(32).toInt()
    val halftimeCanConfirm get() = matchAtBreak && (halftimeMenu == 3 || halftimeMenu == 5)
    val halftimeView get() = when (halftimeMenu) {
        1 -> "match_idle"
        2 -> "halftime_menu_loading"
        3 -> "halftime_waiting_for_input"
        4 -> "halftime_finishing"
        5 -> "halftime_menu_open"
        6 -> "halftime_time_up_demo"
        else -> "unknown"
    }
    val ballOnPitch get() = field(11) == 1L
    val simulationInputReady get() = field(29) == 1L
    val canControlMatch get() = connected && matchConstructed && ballOnPitch && field(16) == 1L &&
        (field(17) == 1L || field(17) == -1L)
    val canTestPass get() = canControlMatch && simulationInputReady
    val memoryMiB get() = if (field(18) < 0) -1L else field(18) / 1024
    val matchDataHandlerPresent get() = field(19) == 1L
    val ballSpeedMmPerSecond get() = field(15)
    val commandFrame get() = field(30)
    val hostsRoom get() = field(31) == 1L
    val ballStationaryAtCentre get() = ballOnPitch && field(12) in -800L..800L &&
        field(13) in 0L..600L && field(14) in -800L..800L && ballSpeedMmPerSecond < 450L
    fun status(afterKickoff: Boolean = false): String = when {
        nativeFailed -> "Bot connection failed: $nativeFailureReason"
        afterKickoff && matchAtBreak && halftimeMenu in 1..2 -> "Halftime — waiting for the bot’s halftime menu"
        afterKickoff && matchAtBreak && halftimeMenu == 6 -> "Halftime — finishing the first-half presentation"
        afterKickoff && matchAtBreak && halftimeMenu == 4 -> "Halftime — waiting for the second half"
        afterKickoff && matchAtBreak -> "Match paused — waiting for play to resume"
        afterKickoff && !matchConstructed -> "Match play has stopped — waiting for the result"
        !sessionConnected -> "Connecting to your game"
        !connected -> "Peer link connected — opening match-data channels"
        !metadataReady -> "Connected — exchanging teams"
        !matchConstructed -> "Loading the match — continue in eFootball when ready"
        !ballOnPitch -> "Match loaded — waiting for play to resume"
        !afterKickoff && !simulationInputReady -> "Waiting for the match to be ready"
        else -> "Match in progress"
    }
}
