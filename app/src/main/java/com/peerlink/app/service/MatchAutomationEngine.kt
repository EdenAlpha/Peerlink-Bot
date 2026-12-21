package com.peerlink.app.service

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import com.peerlink.app.core.AppState
import com.peerlink.app.core.MatchPhase
import com.peerlink.app.core.MatchTracker
import com.peerlink.app.godmode.PrimeClient
import com.peerlink.app.tunnel.NativeBackendStats
import com.peerlink.app.tunnel.PassthroughRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections
import kotlin.math.roundToInt

/** Wi-Fi result capture. Traffic can open a screen check, never award a result.
 * Roles must be locked. Automatic confirmation requires two matching final
 * statistics boards and eFootball in the foreground. Manual FT stays available.
 */
internal object MatchAutomationEngine : MatchControlChannel.Listener {
    private const val EFOOTBALL_PACKAGE = PeerLinkVpnService.EFOOTBALL_PACKAGE

    private const val SIDE_PROMPT_PACKET_THRESHOLD = 200L
    private const val GAMEPLAY_PPS_MIN = 22
    private const val GAMEPLAY_PPS_MAX = 27

    private const val GAMEPLAY_ARM_SAMPLES = 15
    private const val CAPTURE_INTERVAL_MS = 250L        // 4 fps
    private const val DISCONNECT_CONFIRM_MS = 135_000L
    private const val REMATCH_MIN_GAP_MS = 20_000L

    private enum class PpsDirection { OUTBOUND, INBOUND }
    private enum class Topology { HOTSPOT_OWNER, WIFI_CLIENT, UNKNOWN }

    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // One capture in flight, plus at most one result reader. Neither runs
    // on the tunnel, main thread or the backend statistics callback.
    private fun background(name: String) = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
        Thread({
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
            task.run()
        }, name).apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val screens = background("pl-screen")
    private val results = background("pl-results")
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var appContext: Context? = null
    @Volatile private var started = false

    private var lastStats: NativeBackendStats? = null
    private var lastStatsAtMs = 0L
    private var stunSeen = false

    // ── Semi-automatic H/A suggestion state ──────────────────────────────
    // Rule: room creator is always Home. Each phone timestamps its first
    // Konami matchmaking STUN burst (wall clock), the times cross over the
    // control channel, and SideSuggestion decides. Advisory only: the card
    // is shown, the human taps (or holds to flip); nothing locks alone.
    private var localFirstStunMs = 0L
    private var peerFirstStunMs = 0L
    private var lastStunCountSeen = 0L
    private var lastStunChangeAtMs = 0L
    private var suggestionSwapped = false
    private var pendingSuggestionConfirm = false

    /** A fresh connectivity check can happen more than once for the same room. */
    private const val STUN_BURST_QUIET_MS = 10_000L
    private var sideSelectionStarted = false

    private var ppsDirection: PpsDirection? = null
    private var gameplayT0Ms = 0L
    private var gameplayBandHits = 0
    private var captureArmed = false
    private var currentPps = 0

    private var resultWindow = ResultWindow()
    private var newRoomSeen = false
    private var autoEnabled = false
    private var openingFlow = 0
    private var kickoff = VisibleKickoff()
    private var opening: RoomOpening? = null
    private var roomEvidence = RoomEvidence()
    private var roomWatch: Job? = null
    private var setupReturn = SetupReturn()
    private var setupProbe = false
    private var roomPacketBase = 0L

    private var localSide: MatchControlChannel.Side? = null
    private var localSideConfirmed = false
    private var peerSide: MatchControlChannel.Side? = null
    private var peerSideConfirmed = false
    private var rolesLocked = false

    private var captureJob: Job? = null
    private var sessionGeneration = 0L
    private var captureGeneration = 0L
    private val manualCaptureBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    private var lastAutoCandidate: PrimeScreenScoreDetector.Score? = null
    private var autoCandidateHits = 0

    private var captureMode: ResultWindow.Cue? = null

    private var lowFlowSinceMs = 0L
    private var disconnectResolved = false

    private var scoreConfirmed = false
    private var scoreConfirmedAtMs = 0L
    private var rematchNormalSamples = 0

    fun start(context: Context) {
        synchronized(lock) {
            appContext = context.applicationContext
            started = true
            val prefs = context.getSharedPreferences("peerlink_prefs", Context.MODE_PRIVATE)
            // A prior network-only opt-in did not authorize lobby/clock images.
            autoEnabled = AppState.isGodModeActive.get() && prefs.getBoolean(OpeningRoles.ENABLED, false) &&
                !prefs.getBoolean(OpeningRoles.NETWORK_ONLY, false) &&
                (AppState.activeTransportMode.get() == "wifi_udp" ||
                    (AppState.activeTransportMode.get() == "none" && AppState.connectionMode == "hotspot"))
            resetSessionLocked()
            startRoomWatchLocked()
        }
        MatchControlChannel.start(this)
        MatchMarkerOverlay.setWaiting()
        MatchMarkerOverlay.show(context)
        ScoreCaptureDump.init(context)
        AppState.appendLog("[MATCH-AUTO] Started screenReader=$autoEnabled, 22-27pps, result requires H/A lock")
    }

    fun stop() {
        val job = synchronized(lock) {
            started = false
            stopRoomWatchLocked()
            opening = null
            appContext = null
            captureJob.also { captureJob = null }
        }
        job?.cancel()
        MatchControlChannel.stop()
    }

    /** Called once per native backend stats poll (normally ~1 Hz). */
    fun onNativeStats(stats: NativeBackendStats) {
        if (!started) return
        val now = SystemClock.elapsedRealtime()

        var startSidePrompt = false
        var detectTopology = false
        var openingMessage: RoomExchange.Message? = null
        var automaticLock = false
        var resolveDisconnect = false
        var resetRematch = false
        var startProducer = false
        var logT0: String? = null
        var logCapture: String? = null
        var noteCliff = false
        var sendStunTime = false
        var localStunLog: String? = null

        synchronized(lock) {
            if (!started) return
            val previous = lastStats
            val previousAt = lastStatsAtMs
            lastStats = stats
            lastStatsAtMs = now
            stunSeen = stunSeen || stats.stunInterceptedIpv4 > 0L || stats.stunInterceptedIpv6 > 0L

            // Legacy manual suggestions only. Screen sessions never exchange timing guesses.
            val stunCount = stats.stunInterceptedIpv4 + stats.stunInterceptedIpv6
            if (stunCount > lastStunCountSeen) {
                val freshBurst = lastStunCountSeen == 0L ||
                    now - lastStunChangeAtMs >= STUN_BURST_QUIET_MS
                lastStunCountSeen = stunCount
                lastStunChangeAtMs = now
                if (freshBurst && !autoEnabled) {
                    localFirstStunMs = System.currentTimeMillis()
                    sendStunTime = true
                    localStunLog = "[MATCH-ROLE] Local matchmaking call recorded (t=$localFirstStunMs)"
                }
            }

            // Use sustained play only to switch readers. A packet pattern
            // cannot determine Home or Away. Some Wi-Fi paths have no STUN.
            if (autoEnabled && !sideSelectionStarted && previous != null && now > previousAt) {
                val dt = now - previousAt
                val outRate = normalizePps(stats.tunnelOutPackets - previous.tunnelOutPackets, dt)
                val inRate = normalizePps(stats.tunnelInPackets - previous.tunnelInPackets, dt)
                openingFlow = if (outRate in GAMEPLAY_PPS_MIN..GAMEPLAY_PPS_MAX ||
                    inRate in GAMEPLAY_PPS_MIN..GAMEPLAY_PPS_MAX) openingFlow+1 else 0
            }
            val hud = autoEnabled && kickoff.seen(now)
            val prepared = if (autoEnabled) openingFlow >= 2 || hud else stunSeen
            if (!sideSelectionStarted && prepared &&
                stats.totalTunneledPackets - roomPacketBase >= SIDE_PROMPT_PACKET_THRESHOLD) {
                sideSelectionStarted = true
                startSidePrompt = !beginOpeningLocked(stats, now)
                detectTopology = true
                sendStunTime = !autoEnabled
            }

            opening?.let { attempt ->
                val exchange = attempt.exchange
                val expired = attempt.expired(now)
                val conflict = exchange?.conflict == true
                if (expired || conflict || !stats.backendRunning) {
                    cancelOpeningLocked()
                    if (!rolesLocked) {
                        startSidePrompt = true
                        AppState.appendLog("[MATCH-ROLE] Room check failed conflict=$conflict expired=$expired missingScreen=${exchange == null}, confirm manually")
                    }
                } else if (exchange != null) {
                    // Continue echoing after locking so a lost response doesn't
                    // leave the other player waiting for our confirmation.
                    openingMessage = exchange.outgoing()
                    val agreed = exchange.confirmed
                    if (agreed != null && !rolesLocked && !scoreConfirmed) {
                        localSide = agreed
                        peerSide = agreed.opposite()
                        localSideConfirmed = true
                        peerSideConfirmed = true
                        automaticLock = maybeLockRolesLocked()
                    }
                }
            }

            if (previous == null || previousAt <= 0L || now <= previousAt) return@synchronized
            val dt = (now - previousAt).coerceAtLeast(1L)
            val outPps = normalizePps(stats.tunnelOutPackets - previous.tunnelOutPackets, dt)
            val inPps = normalizePps(stats.tunnelInPackets - previous.tunnelInPackets, dt)

            if (scoreConfirmed) {
                // A result menu can keep both 27 Hz streams alive, even for a
                // minute. Require a new setup or break before offering sides again.
                if (maxOf(outPps, inPps) < 9 || (stats.smallGamePackets - previous.smallGamePackets >= 15 &&
                        stats.closingOutMs == previous.closingOutMs && stats.closingInMs == previous.closingInMs)) {
                    newRoomSeen = true
                }
                if ((newRoomSeen || hud) && now - scoreConfirmedAtMs >= REMATCH_MIN_GAP_MS &&
                    (hud || minOf(outPps, inPps) >= GAMEPLAY_PPS_MIN && maxOf(outPps, inPps) <= 32)) {
                    rematchNormalSamples++
                    if (rematchNormalSamples >= 2) resetRematch = true
                } else {
                    rematchNormalSamples = 0
                }
                return@synchronized
            }

            if (autoEnabled && sideSelectionStarted && !captureArmed) {
                val probe = setupReturn.sample(now, stats.backendRunning && !disconnectResolved, outPps, inPps)
                if (probe && !setupProbe) startRoomWatchLocked(probe = true)
                if (!probe && setupProbe) stopRoomWatchLocked()
                if (probe && setupReturn.verified()) {
                    // The players backed out before sustained kickoff. Keep the
                    // new evidence, discard old tickets and count only new packets.
                    resetSessionLocked()
                    setupProbe = false
                    roomPacketBase = stats.totalTunneledPackets
                    lastStats = stats
                    lastStatsAtMs = now
                    lastStunCountSeen = stunCount
                    stunSeen = stunCount > 0
                    MatchTracker.returnFromSetup()
                    MatchMarkerOverlay.setWaiting()
                    AppState.appendLog("[MATCH-ROLE] Confirmed return to room before kickoff, checking sides again")
                    return
                }
            }

            if (gameplayT0Ms == 0L) {
                // Do not let unrelated pre-game/passthrough traffic define the
                // match clock. T0 can only be established after the Wi-Fi
                // session has crossed the 200-tunneled-packet preparation gate.
                if (!sideSelectionStarted) return@synchronized
                ppsDirection = when {
                    outPps in GAMEPLAY_PPS_MIN..GAMEPLAY_PPS_MAX -> PpsDirection.OUTBOUND
                    inPps in GAMEPLAY_PPS_MIN..GAMEPLAY_PPS_MAX -> PpsDirection.INBOUND
                    hud -> if (outPps >= inPps) PpsDirection.OUTBOUND else PpsDirection.INBOUND
                    else -> null
                }
                if (ppsDirection != null) {
                    gameplayT0Ms = now
                    currentPps = ppsFor(ppsDirection!!, outPps, inPps)
                    MatchTracker.markGameplayStarted()
                    logT0 = "[MATCH-AUTO] GAMEPLAY_T0 detected pps=$currentPps direction=${ppsDirection!!.name} out=$outPps in=$inPps"
                }
                return@synchronized
            }

            val signal = ppsFor(ppsDirection ?: PpsDirection.OUTBOUND, outPps, inPps)
            currentPps = signal
            if (signal in GAMEPLAY_PPS_MIN..GAMEPLAY_PPS_MAX) {
                gameplayBandHits++
                if (!captureArmed && gameplayBandHits >= GAMEPLAY_ARM_SAMPLES) {
                    captureArmed = true
                    logT0 = "[MATCH-AUTO] Capture armed after ${gameplayBandHits}s of 22-27pps kickoff flow"
                }
            }

            val visual = autoEnabled && !setupProbe && rolesLocked && stats.backendRunning
            if (visual || captureArmed && rolesLocked && stats.backendRunning) {
                val next = if (visual) ResultWindow.Cue.SCREEN else resultWindow.update(now, stats, outPps, inPps)
                if (visual && captureJob == null) startProducer = true
                if (next != captureMode) {
                    val previousCue = captureMode
                    if (next == null) {
                        endModeLocked()
                    } else {
                        captureMode = next
                        startProducer = true
                        noteCliff = next == ResultWindow.Cue.BOTH_QUIET
                    }
                    logCapture = "[MATCH-CAP ] cue=$previousCue->$next out=$outPps in=$inPps " +
                        "phaseMs=${stats.phaseOutMs}/${stats.phaseInMs} closeMs=${stats.closingOutMs}/${stats.closingInMs}"
                }
            } else if (captureMode != null) {
                endModeLocked()
                resultWindow = ResultWindow()
            }
            // A screen check cannot decide or accelerate disconnect handling.
            if (signal < GAMEPLAY_PPS_MIN && (captureMode == null || captureMode == ResultWindow.Cue.SCREEN)) {
                if (lowFlowSinceMs == 0L) lowFlowSinceMs = now
                if (!disconnectResolved && now - lowFlowSinceMs >= DISCONNECT_CONFIRM_MS) {
                    disconnectResolved = true
                    resolveDisconnect = true
                }
            } else {
                lowFlowSinceMs = 0L
            }
        }

        logT0?.let {
            AppState.appendLog(it)
            PassthroughRecorder.note("T0 pps=$currentPps")
        }
        if (noteCliff) PassthroughRecorder.note("0pps_cliff")
        logCapture?.let { AppState.appendLog(it) }
        if (startProducer) startProducerIfIdle()
        localStunLog?.let { AppState.appendLog(it) }
        if (sendStunTime) {
            val t = synchronized(lock) { localFirstStunMs }
            if (t > 0L) MatchControlChannel.sendStunTime(t)
            refreshSuggestion()
        }
        openingMessage?.let { MatchControlChannel.sendRoom(it) }
        if (automaticLock) {
            AppState.appendLog("[MATCH-ROLE] Room evidence agreed by both phones")
            onRolesLocked()
        }
        if (startSidePrompt) {
            MatchMarkerOverlay.beginSideSelection()
            refreshSuggestion()
        }
        if (detectTopology) scope.launch { detectAndAdvertiseTopology() }
        if (resolveDisconnect) scope.launch { resolveSustainedDisconnect() }
        if (resetRematch) resetForRematch()
    }

    // A pause, lost connection or unverified score must never buzz as full time.
    private fun vibrateFullTimeMarker(reason: String) {
        val context = appContext ?: return
        val effect = longArrayOf(0, 70, 110, 70)
        val done = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                val manager = context.getSystemService(android.content.Context.VIBRATOR_MANAGER_SERVICE)
                    as? android.os.VibratorManager
                manager?.defaultVibrator?.vibrate(android.os.VibrationEffect.createWaveform(effect, -1))
            } else {
                @Suppress("DEPRECATION")
                (context.getSystemService(android.content.Context.VIBRATOR_SERVICE) as? android.os.Vibrator)
                    ?.vibrate(android.os.VibrationEffect.createWaveform(effect, -1))
            }
        }.isSuccess
        if (done) AppState.appendLog("[MATCH-CAP ] haptic marker $reason (vibrated)")
    }

    /** Must be called outside [lock] after a mode was entered. */
    private fun startProducerIfIdle() {
        val should = synchronized(lock) { captureMode != null && captureJob == null }
        if (should) startAutoCapture()
    }

    private fun endModeLocked() {
        captureMode = null
        captureGeneration++   // invalidates any running producer
        captureJob?.cancel()
        captureJob = null
    }

    /** Only the lobby is sampled, off the tunnel and main threads. Replace the
     * accumulator on each attempt so late results cannot enter a later match. */
    private fun startRoomWatchLocked(probe: Boolean = false) {
        stopRoomWatchLocked()
        if (!autoEnabled || !started) return
        val target = roomEvidence
        setupProbe = probe
        kickoff = VisibleKickoff()
        AppState.appendLog("[MATCH-ROLE] Automatic Wi-Fi room check active setupProbe=$probe")
        roomWatch = scope.launch(screens) {
            val watch = RoomWatch()
            PrimeClient.isAlive()
            while (isActive) {
                val wait = synchronized(lock) {
                    if (!isActive || !started || roomEvidence !== target) return@launch
                    val now = SystemClock.elapsedRealtime()
                    val pending = opening?.takeIf { it.waitingForRead }
                    if (pending?.expired(now) == true) return@launch
                    watch.delayMs(now)
                }
                if (wait > 0L) {
                    delay(wait)
                    continue
                }
                if (!AppState.isGodModeActive.get()) {
                    delay(1_000L)
                    continue
                }
                val began = SystemClock.elapsedRealtime()
                val observed = try { RoomCapture.read() } catch (_: Exception) { null }
                val reading = observed?.room
                synchronized(lock) {
                    if (!isActive || !started || roomEvidence !== target) return@launch
                    val now = SystemClock.elapsedRealtime()
                    val pending = opening?.takeIf { it.waitingForRead }
                    if (pending?.expired(now) == true) return@launch
                    kickoff.observe(observed?.minute, now)
                    if (reading == null) target.missedFrame() else target.record(reading, now)
                    if (scoreConfirmed && target.proof(now) != null) newRoomSeen = true
                    if (setupProbe) setupReturn.picture(reading, now)
                    if (pending != null && pending.finishRead(target.proof(now), now)) {
                        AppState.appendLog("[MATCH-ROLE] Recovered late room evidence after ${now - pending.started}ms ${target.summary()}")
                        stopRoomWatchLocked()
                        return@launch
                    }
                    watch.finished(began, now, reading != null)
                }
            }
        }
    }

    private fun cancelOpeningLocked() {
        if (opening?.waitingForRead == true) stopRoomWatchLocked()
        opening = null
    }

    private fun stopRoomWatchLocked() {
        if (opening?.waitingForRead == true) opening = null
        roomWatch?.cancel()
        roomWatch = null
        setupProbe = false
        roomEvidence = RoomEvidence()
    }

    private fun beginOpeningLocked(stats: NativeBackendStats, now: Long): Boolean {
        val evidence = roomEvidence
        if (!autoEnabled || !stats.backendRunning) {
            stopRoomWatchLocked()
            return false
        }
        val proof = evidence.proof(now)
        val retry = proof == null && !evidence.conflict && roomWatch?.isActive == true
        if (!retry) stopRoomWatchLocked()
        AppState.appendLog("[MATCH-ROLE] Screen evidence ${evidence.summary()}")
        if (proof == null && !retry) {
            AppState.appendLog("[MATCH-ROLE] No verified room evidence, confirm manually")
            return false
        }
        opening = RoomOpening(now, proof)
        if (proof == null) {
            AppState.appendLog("[MATCH-ROLE] Waiting up to 3s for room evidence within the side check")
        } else {
            AppState.appendLog("[MATCH-ROLE] Checking room signal=${proof.signal} hasNumber=${proof.number != null}")
        }
        return true
    }

    override fun onPeerRoom(message: RoomExchange.Message) {
        synchronized(lock) {
            if (!started || scoreConfirmed || rolesLocked || !sideSelectionStarted || message.signal.network) return
            opening?.receive(message, SystemClock.elapsedRealtime())
        }
    }

    fun chooseLocalSide(side: MatchControlChannel.Side) {
        var conflict = false
        synchronized(lock) {
            if (!started || !sideSelectionStarted || scoreConfirmed || rolesLocked) return
            cancelOpeningLocked()
            localSide = side
            localSideConfirmed = false
            if (peerSide == side) conflict = true
        }
        if (conflict) {
            roleConflict("both selected ${side.wire}")
            return
        }
        MatchMarkerOverlay.showSelected(side)
        MatchControlChannel.sendRole(side, confirmed = false)
        AppState.appendLog("[MATCH-ROLE] Local tentative side=${side.name}")
    }

    fun confirmLocalSide(side: MatchControlChannel.Side) {
        var reject = false
        var conflict = false
        var lockedNow = false
        synchronized(lock) {
            if (!started || scoreConfirmed || rolesLocked || localSide != side) {
                reject = true
            } else if (peerSide == null) {
                reject = true
            } else if (peerSide == side) {
                conflict = true
            } else {
                localSideConfirmed = true
                lockedNow = maybeLockRolesLocked()
            }
        }
        when {
            conflict -> roleConflict("same-side confirmation")
            reject -> {
                MatchMarkerOverlay.rejectFeedback()
                // Re-advertise the tentative choice in case the peer missed it.
                synchronized(lock) { localSide }?.let { MatchControlChannel.sendRole(it, localSideConfirmed) }
            }
            else -> {
                MatchControlChannel.sendRole(side, confirmed = true)
                if (lockedNow) onRolesLocked() else AppState.appendLog("[MATCH-ROLE] Local ${side.name} confirmed; waiting for peer confirmation")
            }
        }
    }

    override fun onPeerRole(side: MatchControlChannel.Side, confirmed: Boolean) {
        var conflict = false
        var lockedNow = false
        synchronized(lock) {
            if (!started || !sideSelectionStarted || scoreConfirmed || rolesLocked) return
            if (opening != null) {
                cancelOpeningLocked()
                MatchMarkerOverlay.beginSideSelection()
            }
            peerSide = side
            peerSideConfirmed = confirmed
            if (localSide == side) conflict = true
            else lockedNow = maybeLockRolesLocked()
        }
        if (conflict) roleConflict("peer also selected ${side.name}")
        else if (lockedNow) onRolesLocked()
        else {
            // The human tapped our suggestion card; the confirm just needed
            // the peer's side to arrive. Completing it now still traces back
            // to that tap — no tap on this phone, no confirm.
            val confirmNow = synchronized(lock) {
                val mine = localSide
                pendingSuggestionConfirm && !rolesLocked && mine != null && peerSide == mine.opposite()
            }
            if (confirmNow) {
                AppState.appendLog("[MATCH-ROLE] Peer choice arrived — completing card-tap confirm")
                synchronized(lock) { localSide }?.let { confirmLocalSide(it) }
            }
        }
    }

    override fun onPeerRoleReset() {
        synchronized(lock) {
            if (!started || !sideSelectionStarted || scoreConfirmed || rolesLocked) return
            resetRolesLocked()
        }
        MatchMarkerOverlay.beginSideSelection()
        AppState.appendLog("[MATCH-ROLE] Peer requested H/A reset")
    }

    override fun onPeerTopology(topology: String) {
        synchronized(lock) {
            peerTopology = runCatching { Topology.valueOf(topology) }.getOrDefault(Topology.UNKNOWN)
        }
    }

    override fun onPeerForfeit(reason: String) {
        val shouldRecord = synchronized(lock) {
            if (!started || scoreConfirmed) false else {
                scoreConfirmed = true
                scoreConfirmedAtMs = SystemClock.elapsedRealtime()
                startRoomWatchLocked()
                endModeLocked()
                true
            }
        }
        if (!shouldRecord) return
        MatchTracker.confirmForfeit(localPlayerLost = false, reason = "peer:$reason")
        MatchMarkerOverlay.setWaiting()
        AppState.appendLog("[MATCH-AUTO] Peer forfeit received reason=$reason -> local 3-0")
    }

    override fun onPeerStunTime(epochMs: Long) {
        synchronized(lock) {
            if (!started || autoEnabled || epochMs <= 0L) return
            peerFirstStunMs = epochMs
        }
        refreshSuggestion()
        AppState.appendLog("[MATCH-ROLE] Peer matchmaking call time received (t=$epochMs)")
    }

    override fun onPeerSwap() {
        synchronized(lock) {
            if (!started) return
            // Idempotent on purpose: sendReliable delivers three copies and
            // both players may hold — one flip is always exactly one flip.
            suggestionSwapped = true
            pendingSuggestionConfirm = false
        }
        refreshSuggestion()
        AppState.appendLog("[MATCH-ROLE] Peer swapped the suggestion — both sides flip")
    }

    /** Recompute from the exchanged times and publish to the overlay. */
    private fun refreshSuggestion() {
        var haveBoth = false
        var detail = ""
        val side = synchronized(lock) {
            haveBoth = localFirstStunMs > 0L && peerFirstStunMs > 0L
            if (haveBoth) {
                val gap = kotlin.math.abs(localFirstStunMs - peerFirstStunMs)
                detail = "gap=${gap / 1000}s swapped=$suggestionSwapped"
            }
            if (!started || scoreConfirmed || rolesLocked || !sideSelectionStarted || opening != null) {
                null
            } else {
                computeSuggestionLocked()
            }
        }
        if (side != null || haveBoth) {
            AppState.appendLog(
                "[MATCH-ROLE] Side suggestion ${side?.name ?: "none"} ($detail)",
            )
        }
        MatchMarkerOverlay.showSideSuggestion(side)
    }

    private fun computeSuggestionLocked(): MatchControlChannel.Side? =
        if (autoEnabled) null else SideSuggestion.compute(localFirstStunMs, peerFirstStunMs, suggestionSwapped)

    /**
     * Tap on the suggestion card: accept the suggested side in one step.
     * Locking still needs the peer's own tap — pendingSuggestionConfirm just
     * finishes the confirm the moment the peer's choice arrives, so a card is
     * never auto-locked without a human tap on BOTH phones.
     */
    fun acceptSideSuggestion() {
        val side = synchronized(lock) {
            if (!started || !sideSelectionStarted || scoreConfirmed || rolesLocked) return
            computeSuggestionLocked()
        } ?: return
        chooseLocalSide(side)
        var confirmNow = false
        synchronized(lock) {
            if (!scoreConfirmed && !rolesLocked && localSide == side) {
                pendingSuggestionConfirm = true
                confirmNow = peerSide != null
            }
        }
        AppState.appendLog("[MATCH-ROLE] Suggestion accepted: ${side.name}")
        if (confirmNow) confirmLocalSide(side)
    }

    /**
     * Hold on the suggestion card: the player disagrees — reset both phones
     * and flip the suggestion on both, so each side taps once again on the
     * opposite answer. Never flips alone: the SWAP message travels with the
     * RESET so the peer's card flips too.
     */
    fun swapSideSuggestion() {
        synchronized(lock) {
            if (!started || scoreConfirmed) return
            suggestionSwapped = true
            pendingSuggestionConfirm = false
            resetRolesLocked()
        }
        MatchControlChannel.sendReset()
        MatchControlChannel.sendSwap()
        refreshSuggestion()
        MatchMarkerOverlay.beginSideSelection()
        AppState.appendLog("[MATCH-ROLE] Suggestion hold — both sides flip, re-tap to lock")
    }

    fun manualFullTimeCapture() {
        val context = appContext ?: return
        val generation = synchronized(lock) {
            if (!started || !rolesLocked || scoreConfirmed || gameplayT0Ms <= 0L) return
            sessionGeneration
        }
        if (!manualCaptureBusy.compareAndSet(false, true)) return
        AppState.appendLog("[MATCH-FT  ] Manual FT tap")
        AppState.appendLog("[MATCH-FT  ] candidate=${confirmedCandidate()?.let { "${it.home}-${it.away}" } ?: "none"} hits=$autoCandidateHits")
        scope.launch {
            try {
                val candidate = confirmedCandidate()
                when (PrimeClient.isPackageForeground(EFOOTBALL_PACKAGE)) {
                    false -> {
                        if (candidate != null && commitDetectedScore(candidate, "manual-candidate", generation)) {
                            AppState.appendLog("[MATCH-FT  ] Confirmed toasted candidate ${candidate.home}-${candidate.away} after leaving eFootball")
                            return@launch
                        }
                        var forfeited = false
                        synchronized(lock) {
                            if (started && sessionGeneration == generation && !scoreConfirmed) {
                                forfeited = MatchTracker.confirmForfeit(
                                    localPlayerLost = true,
                                    reason = "invalid_manual_ft",
                                )
                                if (forfeited) {
                                    scoreConfirmed = true
                                    scoreConfirmedAtMs = SystemClock.elapsedRealtime()
                                    startRoomWatchLocked()
                                    MatchMarkerOverlay.setWaiting()
                                }
                            }
                        }
                        if (forfeited) {
                            MatchControlChannel.sendForfeit("invalid_manual_ft")
                            AppState.appendLog("[MATCH-FT  ] Invalid manual FT: eFootball was not foreground -> local 0-3")
                            main.post {
                                Toast.makeText(
                                    context,
                                    "Invalid FT claim. Match forfeited 0–3.",
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                        } else {
                            main.post { Toast.makeText(context, "Open eFootball and try FT again", Toast.LENGTH_SHORT).show() }
                        }
                        return@launch
                    }
                    null -> {
                        if (candidate != null && commitDetectedScore(candidate, "manual-candidate", generation)) return@launch
                        main.post { Toast.makeText(context, "Could not verify eFootball is foreground — try FT again", Toast.LENGTH_SHORT).show() }
                        return@launch
                    }
                    true -> Unit
                }

                val captured = PrimeScreenScoreDetector.captureScore(context)
                // A confirmed candidate (the same score read repeatedly on the
                // calibrated stats board) outranks a fresh read from an
                // uncalibrated surface. Menu and lobby screens have misread
                // digits before (e.g. "2-2" from a 1-1 result menu), so never
                // let a menu capture override board evidence.
                val score = when {
                    captured == null -> candidate
                    candidate == null -> captured
                    captured.source.contains("menu") && !candidate.source.contains("menu") -> {
                        AppState.appendLog(
                            "[MATCH-FT  ] menu read ${captured.home}-${captured.away} ignored; " +
                                "using board candidate ${candidate.home}-${candidate.away} (hits confirmed)"
                        )
                        candidate
                    }
                    else -> captured
                }
                AppState.appendLog(
                    "[MATCH-FT  ] foreground=true captured=${captured?.let { "${it.home}-${it.away}/${it.source}/final=${it.finalScreen}" } ?: "null"} " +
                        "candidate=${candidate?.let { "${it.home}-${it.away}" } ?: "none"} using=${if (captured != null) "new-photo" else if (candidate != null) "toasted-candidate" else "nothing"}"
                )
                if (score == null) {
                    // Never Toast on this path: eFootball is confirmed foreground
                    // above, so a system Toast is drawn straight onto the screen
                    // we read. It covered the bottom 3 rows (Interceptions,
                    // Tackles, Saves) of a captured stats board and cost 3 stat
                    // rows. The message is preserved in the log; feedback is the
                    // overlay's haptic, which occludes nothing.
                    AppState.appendLog("[MATCH-FT  ] Final score not visible — keep the result visible and retry")
                    MatchMarkerOverlay.rejectFeedback()
                    return@launch
                }
                val mode = if (captured != null) "manual" else "manual-candidate"
                if (!commitDetectedScore(score, mode, generation)) {
                    // Same occlusion rule as above: eFootball is foreground, so a
                    // Toast here would sit on the content the next read needs.
                    AppState.appendLog("[MATCH-FT  ] Score ${score.home}–${score.away} read but NOT saved — see match log")
                    MatchMarkerOverlay.conflictFeedback()
                }
            } finally {
                manualCaptureBusy.set(false)
            }
        }
    }

    private fun confirmedCandidate(): PrimeScreenScoreDetector.Score? = synchronized(lock) {
        val score = lastAutoCandidate
        if (score != null && autoCandidateHits >= 2) score else null
    }

    // The session and burst identifiers invalidate stale work after resets.
    private fun startAutoCapture() {
        val context = appContext ?: return
        val (generation, burst) = synchronized(lock) {
            if (captureMode == null || !rolesLocked) return
            if (!started || scoreConfirmed || captureJob != null) return
            lastAutoCandidate = null
            autoCandidateHits = 0
            sessionGeneration to ++captureGeneration
        }
        val job = scope.launch(screens, start = CoroutineStart.LAZY) {
            if ((1..3).none { attempt ->
                    if (attempt > 1) delay(650L)
                    PrimeClient.isAlive(timeoutMs = 500)
                }) {
                AppState.appendLog("[MATCH-CAP ] PrimeServer unavailable; automatic score capture skipped")
                clearCaptureJob(burst)
                return@launch
            }

            // Capture and OCR are decoupled. One consumer works on the newest
            // available frame. Capacity stays at one, so memory cannot grow if
            // OCR briefly takes longer than a frame interval.
            val frames = Channel<PrimeScreenScoreDetector.CapturedFrame>(capacity = 1)
            var captured = 0
            var capturedOk = 0
            var capturedNull = 0
            var dropped = 0
            var analyzed = 0
            val quickRecheck = java.util.concurrent.atomic.AtomicBoolean(false)
            val ocrJob = launch(results) {
                val boards = FinalBoardConsensus()
                for (frame in frames) {
                    try {
                        analyzed++
                        val score = PrimeScreenScoreDetector.detectFrame(frame, saveDiagnostic = false)
                        val stillValid = synchronized(lock) {
                            started && sessionGeneration == generation && !scoreConfirmed &&
                                captureGeneration == burst && captureJob != null && captureMode != null &&
                                (!autoEnabled || AppState.isGodModeActive.get())
                        }
                        if (!stillValid) {
                            AppState.appendLog("[MATCH-OCR ] drop stale frame score=${score?.home}-${score?.away}")
                        } else {
                            val previous = boards.agreed?.takeIf { boards.hits >= 2 }
                            boards.read(score)
                            val candidate = boards.agreed
                            // The page may disappear before all rows have two votes.
                            // Only preserve already verified rows across a blank frame.
                            val finished = when {
                                boards.ready -> candidate
                                score == null -> previous
                                else -> null
                            }
                            if (candidate != null) quickRecheck.set(true)
                            synchronized(lock) {
                                if (sessionGeneration == generation && captureGeneration == burst) {
                                    lastAutoCandidate = finished ?: candidate
                                    autoCandidateHits = if (finished != null) maxOf(2, boards.hits) else boards.hits
                                }
                            }
                            if (finished != null && PrimeClient.isPackageForeground(EFOOTBALL_PACKAGE) == true &&
                                commitDetectedScore(finished, "auto", generation, burst)) break
                        }
                    } finally {
                        frame.recycle()
                    }
                }
            }

            val startedAt = SystemClock.elapsedRealtime()
            val schedule = MatchScanSchedule()
            var checks = 0
            var clocks = 0
            var unavailable = 0
            var slow = 0
            var maxCheckMs = 0L
            var lastPeriod = -1L
            try {
                while (isActive) {
                    val cue = synchronized(lock) {
                        if (!started || !rolesLocked || sessionGeneration != generation ||
                            captureGeneration != burst || scoreConfirmed || captureJob == null
                        ) null else captureMode
                    } ?: break
                    val at = SystemClock.elapsedRealtime()
                    val visual = cue == ResultWindow.Cue.SCREEN
                    if (!visual && at - startedAt > 85_000L) break
                    if (visual && !AppState.isGodModeActive.get()) {
                        delay(1_000L)
                        continue
                    }
                    if (manualCaptureBusy.get()) {
                        delay(300L)
                        continue
                    }
                    val recheck = quickRecheck.getAndSet(false)
                    val plan = if (visual) {
                        val sample = try { RoomCapture.clock() } catch (_: Exception) { null }
                        checks++
                        if (sample?.minute != null) clocks++
                        if (sample?.slow == true) slow++
                        if (sample == null) unavailable++
                        maxCheckMs = maxOf(maxCheckMs, SystemClock.elapsedRealtime()-at)
                        schedule.observe(at, sample, recheck).also {
                            if (lastPeriod != it.intervalMs && (lastPeriod < 0 || it.intervalMs <= 300 || lastPeriod <= 300)) {
                                AppState.appendLog("[MATCH-CLOCK] minute=${schedule.minute} cadenceMs=${it.intervalMs} prime=${PrimeClient.protocolVersion} slow=${sample?.slow}")
                            }
                            lastPeriod = it.intervalMs
                        }
                    } else null
                    if (isActive && !manualCaptureBusy.get() &&
                        (plan == null || plan.readBoard && AppState.isGodModeActive.get())) {
                        val frame = PrimeScreenScoreDetector.captureFrame(context, automatic = true)
                        captured++
                        if (frame != null) {
                            capturedOk++
                            if (frames.trySend(frame).isFailure) {
                                frames.tryReceive().getOrNull()?.recycle()
                                dropped++
                                if (frames.trySend(frame).isFailure) frame.recycle()
                            }
                        } else {
                            capturedNull++
                        }
                    }
                    val interval = when {
                        plan != null -> plan.intervalMs
                        recheck -> CAPTURE_INTERVAL_MS
                        cue == ResultWindow.Cue.RUNNING_MENU -> 900L
                        else -> 500L
                    }
                    // A slow capture consumes its budget. Do not queue another
                    // while blocked, or try to repay skipped intervals.
                    delay(maxOf(100L, interval - (SystemClock.elapsedRealtime()-at)))
                }
            } finally {
                withContext(NonCancellable) {
                    frames.close()
                    ocrJob.cancel()
                    ocrJob.join()
                    // A capacity-1 channel may still contain one unconsumed
                    // frame when the mode ends or a score is confirmed.
                    while (true) {
                        val leftover = frames.tryReceive().getOrNull() ?: break
                        leftover.recycle()
                    }
                    if (checks > 0) AppState.appendLog(
                        "[MATCH-CLOCK] checks=$checks read=$clocks slow=$slow unavailable=$unavailable maxProbeMs=$maxCheckMs lastMinute=${schedule.minute}"
                    )
                    AppState.appendLog(
                        "[MATCH-CAP ] Capture burst ended captured=$captured ok=$capturedOk null=$capturedNull dropped=$dropped analyzed=$analyzed " +
                            "scoreConfirmed=${synchronized(lock) { scoreConfirmed }} last=${lastAutoCandidate?.home}-${lastAutoCandidate?.away} hits=$autoCandidateHits"
                    )
                    clearCaptureJob(burst)
                }
            }
        }
        synchronized(lock) {
            if (!started || sessionGeneration != generation || captureGeneration != burst || captureJob != null) {
                job.cancel()
                return
            }
            captureJob = job
        }
        job.start()
    }

    private fun commitDetectedScore(score: PrimeScreenScoreDetector.Score, mode: String, generation: Long, burst: Long? = null): Boolean {
        synchronized(lock) {
            if (!started || sessionGeneration != generation || !rolesLocked || scoreConfirmed) return false
            if (burst != null && captureGeneration != burst) return false
            if (burst != null && (!score.finalScreen || score.source != "f33:board" || autoCandidateHits < 2)) return false
            val side = localSide ?: return false
            val mine = if (side == MatchControlChannel.Side.HOME) score.home else score.away
            val theirs = if (side == MatchControlChannel.Side.HOME) score.away else score.home
            // Serialize validation and ledger commit against stop, rematch and competing OCR.
            if (!MatchTracker.confirmScreenScore(mine, theirs, "$mode:${score.source}", score.stats)) {
                val phase = MatchTracker.state.value.phase
                AppState.appendLog(
                    "[MATCH-OCR ] Commit rejected ${score.home}-${score.away} ($mode): tracker phase=$phase" +
                        (if (phase == MatchPhase.SEALED) " — sealed epoch; rematch was not registered" else "")
                )
                return false
            }
            scoreConfirmed = true
            scoreConfirmedAtMs = SystemClock.elapsedRealtime()
            startRoomWatchLocked()
            MatchMarkerOverlay.setWaiting()
        }
        AppState.appendLog("[MATCH-OCR ] Confirmed HOME ${score.home}-${score.away} AWAY ($mode)")
        PassthroughRecorder.note("score_commit ${score.home}-${score.away} mode=$mode")
        vibrateFullTimeMarker("at verified full time ${score.home}-${score.away} (stats on screen)")
        return true
    }

    private fun clearCaptureJob(burst: Long) {
        synchronized(lock) { if (captureGeneration == burst) captureJob = null }
    }

    private fun maybeLockRolesLocked(): Boolean {
        val mine = localSide ?: return false
        val theirs = peerSide ?: return false
        if (mine == theirs || !localSideConfirmed || !peerSideConfirmed) return false
        rolesLocked = true
        return true
    }

    private fun onRolesLocked() {
        val mine = synchronized(lock) { localSide } ?: return
        MatchMarkerOverlay.showFullTime()
        AppState.appendLog("[MATCH-ROLE] Locked complementary sides: local=${mine.name} peer=${mine.opposite().name}; FT enabled")
    }

    private fun roleConflict(reason: String) {
        synchronized(lock) { resetRolesLocked() }
        MatchControlChannel.sendReset()
        MatchMarkerOverlay.beginSideSelection()
        MatchMarkerOverlay.conflictFeedback()
        AppState.appendLog("[MATCH-ROLE] CONFLICT $reason -> both sides reset")
    }

    private fun resetRolesLocked() {
        cancelOpeningLocked()
        localSide = null
        localSideConfirmed = false
        peerSide = null
        peerSideConfirmed = false
        rolesLocked = false
        if (captureMode != null) endModeLocked()
        resultWindow = ResultWindow()
        lastAutoCandidate = null
        autoCandidateHits = 0
        pendingSuggestionConfirm = false
    }

    private fun resetSessionLocked() {
        sessionGeneration++
        endModeLocked()
        lastStats = null
        lastStatsAtMs = 0L
        stunSeen = false
        sideSelectionStarted = false
        roomPacketBase = 0L
        setupReturn = SetupReturn()
        // Fresh session = fresh room: forget both matchmaking times and any
        // swap so the suggestion is rebuilt from this room's own evidence.
        lastStunCountSeen = 0L
        lastStunChangeAtMs = 0L
        localFirstStunMs = 0L
        peerFirstStunMs = 0L
        suggestionSwapped = false
        ppsDirection = null
        gameplayT0Ms = 0L
        gameplayBandHits = 0
        captureArmed = false
        currentPps = 0
        newRoomSeen = false
        openingFlow = 0
        kickoff = VisibleKickoff()
        localTopology = Topology.UNKNOWN
        peerTopology = Topology.UNKNOWN
        resetRolesLocked()
        lowFlowSinceMs = 0L
        disconnectResolved = false
        scoreConfirmed = false
        scoreConfirmedAtMs = 0L
        rematchNormalSamples = 0
    }

    private fun resetForRematch() {
        val now = SystemClock.elapsedRealtime()
        val checkRoom = synchronized(lock) {
            if (!started || !scoreConfirmed) return
            sessionGeneration++
            endModeLocked()
            scoreConfirmed = false
            scoreConfirmedAtMs = 0L
            gameplayT0Ms = now
            gameplayBandHits = 0
            captureArmed = false
            lastAutoCandidate = null
            autoCandidateHits = 0
            newRoomSeen = false
            lowFlowSinceMs = 0L
            disconnectResolved = false
            rematchNormalSamples = 0
            sideSelectionStarted = true
            setupReturn = SetupReturn()
            resetRolesLocked()
            // Only observations made after the last result may be used.
            lastStats?.let { beginOpeningLocked(it, now) } == true
        }
        if (!checkRoom) {
            MatchControlChannel.sendReset()
            MatchMarkerOverlay.beginSideSelection()
        }
        // Reopening the tracker epoch is not optional: the previous result
        // sealed it, and confirmScreenScore rejects every commit while
        // sealed. Without this call the rematch's scores — auto and FT-tap
        // alike — fail silently for the whole match.
        MatchTracker.markGameplayStarted()
        PassthroughRecorder.note("rematch_ha_reset")
        AppState.appendLog("[MATCH-AUTO] New sustained 22-27pps flow after result -> rematch T0 and H/A reset")
    }

    private fun normalizePps(delta: Long, dtMs: Long): Int {
        if (delta <= 0L) return 0
        return (delta.toDouble() * 1_000.0 / dtMs.toDouble()).roundToInt().coerceAtLeast(0)
    }

    private fun ppsFor(direction: PpsDirection, outPps: Int, inPps: Int): Int =
        if (direction == PpsDirection.OUTBOUND) outPps else inPps

    private suspend fun detectAndAdvertiseTopology() {
        val iface = AppState.localLanInterfaceName.get().orEmpty()
        val route = if (iface.isNotBlank() && PrimeClient.isAlive(350)) {
            PrimeClient.execute("ip route show dev ${iface.replace(Regex("[^A-Za-z0-9_.:-]"), "")}", 1_500).orEmpty()
        } else ""
        // A SoftAP owner is identifiable POSITIVELY: it exposes an ap*/swlan*/softap
        // interface, which a plain Wi-Fi client never has. The old rule
        // `route.contains(localIp)` matched EVERY client too — its own route prints
        // "src <localIp>" — so both phones logged HOTSPOT_OWNER (m3/old21 on wlan0)
        // and disconnect faults got misattributed. Checked first because an owner can
        // also carry a default route on another interface.
        val hasSoftApIface = runCatching {
            java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces()).any { n ->
                if (!runCatching { n.isUp }.getOrDefault(false)) return@any false
                val name = n.name.orEmpty()
                name.startsWith("ap") || name.startsWith("swlan") ||
                    name.contains("softap", ignoreCase = true)
            }
        }.getOrDefault(false)
        val topology = when {
            hasSoftApIface -> Topology.HOTSPOT_OWNER
            route.contains("default via") -> Topology.WIFI_CLIENT
            iface.contains("ap", ignoreCase = true) || iface.contains("soft", ignoreCase = true) -> Topology.HOTSPOT_OWNER
            else -> Topology.UNKNOWN
        }
        synchronized(lock) { localTopology = topology }
        MatchControlChannel.sendTopology(topology.name)
        AppState.appendLog("[MATCH-NET ] topology=$topology iface=$iface")
    }

    private suspend fun resolveSustainedDisconnect() {
        val context = appContext ?: return
        val outcome = synchronized(lock) {
            if (!started || scoreConfirmed) return
            determineDisconnectFaultLocked(context)
        }
        when (outcome) {
            true -> {
                synchronized(lock) {
                    if (scoreConfirmed) return
                    scoreConfirmed = true
                    scoreConfirmedAtMs = SystemClock.elapsedRealtime()
                    startRoomWatchLocked()
                }
                MatchTracker.confirmForfeit(localPlayerLost = true, reason = "network_disconnect")
                MatchControlChannel.sendForfeit("network_disconnect")
                MatchMarkerOverlay.setWaiting()
                AppState.appendLog("[MATCH-NET ] Sustained disconnect attributed locally -> 0-3")
            }
            false -> {
                synchronized(lock) {
                    if (scoreConfirmed) return
                    scoreConfirmed = true
                    scoreConfirmedAtMs = SystemClock.elapsedRealtime()
                    startRoomWatchLocked()
                }
                MatchTracker.confirmForfeit(localPlayerLost = false, reason = "peer_network_disconnect")
                MatchMarkerOverlay.setWaiting()
                AppState.appendLog("[MATCH-NET ] Local LAN identity survived sustained disconnect -> peer 0-3")
            }
            null -> {
                synchronized(lock) {
                    if (scoreConfirmed) return
                    scoreConfirmed = true
                    scoreConfirmedAtMs = SystemClock.elapsedRealtime()
                    startRoomWatchLocked()
                    endModeLocked()
                }
                MatchTracker.confirmNoContest("unattributed_network_disconnect")
                MatchMarkerOverlay.setWaiting()
                AppState.appendLog("[MATCH-NET ] Sustained disconnect could not be safely attributed -> No Contest")
            }
        }
    }

    /** true=local fault, false=peer fault, null=not safe to attribute. */
    private fun determineDisconnectFaultLocked(context: Context): Boolean? {
        val exactLanPresent = hasExactLanIp(AppState.localIp.get().orEmpty())
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val wifiEnabled = runCatching { wifi?.isWifiEnabled ?: false }.getOrDefault(false)
        val otherIpv4 = hasOtherWifiIpv4(AppState.localIp.get().orEmpty())

        return when (localTopology) {
            Topology.HOTSPOT_OWNER -> if (exactLanPresent) null else true
            Topology.WIFI_CLIENT -> when {
                exactLanPresent -> null // A retained IP lease cannot prove the opponent caused the outage.
                !wifiEnabled -> true
                otherIpv4 -> true // local phone switched away from the match LAN
                // When the peer is the hotspot owner, loss of that hotspot can
                // legitimately remove our LAN address while Wi-Fi itself stays
                // enabled. The hotspot owner independently verifies whether its
                // SoftAP/LAN identity survived, so do not classify this local
                // side as a fault merely because the lease disappeared.
                peerTopology == Topology.HOTSPOT_OWNER -> null
                else -> null       // shared router/AP failure: No Contest
            }
            Topology.UNKNOWN -> when {
                exactLanPresent -> null // A retained IP lease cannot prove the opponent caused the outage.
                !wifiEnabled -> true
                otherIpv4 -> true
                else -> null
            }
        }
    }

    private fun hasExactLanIp(localIp: String): Boolean {
        if (localIp.isBlank()) return false
        return runCatching {
            Collections.list(NetworkInterface.getNetworkInterfaces()).any { iface ->
                iface.interfaceAddresses.any { addr ->
                    (addr.address as? Inet4Address)?.hostAddress == localIp
                }
            }
        }.getOrDefault(false)
    }

    private fun hasOtherWifiIpv4(localIp: String): Boolean = runCatching {
        Collections.list(NetworkInterface.getNetworkInterfaces()).any { iface ->
            val name = iface.name.lowercase()
            (name.contains("wlan") || name.contains("ap")) &&
                iface.interfaceAddresses.any { addr ->
                    (addr.address as? Inet4Address)?.hostAddress?.let { it != localIp } == true
                }
        }
    }.getOrDefault(false)

    private var localTopology = Topology.UNKNOWN
    private var peerTopology = Topology.UNKNOWN
}
