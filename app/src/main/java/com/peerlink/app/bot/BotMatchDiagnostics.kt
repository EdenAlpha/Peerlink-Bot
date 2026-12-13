package com.peerlink.app.bot

import android.content.Context
import android.app.ActivityManager
import android.os.SystemClock
import com.peerlink.app.core.AppState
import com.peerlink.app.core.PrimeGameplayTracker
import com.peerlink.app.godmode.GodModeManager
import com.peerlink.app.godmode.PrimeClient
import com.peerlink.app.godmode.PrimeExecResult
import com.peerlink.app.godmode.PrimeMatchNetwork
import com.peerlink.app.godmode.PrimeMemoryAggression
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal object BotMatchDiagnostics {
    private const val DIRECTORY = "bot-scheduler"
    private const val TRACE_LIMIT_BYTES = 48L * 1024 * 1024
    private val validId = Regex("[0-9]{13}-[a-f0-9]{12}")
    private val cpuReportName = Regex("cpu-[0-9]{13}-[0-9]+\\.txt")
    private val cpuWaitRecording = AtomicBoolean(false)
    private val lastCpuTrace = AtomicReference<Pair<Int, Long>?>(null)
    private val lastCounterRecording = AtomicReference<Pair<Int, Long>?>(null)

    private class Recording(val id: String, val pid: Int, val heapVerified: Boolean, val mode: String) {
        val shortWindow get() = mode != "detailed"
        val ending = AtomicBoolean(false)
        var waitingForHeap = false
    }
    @Volatile private var active: Recording? = null
    private class CleanupRoom(val context: Context, val reportId: String, val scope: CoroutineScope)
    private var lastHeapRelease: Pair<String, Int>? = null
    private var memoryGuard: Job? = null
    private val guardLock = Any()
    private val recoveryChecked = AtomicBoolean(false)
    private val activeHolds = java.util.concurrent.atomic.AtomicInteger()
    @Volatile private var cleanupRoom: CleanupRoom? = null

    private fun directory(ctx: Context) = File(ctx.filesDir, DIRECTORY)
    private fun key(id: String) = "peerlink-scheduler-$id"

    private fun record(ctx: Context, id: String, message: String) {
        AppState.appendLog("[BOT-DIAGNOSTICS] $message")
        runCatching {
            val dir = directory(ctx)
            check(dir.isDirectory || dir.mkdirs())
            File(dir, "$id.txt").appendText("${System.currentTimeMillis()} $message\n")
        }.onFailure { AppState.appendLog("[BOT-DIAGNOSTICS] Could not save the report: ${it.javaClass.simpleName}") }
    }

    fun gameExitReport(ctx: Context): String? {
        if (android.os.Build.VERSION.SDK_INT < 30) return null
        if (!PrimeClient.isAlive(timeoutMs = 500))
            return "Prime was unavailable at export. Activate Prime and export match logs again to read Android's retained game crash records."
        val queriedAt = System.currentTimeMillis()
        val reply = BotPerfetto.shell("dumpsys -t 3 activity exit-info jp.konami.pesam", 5_000)
        return buildString {
            appendLine("Android exit history for eFootball. Match the timestamps to the room.")
            appendLine("queriedAtMs=$queriedAt exit=${reply.exitCode}")
            appendLine(reply.output.take(32 * 1024).ifBlank { "Android returned no exit history." })
            val crash = if (reply.ok) GameNativeExit.latest(reply.output) else null
            if (crash != null) {
                appendLine("\nMost recent retained eFootball native crash. This can belong to an earlier room.")
                appendLine("Game PID ${crash.pid}, device time ${crash.time}")
                val excerpt = runCatching {
                    val script = ctx.assets.open("game-crash-excerpt.sh").bufferedReader().use { it.readText() }
                    GodModeManager.readGameCrashExcerpt(crash.excerptCommand(script))
                }.getOrNull()
                appendLine(excerpt?.takeIf { it.ok }?.output?.takeIf { it.isNotBlank() }
                    ?: "Android's saved crash details could not be read.")
            }
        }
    }

    enum class RamCleanup { COMPLETED, INCOMPLETE, PRIME_UNAVAILABLE }

    fun startMemoryGuard(ctx: Context, id: String, scope: CoroutineScope, reclaim: Boolean = true) = synchronized(guardLock) {
        require(validId.matches(id))
        memoryGuard?.cancel()
        cleanupRoom = CleanupRoom(ctx.applicationContext, id, scope)
        memoryGuard = null
        if (!reclaim) return@synchronized
        memoryGuard = scope.launch {
            try {
                val manager = ctx.getSystemService(ActivityManager::class.java)
                val memory = ActivityManager.MemoryInfo()
                val gameUid by lazy { ctx.packageManager.getApplicationInfo("jp.konami.pesam", 0).uid }
                val appUid = android.os.Process.myUid()
                var guardPid = 0
                var policy = RoomMemoryPressure()
                val script = ctx.assets.open("prime-room-cleanup.sh").bufferedReader().use { it.readText() }
                record(ctx, id, "Room memory guard started")
                while (isActive) {
                    delay(4000)
                    val pid = EngineHost.enginePid
                    if (pid <= 0 || EngineHost.roundEnd(pid) != null) continue
                    if (guardPid != pid) {
                        guardPid = pid
                        policy = RoomMemoryPressure()
                    }
                    manager.getMemoryInfo(memory)
                    val before = memory.availMem / 1048576
                    val pitchLoaded = EngineHost.isPitchLoaded(pid)
                    val shouldReclaim = policy.shouldReclaim(
                        SystemClock.elapsedRealtime(), before, memory.totalMem / 1048576, memory.lowMemory, pitchLoaded,
                    )
                    if (!shouldReclaim || EngineHost.roundEnd(pid) != null) continue
                    val result = GodModeManager.runRoomMemoryGuard("set -- guard $gameUid $appUid\n$script")
                    delay(1500)
                    manager.getMemoryInfo(memory)
                    val after = memory.availMem / 1048576
                    val requested = result.ok && result.output.lineSequence().any { it.trim() == "Android cached-app sweep requested" }
                    policy.attempted(SystemClock.elapsedRealtime(), if (requested) after - before else 0)
                    record(ctx, id, "Room memory guard pid=$pid pitchLoaded=$pitchLoaded cachedSweep=$requested beforeMiB=$before afterMiB=$after exit=${result.exitCode}\n${result.output.take(600)}")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                record(ctx, id, "Room memory guard stopped: ${error.javaClass.simpleName}")
            }
        }
    }

    fun stopMemoryGuard() = synchronized(guardLock) {
        cleanupRoom = null
        memoryGuard?.cancel()
        memoryGuard = null
    }

    fun recoverFrozenApps(ctx: Context) {
        if (activeHolds.get() != 0 || !recoveryChecked.compareAndSet(false, true)) return
        val result = runCatching {
            val script = ctx.assets.open("prime-match-freeze.sh").bufferedReader().use { it.readText() }
            BotPerfetto.shell("$script\nrecover_match_freeze", 90_000)
        }.getOrNull()
        if (result?.ok != true || result.output.contains("store busy")) recoveryChecked.set(false)
        if (result != null && result.output.isNotBlank())
            AppState.appendLog("[PRIME-MATCH] Recovery: ${result.output.takeLast(1000)}")
    }

    /** Stage the scripts separately to stay below Prime's per-request wire limit. */
    fun keepOtherAppsQuiet(pid: Int): Job? {
        val room = cleanupRoom ?: return null
        activeHolds.incrementAndGet()
        val job = room.scope.launch {
            if (cleanupRoom !== room || EngineHost.roundEnd(pid) != null) return@launch
            val ctx = room.context
            val id = BotHeapRecording.newId()
            val work = "/data/local/tmp/peerlink-room-quiet-$id"
            val path = "$work/hold.sh"
            fun shell(cmd: String) = GodModeManager.runRoomAppHold(cmd)
            fun command(mode: String) = shell("[ -f '$path' ] && exec sh '$path' $mode $id $pid")
            var staged = false
            var internetStarted = false
            try {
                if (!shell("umask 077 && mkdir '$work'").ok) return@launch
                for ((asset, name) in listOf("prime-room-packages.sh" to "selection.sh",
                        "prime-match-freeze.sh" to "package-freeze.sh", "prime-room-quiet.sh" to "hold.sh")) {
                    val bytes = ctx.assets.open(asset).use { it.readBytes() }
                    val encoded = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                    for ((index, chunk) in encoded.chunked(8192).withIndex()) {
                        val write = if (index == 0) ">" else ">>"
                        if (!shell("umask 077; printf %s '$chunk' | base64 -d $write '$work/$name'").ok) {
                            record(ctx, room.reportId, "Pre-match freeze could not stage $name")
                            return@launch
                        }
                    }
                }
                staged = true
                if (!shell(": > '$work/kickoff-controls'").ok) return@launch
                val aggressive = GodModeManager.getMemoryAggression() == PrimeMemoryAggression.AGGRESSIVE
                val lighterChecks = MatchWork.reduced(ctx)
                val gameUid = if (GodModeManager.isMatchInternetHoldEnabled()) {
                    runCatching { ctx.packageManager.getApplicationInfo("jp.konami.pesam", 0).uid }.getOrNull()
                } else null
                val internetReady = if (gameUid != null && PrimeClient.protocolVersion >= 7) {
                    val apk = "'" + ctx.applicationInfo.sourceDir.replace("'", "'\\''") + "'"
                    shell("printf '%s\\n' $apk > '$work/network-apk'").ok
                } else false
                if (GodModeManager.isMatchInternetHoldEnabled() && !internetReady) {
                    record(ctx, room.reportId, "Match internet unavailable: Prime network controls were not ready")
                }
                val started = command(if (aggressive) "start-aggressive" else "start")
                record(ctx, room.reportId, "Match app hold start pid=$pid exit=${started.exitCode} ${started.output.take(1000)}")
                if (!started.ok && !command("renew").ok) return@launch
                var prepared = false
                var transitionStarted = false
                var gameplayHoldStarted = false
                while (isActive && cleanupRoom === room && EngineHost.roundEnd(pid) == null) {
                    val interval = if (prepared) 8_000L else 1_000L
                    val observeTransition = when {
                        (aggressive || internetReady) && !transitionStarted ->
                            withTimeoutOrNull(interval) { EngineHost.awaitKickoffTransition(pid); true } == true
                        (aggressive || internetReady) && !gameplayHoldStarted -> {
                            withTimeoutOrNull(interval) { EngineHost.awaitGameplay(pid) }
                            false
                        }
                        else -> { delay(interval); false }
                    }
                    if (cleanupRoom !== room || EngineHost.roundEnd(pid) != null) break
                    val beforeKickoff = observeTransition && !EngineHost.isPitchLoaded(pid)
                    val startGameplayHold = (aggressive || internetReady) && !gameplayHoldStarted && EngineHost.isPlaying(pid)
                    if (observeTransition || startGameplayHold) transitionStarted = true
                    val lease = command(when {
                        startGameplayHold -> "playing"
                        beforeKickoff -> "pre-kickoff"
                        lighterChecks && EngineHost.reduceScans(pid) -> "renew-pressure"
                        lighterChecks && EngineHost.isPlaying(pid) -> "renew-light"
                        else -> "renew"
                    })
                    if (!lease.ok) {
                        record(ctx, room.reportId, "Match app hold lease renewal failed pid=$pid")
                        break
                    }
                    if (startGameplayHold) {
                        gameplayHoldStarted = true
                        if (aggressive) record(ctx, room.reportId, "Aggressive process hold activated for playable match pid=$pid")
                        if (internetReady && !internetStarted)
                            record(ctx, room.reportId, "Match internet hold skipped: the pitch loaded before Prime received the Ready signal")
                    }
                    if (beforeKickoff && !startGameplayHold) {
                        record(ctx, room.reportId, "Team setup Ready accepted before kickoff pid=$pid")
                        if (internetReady) {
                            internetStarted = true
                            val result = PrimeClient.executeQuiet(
                                "${PrimeMatchNetwork.COMMAND}start $id $gameUid ${android.os.Process.myUid()}", 7_000,
                            ) ?: "Match internet unavailable: Prime did not confirm the change"
                            record(ctx, room.reportId, result)
                        }
                    }
                    if (!prepared && lease.output.lineSequence().any { it == "prepared" }) {
                        record(ctx, room.reportId, "Initial match process pause finished pid=$pid")
                        prepared = true
                    }
                }
            } finally {
                withContext(NonCancellable) {
                    if (staged) {
                        if (internetStarted) {
                            val result = PrimeClient.executeQuiet("${PrimeMatchNetwork.COMMAND}stop $id", 7_000)
                                ?: "Match internet restoration handed to the Prime watchdog"
                            record(ctx, room.reportId, result)
                        }
                        val finished = command("stop")
                        record(ctx, room.reportId, "Match app hold stop pid=$pid exit=${finished.exitCode}\n${finished.output}")
                        recoveryChecked.set(false)
                    } else {
                        shell("rm -f '$path' '$work/selection.sh' '$work/package-freeze.sh'; rmdir '$work'")
                    }
                }
            }
        }
        job.invokeOnCompletion { activeHolds.decrementAndGet() }
        return job
    }

    @Synchronized fun reclaimBeforeRoom(ctx: Context, id: String): RamCleanup {
        require(validId.matches(id))
        if (PrimeGameplayTracker.isMatchProtected()) {
            record(ctx, id, "RAM cleanup skipped while a match was active")
            return RamCleanup.INCOMPLETE
        }
        return runCatching {
            val dir = directory(ctx)
            val script = ctx.assets.open("prime-room-cleanup.sh").bufferedReader().use { it.readText() }
            val selection = ctx.assets.open("prime-room-packages.sh").bufferedReader().use { it.readText() }
            val result = BotPerfetto.shell("$selection\n$script", 90_000)
            record(ctx, id, "RAM cleanup exit=${result.exitCode}\n${result.output}")
            prune(dir)
            when {
                result.ok -> RamCleanup.COMPLETED
                result.exitCode == -1 && !PrimeClient.isAlive(timeoutMs = 800) -> RamCleanup.PRIME_UNAVAILABLE
                else -> RamCleanup.INCOMPLETE
            }
        }.getOrElse {
            record(ctx, id, "RAM cleanup failed: ${it.message ?: it.javaClass.simpleName}")
            RamCleanup.INCOMPLETE
        }
    }

    fun captureCpuWait(ctx: Context, pid: Int, tid: Long, engineStartedAt: Long, trigger: String) {
        if (tid <= 0) {
            AppState.appendFileOnly("[BOT-DIAGNOSTICS] CPU recording skipped pid=$pid reason=invalid_thread")
            return
        }
        val detailed = BotHeapRecording.enabledForRooms(ctx)
        val engine = pid to engineStartedAt
        if (detailed && trigger.endsWith(" sustained=true") && EngineHost.roundEnd(pid) == null) {
            if (lastCpuTrace.getAndSet(engine) != engine) captureShortTrace(ctx, pid, tid, "cpu_wait", trigger) {}
        }
        // The engine journal already records each wait. A normal match needs
        // one system-wide counter sample for context, even if waits recur.
        if (!detailed && lastCounterRecording.get() == engine) return
        if (!cpuWaitRecording.compareAndSet(false, true)) {
            AppState.appendFileOnly("[BOT-DIAGNOSTICS] CPU recording skipped pid=$pid reason=recording_in_progress")
            return
        }
        Thread({
            try {
                if (EngineHost.roundEnd(pid) != null) return@Thread
                if (!detailed && lastCounterRecording.getAndSet(engine) == engine) return@Thread
                val dir = directory(ctx)
                check(dir.isDirectory || dir.mkdirs())
                val report = File(dir, "cpu-$engineStartedAt-$pid.txt")
                val firstReport = !report.exists()
                report.appendText("${System.currentTimeMillis()} BOT_CPU_WAIT pid=$pid $trigger\n")
                AppState.appendFileOnly("[BOT-DIAGNOSTICS] CPU recording started pid=$pid tid=$tid")
                cpuReports(dir).drop(4).forEach { it.delete() }
                val script = ctx.assets.open("prime-room-cpu.sh").bufferedReader().use { it.readText() }
                val detailMode = if (detailed) "detailed" else "counters"
                for (window in 1..(if (detailed) 2 else 1)) {
                    if (EngineHost.roundEnd(pid) != null) break
                    val started = SystemClock.elapsedRealtime()
                    val topology = if (firstReport && window == 1) " topology" else ""
                    val result = GodModeManager.readRoomCpuUsage("set -- $pid $tid$topology $detailMode\n$script")
                    report.appendText("${System.currentTimeMillis()} CPU_WINDOW window=$window " +
                        "requestedBootMs=$started exit=${result.exitCode}\n" +
                        result.output.ifBlank { "Prime returned no CPU samples." } + "\n")
                    AppState.appendFileOnly("[BOT-DIAGNOSTICS] CPU recording window=$window pid=$pid exit=${result.exitCode}")
                    if (!result.ok) break
                }
            } catch (error: Exception) {
                AppState.appendFileOnly("[BOT-DIAGNOSTICS] CPU activity recording failed pid=$pid: ${error.javaClass.simpleName}")
            } finally {
                cpuWaitRecording.set(false)
            }
        }, "bot-cpu-activity").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }.start()
    }

    fun captureLateForwards(ctx: Context, pid: Int, tid: Long, detail: String, onStartFailed: () -> Unit = {}) {
        if (!BotHeapRecording.enabledForRooms(ctx)) return
        captureShortTrace(ctx, pid, tid, "late_forwards", detail, onStartFailed)
    }

    private fun captureShortTrace(ctx: Context, pid: Int, tid: Long, cause: String, detail: String,
                                  onStartFailed: () -> Unit) {
        if (tid <= 0) return
        Thread({
            if (!PrimeClient.isAlive(timeoutMs = 500)) {
                onStartFailed()
                return@Thread
            }
            val id = synchronized(this) {
                if (EngineHost.roundEnd(pid) != null || active?.pid == pid) return@Thread
                if (BotHeapRecording.observing(pid)) {
                    onStartFailed()
                    return@Thread
                }
                val dir = directory(ctx)
                val id = cleanupRoom?.reportId?.takeUnless {
                    File(dir, "$it.pending").exists() || File(dir, "$it.pftrace").exists()
                } ?: BotHeapRecording.newId()
                record(ctx, id, "Scheduler trigger=$cause pid=$pid gameTid=$tid $detail")
                if (!startScheduler(ctx, id, pid, false, waitTid = tid, mode = "twelve_second_$cause")) {
                    runCatching { finish(ctx, id, "${cause}_start_failed") }
                    onStartFailed()
                    return@Thread
                }
                id
            }
            // Perfetto stops its own session after twelve seconds. Retain the
            // pending marker if Android kills PeerLink before the copy.
            SystemClock.sleep(12_500)
            synchronized(this) {
                runCatching { finish(ctx, id, "${cause}_window") }
                prune(directory(ctx))
            }
        }, "bot-scheduler-trace").start()
    }

    @Synchronized fun startScheduler(ctx: Context, id: String, pid: Int, heapVerified: Boolean,
                                     waitTid: Long = 0, mode: String = "detailed"): Boolean {
        val shortWindow = waitTid > 0
        require(validId.matches(id))
        if (pid <= 0) return false
        return runCatching {
            val dir = directory(ctx)
            check(dir.isDirectory || dir.mkdirs()) { "Could not open the scheduler recording folder" }
            if (!shortWindow) {
                for (previous in pendingIds(dir)) runCatching { finish(ctx, previous, "next_recording") }
            }
            val marker = File(dir, "$id.pending")
            check(marker.createNewFile()) { "Scheduler recording already exists" }
            if (shortWindow) marker.writeText(waitTid.toString())
            val recording = Recording(id, pid, heapVerified, mode)
            check(shortWindow || BotPerfetto.shell("perfetto --query | grep -q 'linux.ftrace'").ok) {
                "Android scheduler tracing is unavailable"
            }
            active = recording
            attemptStart(ctx, recording)
        }.getOrElse {
            record(ctx, id, "Scheduler recording failed: ${it.message ?: it.javaClass.simpleName}")
            false
        }
    }

    // A trace accepted by traced may still contain no unwound samples if the
    // OEM producer refuses this app. The exported trace is the authority.
    private fun startShortTrace(ctx: Context, recording: Recording, config: String): PrimeExecResult {
        val key = key(recording.id)
        if (android.os.Build.VERSION.SDK_INT < 33 || !BotHeapRecording.enabledForRooms(ctx))
            return BotPerfetto.start(key, config)

        val pid = recording.pid
        val probe = """perfetto --query | grep -Fq 'linux.perf' && [ "$(tr '\000' '\n' < /proc/$pid/cmdline | head -n 1)" = '${ctx.packageName}:botengine' ]"""
        if (!runCatching { BotPerfetto.shell(probe, 3_000).ok }.getOrDefault(false)) {
            record(ctx, recording.id, "CPU callstacks unavailable pid=$pid sourceOrIdentityUnverified=1")
            return BotPerfetto.start(key, config)
        }
        // Perfetto treats multiple allowlists as alternatives. Keep exactly one
        // numeric TGID filter. The 12-second duration and file cap are shared.
        val sampler = """
            buffers { size_kb: 512 fill_policy: RING_BUFFER }
            data_sources { config {
              name: "linux.perf" target_buffer: 2
              perf_event_config {
                timebase { counter: SW_CPU_CLOCK frequency: 19 }
                callstack_sampling { scope { target_pid: $pid } kernel_frames: false }
              }
            } }
        """.trimIndent()
        record(ctx, recording.id, "CPU callstacks requested pid=$pid frequencyHz=19")
        val result = BotPerfetto.start(key, "$config\n$sampler\n")
        if (result.ok) {
            record(ctx, recording.id, "CPU callstack session accepted pid=$pid samplesUnverified=1")
            return result
        }
        // Retry only a rejection of the configuration itself. A shell timeout
        // can leave an accepted session alive; opening another would lose it.
        val error = result.output.lowercase()
        val configRejected = result.exitCode > 0 && listOf("unknown field", "no field named",
            "failed to parse", "could not parse", "invalid trace config", "invalid config",
            "trace config is invalid", "error parsing", "unknown enum").any(error::contains)
        if (!configRejected) return result
        record(ctx, recording.id, "CPU callstack configuration rejected pid=$pid fallback=scheduler")
        return BotPerfetto.start(key, config)
    }

    private fun attemptStart(ctx: Context, recording: Recording): Boolean {
        val id = recording.id
        return runCatching {
            check(!recording.ending.get() && EngineHost.isReady && EngineHost.enginePid == recording.pid) {
                "The bot ended before the scheduler recording could start"
            }
            val asset = if (recording.shortWindow) "bot-cpu-wait.pbtxt" else "bot-scheduler.pbtxt"
            val config = ctx.assets.open(asset).bufferedReader().use { it.readText() } +
                "\nunique_session_name: \"${key(id)}\"\n"
            val started = if (recording.shortWindow) startShortTrace(ctx, recording, config)
                else BotPerfetto.start(key(id), config)
            if (!started.ok && recording.heapVerified && lastHeapRelease != (id to recording.pid) &&
                started.output.contains("too many concurrent tracing", ignoreCase = true)) {
                // Android rejected this session. The user-requested heap profile
                // owns a slot until the pitch loads. Its stop callback retries once.
                recording.waitingForHeap = true
                record(ctx, id, "Scheduler recording waiting for the bot memory recording to finish")
            } else {
                check(started.ok) { "Perfetto start exit=${started.exitCode} ${started.output.take(350)}" }
                // --detach already waited for Android to accept the session. Attaching again
                // before the first file flush can abort the only recording of a live stall.
                if (!recording.shortWindow) {
                    val confirmation = BotPerfetto.shell("perfetto --is_detached=${key(id)}")
                    check(confirmation.ok) {
                        "Perfetto verification exit=${confirmation.exitCode} ${confirmation.output.take(350)}"
                    }
                }
                record(ctx, id, "Scheduler recording started pid=${recording.pid} mode=${recording.mode}")
            }
            true
        }.getOrElse {
            if (active === recording) active = null
            record(ctx, id, "Scheduler recording failed: ${it.message ?: it.javaClass.simpleName}")
            false
        }
    }

    // Called on the heap export worker after Perfetto confirms the stop.
    @Synchronized fun heapStopped(ctx: Context, id: String, pid: Int, reason: String) {
        lastHeapRelease = id to pid
        val recording = active ?: return
        if (recording.id != id || recording.pid != pid || !recording.waitingForHeap ||
            recording.ending.get() || !EngineHost.isReady || EngineHost.enginePid != pid) return
        recording.waitingForHeap = false
        if (reason == "pitch_loaded") attemptStart(ctx, recording)
        else record(ctx, id, "Scheduler recording cancelled before a slot opened reason=$reason")
    }

    fun completed(ctx: Context, pid: Int, reason: String) {
        val recording = active?.takeIf { pid > 0 && it.pid == pid } ?: return
        if (!recording.ending.compareAndSet(false, true)) return
        Thread({ runCatching { finish(ctx, recording.id, reason) } }, "bot-scheduler-save").start()
    }

    @Synchronized private fun finish(ctx: Context, id: String, reason: String): Boolean {
        val dir = directory(ctx)
        val marker = File(dir, "$id.pending")
        if (!marker.exists()) return true
        if (active?.id == id) active = null
        val key = key(id)
        val source = BotPerfetto.tracePath(key)
        if (!BotPerfetto.stop(key)) {
            record(ctx, id, "Scheduler save deferred reason=$reason stage=stop")
            return false
        }
        val part = File(dir, "$id.part")
        val trace = File(dir, "$id.pftrace")
        try {
            if (BotPerfetto.copyPrefix(ctx, key, DIRECTORY, part, TRACE_LIMIT_BYTES, timeoutMs = 30_000)) {
                Files.move(part.toPath(), trace.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                val waitTid = marker.readText().trim().toLongOrNull()
                val coverage = if (waitTid == null) "" else runCatching {
                    trace.inputStream().use { SchedulerTraceSamples.inspect(it, waitTid).summary(waitTid) }
                }.getOrElse { " CPU coverage unreadable (${it.javaClass.simpleName})" }
                record(ctx, id, "Scheduler file saved bytes=${trace.length()} reason=$reason$coverage")
            } else {
                if (!BotPerfetto.shell("[ ! -s $source ]").ok) {
                    record(ctx, id, "Scheduler save deferred reason=$reason stage=copy")
                    return false
                }
                if (!trace.isFile) record(ctx, id, "Scheduler recording was empty reason=$reason")
            }
            if (!BotPerfetto.shell("rm -f $source").ok) return false
            return marker.delete() || !marker.exists()
        } finally {
            part.delete()
        }
    }

    data class Export(val files: List<File>, val pending: Boolean)

    @Synchronized fun export(ctx: Context): Export {
        val dir = directory(ctx)
        for (id in pendingIds(dir)) runCatching { finish(ctx, id, "export") }
        val files = dir.listFiles().orEmpty().filter {
            it.isFile && validId.matches(it.nameWithoutExtension)
        }
        val reports = files.filter { it.extension == "txt" }.sortedBy { it.name }
        // A later empty session must not hide the previous match's useful recording.
        val traces = reports.asReversed().map { File(dir, "${it.nameWithoutExtension}.pftrace") }
            .filter { it.isFile && it.length() > 0 }.take(2)
            .filterIndexed { index, file -> index == 0 || file.length() <= 4L * 1024 * 1024 }
        return Export(reports + traces + cpuReports(dir).take(4), pendingIds(dir).isNotEmpty())
    }

    private fun cpuReports(dir: File) = dir.listFiles().orEmpty()
        .filter { it.isFile && cpuReportName.matches(it.name) }.sortedByDescending { it.name }

    private fun pendingIds(dir: File) = dir.listFiles().orEmpty().filter {
        it.isFile && it.extension == "pending" && validId.matches(it.nameWithoutExtension)
    }.map { it.nameWithoutExtension }

    private fun prune(dir: File) {
        val files = dir.listFiles().orEmpty().filter { validId.matches(it.nameWithoutExtension) }
        val pending = pendingIds(dir).toSet()
        val older = files.map { it.nameWithoutExtension }.distinct().sortedDescending().drop(3).toSet()
        files.filter {
            it.nameWithoutExtension in older && it.nameWithoutExtension !in pending &&
                (it.extension == "txt" || it.extension == "pftrace")
        }.forEach { it.delete() }
    }
}
