package com.peerlink.app.check

import android.app.Application
import android.content.Context
import android.os.SystemClock
import com.peerlink.app.bot.BotHeapRecording
import com.peerlink.app.bot.BotMatchDiagnostics
import com.peerlink.app.bot.RoomRoundEnd
import com.peerlink.app.godmode.GodModeManager
import com.peerlink.app.godmode.PrimeExecResult
import com.peerlink.app.play.BotRoomBackend
import com.peerlink.app.play.PlayRoomController
import com.peerlink.app.play.RoomState
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Duration
import java.util.Collections
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowSystemClock

private enum class Scenario { SLOTS_FULL, EMPTY_TRACE, NO_PERFETTO, ENGINE_DIED, ORDINARY, VERIFIED, PRIME_OFF, CPU_WAIT }

private object Phone {
    var scenario = Scenario.SLOTS_FULL
    var cleanups = 0
    var heapStarts = 0
    var schedulerStarts = 0
    var perfSupported = true
    var perfProbeCount = 0
    var perfStartFailure: PrimeExecResult? = null
    val schedulerConfigs = Collections.synchronizedList(mutableListOf<String>())
    var roomsOpened = 0
    var probes = 0
    var dumps = 0
    val stoppedTraces = Collections.synchronizedList(mutableListOf<String>())
    val success = PrimeExecResult("", 0, true)
    // Android 15 spells "sesions" this way in the shell error.
    val quota = PrimeExecResult("Service error: Too many concurrent tracing sesions (5) for uid 2000 limit is 5", 1, false)
}

@Implements(className = "com.peerlink.app.bot.BotPerfetto", isInAndroidSdk = false)
class RoomTracePlatformShadow {
    @Implementation fun shell(command: String, timeoutMs: Int): PrimeExecResult {
        if (command.contains("grep -Fq 'linux.perf'")) {
            check(command.contains("/proc/1171/cmdline") && command.contains(":botengine"))
            Phone.perfProbeCount++
            return if (Phone.perfSupported) Phone.success else PrimeExecResult("", 1, false)
        }
        if (Phone.scenario == Scenario.CPU_WAIT && command.contains("perfetto --is_detached="))
            return PrimeExecResult("Session could not be attached", 2, false)
        if (command.contains("am force-stop")) {
            Phone.cleanups++
            if (Phone.scenario == Scenario.PRIME_OFF) return PrimeExecResult("Prime did not respond", -1, false)
            return PrimeExecResult("Final 931 MiB available (+42 MiB)", 0, true)
        }
        if (command.contains("command -v perfetto") && Phone.scenario == Scenario.NO_PERFETTO) {
            return PrimeExecResult("Perfetto is unavailable", 1, false)
        }
        return Phone.success
    }

    @Implementation fun start(key: String, config: String): PrimeExecResult {
        if (key.startsWith("peerlink-scheduler-")) {
            Phone.schedulerStarts++
            Phone.schedulerConfigs.add(config)
            if ("linux.perf" in config) Phone.perfStartFailure?.let { return it }
            if (Phone.scenario == Scenario.CPU_WAIT) {
                check("duration_ms: 12000" in config && "sched/sched_switch" in config && "heapprofd" !in config)
                return Phone.success
            }
            return if (Phone.scenario == Scenario.VERIFIED && Phone.schedulerStarts > 1) Phone.success else Phone.quota
        }
        Phone.heapStarts++
        return when (Phone.scenario) {
            Scenario.EMPTY_TRACE, Scenario.VERIFIED -> Phone.success
            else -> Phone.quota
        }
    }

    @Implementation fun stop(key: String): Boolean {
        Phone.stoppedTraces.add(key)
        return true
    }

    @Implementation fun copyPrefix(ctx: Context, key: String, dirName: String, output: File,
                                   maxBytes: Long, timeoutMs: Int): Boolean {
        if (Phone.scenario == Scenario.CPU_WAIT && key.startsWith("peerlink-scheduler-")) {
            output.writeBytes(schedulerFixture)
            return true
        }
        if (Phone.scenario == Scenario.VERIFIED && key.startsWith("peerlink-bot-")) {
            val timestampNs = (++Phone.dumps) * 2_000_000_000L
            output.writeBytes(sampleTrace(timestampNs))
            return true
        }
        if (Phone.scenario == Scenario.EMPTY_TRACE && output.extension == "probe") {
            ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        }
        return false
    }
}

// Compact FtraceEventBundle with two switches to thread IDs 0 and 3577.
private val schedulerFixture = byteArrayOf(10, 9, 10, 7, 34, 5, 26, 3, 0, 0xf9.toByte(), 27)

// One Perfetto TracePacket with a mapped allocation for the fixture's bot process.
private fun sampleTrace(timestampNs: Long): ByteArray {
    fun varint(value: Long) = ByteArrayOutputStream().apply {
        var remaining = value
        while (remaining >= 128) {
            write((remaining.toInt() and 127) or 128)
            remaining = remaining ushr 7
        }
        write(remaining.toInt())
    }.toByteArray()
    fun scalar(field: Int, value: Long) = varint(field * 8L) + varint(value)
    fun message(field: Int, bytes: ByteArray) = varint(field * 8L + 2) + varint(bytes.size.toLong()) + bytes
    val frame = message(6, scalar(1, 44) + scalar(3, 2) + scalar(4, 13000))
    val stack = message(7, scalar(1, 3) + message(2, varint(44)))
    val allocation = message(2, scalar(1, 3) + scalar(2, 65536))
    val dump = message(5, scalar(1, 1171) + allocation)
    return message(1, scalar(8, timestampNs) + scalar(10, 7) + message(12, frame + stack) + message(37, dump))
}

@Implements(className = "com.peerlink.app.godmode.PrimeClient", isInAndroidSdk = false)
class RoomPrimeShadow {
    @Implementation fun isAlive(timeoutMs: Int) = Phone.scenario != Scenario.PRIME_OFF

    @Implementation(methodName = "executeQuiet\$app_debug")
    fun cpuActivity(command: String, timeoutMs: Int): String? =
        if (command.contains("set -- 1171 3577") && command.contains("pswpin") && Phone.scenario == Scenario.SLOTS_FULL) {
            "CPU_SAMPLE phase=interval bootSeconds=500.90\nCPU_TOP_SAMPLES=3\n__PEERLINK_EXIT__=0"
        } else null
}

@Implements(className = "com.peerlink.app.bot.EngineHost", isInAndroidSdk = false)
class RoomEngineProcessShadow {
    @Implementation fun isReady() = Phone.scenario != Scenario.ENGINE_DIED
    @Implementation fun getEnginePid() = 1171
    @Implementation fun getLastError() = "Bot engine stopped"
    @Implementation(methodName = "roundEnd\$app_debug")
    internal fun roundEnd(pid: Int): RoomRoundEnd? =
        if (pid == 1171 && isReady()) null else RoomRoundEnd.ENGINE_STOPPED
    @Implementation(methodName = "probeHeapRecording\$app_debug") fun probe(pid: Int): Boolean {
        Phone.probes++
        return true
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, instrumentedPackages = ["com.peerlink.app.bot", "com.peerlink.app.godmode"],
    shadows = [RoomTracePlatformShadow::class, RoomEngineProcessShadow::class, RoomPrimeShadow::class])
@ConscryptMode(ConscryptMode.Mode.OFF)
class RecordingRoomRegressionTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private var startMatch: (() -> Unit)? = null

    @Before fun setUp() {
        SystemClock.setCurrentTimeMillis(1750000000000L)
        Phone.cleanups = 0
        Phone.heapStarts = 0
        Phone.schedulerStarts = 0
        Phone.perfSupported = true
        Phone.perfProbeCount = 0
        Phone.perfStartFailure = null
        Phone.schedulerConfigs.clear()
        Phone.roomsOpened = 0
        Phone.probes = 0
        Phone.dumps = 0
        Phone.stoppedTraces.clear()
        PlayRoomController.onRoomFailed("fixture reset")
        PlayRoomController.attach(object : BotRoomBackend {
            override suspend fun createRoom(ctx: Context, allowResourceDownload: Boolean,
                    verifyEngine: ((Int) -> Unit)?, onMatchStarting: (() -> Unit)?, phoneNetwork: Boolean): String {
                assertFalse("An ordinary room uses the standard routes", phoneNetwork)
                verifyEngine?.invoke(1171)
                startMatch = onMatchStarting
                Phone.roomsOpened++
                return "12345678"
            }
        }, context)
    }

    @After fun finishRoomRecordings() {
        // The fixture reuses a synthetic engine PID across tests. Finish the
        // preceding room's recordings before Android discards its private files.
        BotMatchDiagnostics.stopMemoryGuard()
        BotHeapRecording.export(context)
        BotMatchDiagnostics.export(context)
        BotHeapRecording.setEnabledForRooms(context, false)
    }

    private fun create(scenario: Scenario, record: Boolean = true): RoomState {
        Phone.scenario = scenario
        PlayRoomController.createRoom(recordMemory = record)
        return awaitRoom()
    }

    private fun awaitRoom(): RoomState {
        val deadline = System.nanoTime() + 40_000_000_000L
        while (PlayRoomController.state.value is RoomState.Creating && System.nanoTime() < deadline) Thread.sleep(20)
        return PlayRoomController.state.value
    }

    private fun awaitReplacement(number: String): RoomState.Ready {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline) {
            val current = PlayRoomController.state.value
            if (current is RoomState.Ready && current.number == number) return current
            if (current is RoomState.Failed) error(current.reason)
            Thread.sleep(20)
        }
        error("Room $number was not ready: ${PlayRoomController.state.value}")
    }

    @Test fun phoneNetworkIsUsedOnlyForTheSelectedRelayRetry() {
        val standard = create(Scenario.ENGINE_DIED, record = false) as RoomState.Ready
        val attempts = Collections.synchronizedList(mutableListOf<Boolean>())
        PlayRoomController.attach(object : BotRoomBackend {
            override suspend fun createRoom(ctx: Context, allowResourceDownload: Boolean,
                    verifyEngine: ((Int) -> Unit)?, onMatchStarting: (() -> Unit)?, phoneNetwork: Boolean): String {
                attempts.add(phoneNetwork)
                return if (attempts.size == 1) "87654321" else "99999999"
            }
        }, context)
        PlayRoomController.roomRecovery("00000000", "Relay", offerPhoneNetwork = true)
        assertEquals(standard, PlayRoomController.state.value)
        PlayRoomController.roomRecovery(standard.number, "Relay", offerPhoneNetwork = true)
        assertTrue((PlayRoomController.state.value as RoomState.Ready).offerPhoneNetwork)
        assertTrue(attempts.isEmpty())
        PlayRoomController.replaceRoom(standard.number)
        val retry = awaitReplacement("87654321")
        assertEquals(listOf(true), attempts.toList())
        PlayRoomController.roomRecovery(retry.number, "Relay again", offerPhoneNetwork = true)
        assertFalse((PlayRoomController.state.value as RoomState.Ready).offerPhoneNetwork)
        PlayRoomController.replaceRoom(retry.number)
        awaitReplacement("99999999")
        assertEquals(listOf(true, false), attempts.toList())
    }

    @Test fun replacingABlockedRoomUsesTheNormalRoomBackendOnce() {
        val oldRoom = create(Scenario.ENGINE_DIED, record = false) as RoomState.Ready
        PlayRoomController.roomRecovery("00000000", "The old match is still assigned.")
        PlayRoomController.replaceRoom(oldRoom.number)
        assertEquals(oldRoom, PlayRoomController.state.value)

        PlayRoomController.attach(object : BotRoomBackend {
            override suspend fun createRoom(ctx: Context, allowResourceDownload: Boolean,
                    verifyEngine: ((Int) -> Unit)?, onMatchStarting: (() -> Unit)?, phoneNetwork: Boolean): String {
                Phone.roomsOpened++
                assertNull(verifyEngine)
                assertFalse(phoneNetwork)
                return "87654321"
            }
        }, context)
        PlayRoomController.roomRecovery(oldRoom.number, "The old match is still assigned.")
        PlayRoomController.replaceRoom(oldRoom.number)
        PlayRoomController.replaceRoom(oldRoom.number)
        val replacement = awaitReplacement("87654321")
        assertEquals("87654321", replacement.number)
        assertNull(replacement.recoveryReason)
        assertEquals(2, Phone.roomsOpened)
    }

    @Test fun quotaDoesNotCloseTheRoomOrLeaveTheSchedulerWaitingForAMissingHeapTrace() {
        val room = create(Scenario.SLOTS_FULL)
        assertTrue(room.toString(), room is RoomState.Ready)
        assertEquals("12345678", (room as RoomState.Ready).number)
        assertTrue(room.diagnosticsNote.orEmpty().contains("tracing slots were full"))
        assertEquals(1, Phone.cleanups)
        assertEquals(1, Phone.heapStarts)
        assertEquals(1, Phone.roomsOpened)
        assertTrue(Phone.stoppedTraces.any { it.startsWith("peerlink-bot-") })
        checkNotNull(startMatch).invoke()
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!schedulerReport().contains("Scheduler recording failed") && System.nanoTime() < deadline) Thread.sleep(20)
        val report = schedulerReport()
        assertTrue(report, report.contains("Scheduler recording failed"))
        assertFalse(report, report.contains("waiting for the bot memory recording"))
        assertEquals(1, Phone.schedulerStarts)
    }

    private fun schedulerReport() = File(context.filesDir, "bot-scheduler").listFiles().orEmpty()
        .filter { it.extension == "txt" && !it.name.startsWith("cpu-") }
        .maxByOrNull { it.name }?.readText().orEmpty()

    @Test fun zeroTraceBytesStillOpenTheRoomAndSaveTheReason() {
        val room = create(Scenario.EMPTY_TRACE)
        assertTrue(room.toString(), room is RoomState.Ready)
        assertTrue((room as RoomState.Ready).diagnosticsNote.orEmpty().contains("no verified live memory samples"))
        assertEquals(1, Phone.cleanups)
        assertEquals(1, Phone.heapStarts)
        assertTrue(Phone.probes > 0)
        val files = File(context.filesDir, "bot-heap").listFiles().orEmpty()
        assertTrue(files.any { it.extension == "txt" && it.readText().contains("reason=no_live_trace_bytes") })
        assertFalse(files.any { it.extension == "pending" })
    }

    @Test fun missingProfilerStillAllowsCleanupAndRoomCreation() {
        val room = create(Scenario.NO_PERFETTO)
        assertTrue(room.toString(), room is RoomState.Ready)
        assertNotNull((room as RoomState.Ready).diagnosticsNote)
        assertEquals(1, Phone.cleanups)
        assertEquals(0, Phone.heapStarts)
        assertEquals(1, Phone.roomsOpened)
    }

    @Test fun actualEngineDeathStillFailsRoomCreation() {
        val room = create(Scenario.ENGINE_DIED)
        assertTrue(room.toString(), room is RoomState.Failed)
        assertEquals("Bot engine stopped", (room as RoomState.Failed).reason)
        assertEquals(0, Phone.roomsOpened)
    }

    @Test fun workingHeapRecordingStillSavesAndReleasesItsSlotAtThePitch() {
        val room = create(Scenario.VERIFIED)
        assertTrue(room.toString(), room is RoomState.Ready)
        assertNull((room as RoomState.Ready).diagnosticsNote)
        assertTrue(BotHeapRecording.observing(1171))
        checkNotNull(startMatch).invoke()
        val untilWaiting = System.nanoTime() + 5_000_000_000L
        while (!schedulerReport().contains("waiting for the bot memory recording") &&
            System.nanoTime() < untilWaiting) Thread.sleep(20)
        assertTrue(schedulerReport().contains("waiting for the bot memory recording"))
        BotHeapRecording.completed(context, 1171, "pitch_loaded")
        val dir = File(context.filesDir, "bot-heap")
        val untilSaved = System.nanoTime() + 5_000_000_000L
        while (dir.listFiles().orEmpty().none { it.extension == "pftrace" } &&
            System.nanoTime() < untilSaved) Thread.sleep(20)
        assertTrue(dir.listFiles().orEmpty().any { it.extension == "pftrace" && it.length() > 0 })
        assertEquals(2, Phone.schedulerStarts)
    }

    @Test fun primeOffPromptsForCleanupAndDoesNotOpenAnUncleanedRoom() {
        GodModeManager.init(context)
        val room = create(Scenario.PRIME_OFF)
        assertTrue(room.toString(), room is RoomState.Failed)
        assertEquals("Pair this phone in Prime Mode to use RAM cleanup.", (room as RoomState.Failed).reason)
        assertTrue(room.clearRamOnRetry)
        assertEquals(0, Phone.heapStarts)
        assertEquals(0, Phone.roomsOpened)
    }

    @Test fun clearRamButtonOpensTheRoomWithOneCleanupAndNoHeavyProbesByDefault() {
        Phone.scenario = Scenario.EMPTY_TRACE
        val directory = File(context.filesDir, "bot-scheduler").apply { mkdirs() }
        val previous = File(directory, "1700000000000-0123456789ab.pending")
        previous.writeText("scheduler")
        assertFalse(BotHeapRecording.enabledForRooms(context))
        PlayRoomController.createRoomForPlay(clearRam = true)
        val room = awaitRoom() as RoomState.Ready
        assertNull(room.diagnosticsNote)
        assertTrue(room.canUseRoomDisplay(primeActive = false))
        assertEquals(1, Phone.cleanups)
        assertEquals(1, Phone.roomsOpened)
        assertEquals(0, Phone.heapStarts)
        assertEquals(0, Phone.probes)
        assertTrue(previous.isFile)
        assertTrue(Phone.stoppedTraces.isEmpty())
        assertNull(startMatch)
        assertTrue(schedulerReport().contains("RAM cleanup exit=0"))
    }

    @Test fun detailedLateForwardsInAnOrdinaryRoomExportTheShortTraceWithoutStartingTheHeapProfiler() {
        Phone.scenario = Scenario.CPU_WAIT
        BotHeapRecording.setEnabledForRooms(context, true)
        PlayRoomController.createRoomForPlay(clearRam = false)
        assertTrue(awaitRoom() is RoomState.Ready)
        assertEquals(0, Phone.schedulerStarts)
        BotMatchDiagnostics.captureLateForwards(context, 1171, 3577, "senderTid=2481 forwardUs=89173")
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!schedulerReport().contains("twelve_second_late_forwards") && System.nanoTime() < deadline) Thread.sleep(20)
        assertTrue(schedulerReport(), schedulerReport().contains("twelve_second_late_forwards"))
        val export = BotMatchDiagnostics.export(context)
        assertFalse(export.pending)
        assertTrue(schedulerFixture.contentEquals(export.files.single { it.extension == "pftrace" }.readBytes()))
        assertTrue(schedulerReport(), schedulerReport().contains("switches=2 gameTid=3577 scheduled=1"))
        assertEquals(0, Phone.heapStarts)
        assertEquals(1, Phone.schedulerStarts)
        assertEquals(1, Phone.roomsOpened)
    }

    @Test fun anEmptyLatestSessionStillExportsBothPrecedingShortRecordings() {
        val dir = File(context.filesDir, "bot-scheduler").apply { mkdirs() }
        val ids = (1..3).map { "170000000000$it-0123456789ab" }
        for (id in ids) File(dir, "$id.txt").writeText("Scheduler session")
        for (id in ids.take(2)) File(dir, "$id.pftrace").writeBytes(schedulerFixture)
        val exported = BotMatchDiagnostics.export(context).files.filter { it.extension == "pftrace" }
        assertEquals(ids.take(2).toSet(), exported.map { it.nameWithoutExtension }.toSet())
    }

    @Test fun sustainedSimulationWaitStartsOneShortTraceWithNoLateForward() {
        Phone.scenario = Scenario.CPU_WAIT
        BotHeapRecording.setEnabledForRooms(context, true)
        PlayRoomController.createRoomForPlay(clearRam = false)
        assertTrue(awaitRoom() is RoomState.Ready)
        val trigger = "tid=3577 waitedMs=801 sustained=true"
        repeat(3) { BotMatchDiagnostics.captureCpuWait(context, 1171, 3577, 1700000003000L, trigger) }
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!schedulerReport().contains("twelve_second_cpu_wait") && System.nanoTime() < deadline) Thread.sleep(20)
        assertTrue(schedulerReport(), schedulerReport().contains("twelve_second_cpu_wait"))
        val export = BotMatchDiagnostics.export(context)
        assertTrue(schedulerFixture.contentEquals(export.files.single { it.extension == "pftrace" }.readBytes()))
        assertTrue(schedulerReport(), schedulerReport().contains("gameTid=3577 scheduled=1"))
        assertEquals(1, Phone.schedulerStarts)
        assertEquals(0, Phone.heapStarts)
    }

    private fun startShortWindow(detailed: Boolean): Boolean {
        Phone.scenario = Scenario.CPU_WAIT
        BotHeapRecording.setEnabledForRooms(context, detailed)
        return BotMatchDiagnostics.startScheduler(context, "1700000005000-0123456789ab", 1171,
            heapVerified = false, waitTid = 3577, mode = "twelve_second_cpu_wait")
    }

    @Test fun boundedCpuProfileTargetsOnlyTheLiveBotProcess() {
        assertTrue(startShortWindow(detailed = true))
        val config = Phone.schedulerConfigs.single()
        assertEquals(1, Phone.perfProbeCount)
        assertTrue(config.contains("target_pid: 1171"))
        assertFalse(config.contains("target_cmdline"))
        assertTrue(config.contains("kernel_frames: false"))
        assertTrue(config.contains("frequency: 19"))
        assertTrue(config.contains("duration_ms: 12000"))
        assertTrue(config.contains("max_file_size_bytes: 4194304"))
        assertTrue(config.contains("sched/sched_switch"))
        assertTrue(schedulerReport().contains("samplesUnverified=1"))
    }

    @Test fun rejectedCpuConfigRetriesOnceWithTheOriginalSchedulerConfig() {
        Phone.perfStartFailure = PrimeExecResult("Unknown field callstack_sampling", 1, false)
        assertTrue(startShortWindow(detailed = true))
        assertEquals(2, Phone.schedulerStarts)
        assertTrue("linux.perf" in Phone.schedulerConfigs.first())
        val fallback = Phone.schedulerConfigs.last()
        assertTrue("sched/sched_switch" in fallback && "linux.perf" !in fallback)
        assertTrue(schedulerReport().contains("fallback=scheduler"))
    }

    @Test fun unavailableProducerKeepsSchedulerCapture() {
        Phone.perfSupported = false
        assertTrue(startShortWindow(detailed = true))
        assertEquals(1, Phone.perfProbeCount)
        assertFalse("linux.perf" in Phone.schedulerConfigs.single())
    }

    @Test fun normalRoomDoesNotProbeOrStartCpuProfiler() {
        assertTrue(startShortWindow(detailed = false))
        assertEquals(0, Phone.perfProbeCount)
        assertFalse("linux.perf" in Phone.schedulerConfigs.single())
    }

    @Test fun ambiguousTransportFailureDoesNotDoubleStartTheSession() {
        Phone.perfStartFailure = PrimeExecResult("Prime shell timed out", -1, false)
        assertFalse(startShortWindow(detailed = true))
        assertEquals(1, Phone.schedulerStarts)
    }

    @Test fun deniedSchedulerStartLeavesTheSlotAvailableForALaterForwardBurst() {
        BotHeapRecording.setEnabledForRooms(context, true)
        Phone.scenario = Scenario.SLOTS_FULL
        assertFalse(BotMatchDiagnostics.startScheduler(context, "1700000001000-0123456789ab", 1171, false))
        Phone.scenario = Scenario.CPU_WAIT
        BotMatchDiagnostics.captureLateForwards(context, 1171, 3577, "second attempt")
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!schedulerReport().contains("twelve_second_late_forwards") && System.nanoTime() < deadline) Thread.sleep(20)
        assertTrue(schedulerReport(), schedulerReport().contains("twelve_second_late_forwards"))
        assertEquals(2, Phone.schedulerStarts)
    }

    @Test fun cpuWaitSavesBothWindowsWhenPerfettoHasNoFreeSlots() {
        BotHeapRecording.setEnabledForRooms(context, true)
        Phone.scenario = Scenario.SLOTS_FULL
        assertFalse(BotMatchDiagnostics.startScheduler(context, "1700000001000-0123456789ab", 1171, false))
        BotMatchDiagnostics.captureCpuWait(context, 1171, 3577, 1700000002000L, "sampledBootMs=496001 waitedMs=648")
        val fileName = "cpu-1700000002000-1171.txt"
        val file = File(context.filesDir, "bot-scheduler/$fileName")
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline) {
            if (file.isFile && Regex("CPU_TOP_SAMPLES=3").findAll(file.readText()).count() == 2) break
            Thread.sleep(20)
        }
        val report = BotMatchDiagnostics.export(context).files.single { it.name == fileName }.readText()
        assertTrue(report, report.contains("sampledBootMs=496001 waitedMs=648"))
        assertEquals(report, 2, Regex("CPU_TOP_SAMPLES=3").findAll(report).count())
        assertTrue(report, report.contains("CPU_WINDOW window=2"))
        assertEquals(1, Phone.schedulerStarts)
    }

    @Test fun detailedRecordingCanBeSelectedForTheClearRamButton() {
        Phone.scenario = Scenario.SLOTS_FULL
        BotHeapRecording.setEnabledForRooms(context, true)
        try {
            PlayRoomController.createRoomForPlay(clearRam = true)
            val room = awaitRoom() as RoomState.Ready
            assertTrue(room.diagnosticsNote.orEmpty().contains("tracing slots were full"))
            assertEquals(1, Phone.heapStarts)
            assertNotNull(startMatch)
        } finally {
            BotHeapRecording.setEnabledForRooms(context, false)
        }
    }

    @Test fun primeUnavailableDuringCleanupOffersTheSameCleanupOnRetry() {
        Phone.scenario = Scenario.PRIME_OFF
        PlayRoomController.createRoomForPlay(clearRam = true)
        assertTrue((awaitRoom() as RoomState.Failed).clearRamOnRetry)
        assertEquals(0, Phone.roomsOpened)
        assertEquals(0, Phone.heapStarts)
    }

    @Test fun ordinaryRoomSkipsCleanupAndRecording() {
        val room = create(Scenario.ORDINARY, record = false)
        assertTrue(room.toString(), room is RoomState.Ready)
        assertNull((room as RoomState.Ready).diagnosticsNote)
        assertEquals(0, Phone.cleanups)
        assertEquals(0, Phone.heapStarts)
        assertNull(startMatch)
    }
}
