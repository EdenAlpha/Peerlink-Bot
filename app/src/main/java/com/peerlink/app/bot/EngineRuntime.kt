package com.peerlink.app.bot

import android.content.Context
import android.app.ActivityManager
import com.peerlink.app.core.AppState
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

internal enum class EngineMemoryPolicy(val limitReadCache: Boolean, val trimLegacyHeap: Boolean) {
    DEFAULT(false, false),
    SMALL_DEVICE(true, false),
    SMALL_DEVICE_LEGACY(true, true);

    companion object {
        fun select(headless: Boolean, totalRamBytes: Long, engineVersion: String?): EngineMemoryPolicy {
            if (!headless || totalRamBytes !in 1L..(4L * 1024 * 1024 * 1024)) return DEFAULT
            return if (engineVersion == GameDatabaseSchema.LEGACY_VERSION) SMALL_DEVICE_LEGACY else SMALL_DEVICE
        }
    }
}

/** Original game runtime, confined to the private :botengine process. */
internal object EngineRuntime {
    const val ENGINE_SHA256 = "2cea0c85344d7d7f295aea1c2353621f02db78dbccd888a0a21a0508ac330659"
    const val UPDATED_ENGINE_LAB_SHA256 = "459e964cdb4844f3817958409e942837a15f817d251295aa06aed398566c93a3"
    var gameplayTimingAvailable = false
        private set
    const val BLOCK_SIZE = 0x80
    const val RECORD_SIZE = 0x218

    @Volatile var base: Long = 0L
        private set
    @Volatile var client: Long = 0L
        private set
    @Volatile private var ownerUid = 0L
    private var gameHost: GameAndroidRuntime? = null
    private val preAccountBootGuard = PreAccountBootGuard()
    @Volatile var singleWorkerRequested = false
        private set
    @Volatile var singleWorkerInstalled = false
        private set
    private var loadedEngineFile: File? = null
    private var loadedInstallation: EngineBridge.GameInstallation? = null
    private var discovery: BotDiscoveryServer? = null
    var report: (String) -> Unit = {}
    var audit: (String) -> Unit = {}
    @Volatile var startupRetryable = true
        private set
    @Volatile var savedDatabasePack: GameDatabaseUpdate.Pack? = null
        private set
    private val runtime = EngineWorkLoop()
    fun newControls() = runtime.Controls()
    private var heartbeatStarted = false
    @Volatile private var memoryPolicy = EngineMemoryPolicy.DEFAULT
    @Volatile var reusingFreedMemory = false
        private set

    private val nativeAvailable = try {
        System.loadLibrary("peerlinkbackend")
        true
    } catch (error: LinkageError) {
        AppState.appendLog("[ENGINE-HOST] native library unavailable: ${error.message}")
        false
    }

    private fun <T> onRuntime(action: () -> T): T = runtime.call(action)

    /** A small, version-pinned set of player edit records bundled with the app. */
    private fun stageEditSupplement(context: Context): File {
        val staged = File.createTempFile("peerlink-edit-work-", ".bin", context.cacheDir)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var size = 0L
            // AAPT expands assets with a .gz suffix and removes that suffix while
            // packaging. Keep the gzip bytes under a neutral extension so the
            // runtime sees the exact filename and compressed data it expects.
            GZIPInputStream(context.assets.open("game-host/editwork-supplement-11.1.1.dat")).use { input ->
                staged.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        size += count
                        check(size <= 1_842_080L) { "Player data supplement is too large" }
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            check(size == 1_842_080L && hash == "da2bd7c92c3417cf47d4916a52e8dee111fc3e5cab6a724bd427d6b0276cd29a") {
                "Player data supplement could not be verified"
            }
            return staged
        } catch (error: Exception) {
            staged.delete()
            throw error
        }
    }

    /** Refuse unknown builds before executing any absolute-offset calls. */
    private fun verifiedEngine(path: File, source: String, expectedSha: String): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        path.inputStream().buffered().use { input ->
            val bytes = ByteArray(128 * 1024)
            while (true) {
                val count = input.read(bytes)
                if (count < 0) break
                digest.update(bytes, 0, count)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        audit("[BOT-FILES] ENGINE_BUILD source=$source result=${if (actual == expectedSha) "PASS" else "FAIL"} " +
            "actualSHA256=$actual supportedSHA256=$expectedSha")
        return actual == expectedSha
    }

    private fun load(staged: File, installed: File?, updatedLab: Boolean): File? {
        loadedEngineFile?.let { return it }
        val expectedSha = if (updatedLab) UPDATED_ENGINE_LAB_SHA256 else ENGINE_SHA256
        fun loadVerified(file: File): Long =
            if (updatedLab) nativeLoadUpdatedLab(file.absolutePath) else nativeLoad(file.absolutePath)
        if (installed != null && installed.isFile && installed.canRead()) {
            val verified = try {
                verifiedEngine(installed, "installed", expectedSha)
            } catch (_: java.io.IOException) {
                false
            }
            if (verified) {
                // A read-only mapping of the game's installed ELF shares clean
                // pages with the foreground game, even in separate processes.
                base = loadVerified(installed)
                if (base != 0L) {
                    loadedEngineFile = installed
                    audit("[BOT-FILES] ENGINE_MAPPING source=installed")
                    return installed
                }
                audit("[BOT-FILES] ENGINE_MAPPING installed=rejected fallback=staged")
            }
        }
        if (!verifiedEngine(staged, "staged", expectedSha)) {
            report("Unsupported eFootball build — this bot test requires the verified 11.1.1 engine")
            return null
        }
        base = loadVerified(staged)
        if (base == 0L) return null
        loadedEngineFile = staged
        audit("[BOT-FILES] ENGINE_MAPPING source=staged")
        return staged
    }

    @Synchronized
    fun prepare(context: Context, uid: Long, singleWorker: Boolean = false,
                frameRest: Boolean = false, lightGraphics: Boolean = false): Boolean {
        if (preAccountBootGuard.blocksMatchPreparation()) {
            startupRetryable = false
            report("Restart the bot process after the engine startup check.")
            return false
        }
        return prepareRuntime(context, uid, singleWorker, frameRest, lightGraphics, false, false)
    }

    /**
     * Boot the original engine before an account is supplied, in the isolated
     * 11.2.1 lab only. A successful result means host startup succeeded; it
     * does not mean that the engine signed in or created a room. The process
     * must be restarted before ordinary match preparation.
     */
    @Synchronized
    internal fun bootBeforeAccountLab(context: Context, singleWorker: Boolean = false,
                                     frameRest: Boolean = false, lightGraphics: Boolean = false,
                                     originalLifecycle: Boolean = false): Boolean {
        val fresh = base == 0L && client == 0L && gameHost == null
        if (!preAccountBootGuard.claim(EngineBridge.updatedRoomLab(context), fresh)) {
            startupRetryable = false
            report("The pre-account engine check requires a fresh 11.2.1 test process.")
            return false
        }
        return prepareRuntime(context, 0L, singleWorker, frameRest, lightGraphics, true, originalLifecycle)
    }

    private fun prepareRuntime(context: Context, uid: Long, singleWorker: Boolean,
                               frameRest: Boolean, lightGraphics: Boolean, hostOnly: Boolean,
                               originalLifecycle: Boolean): Boolean {
        startupRetryable = true
        check(hostOnly || !originalLifecycle) { "The original lifecycle experiment is limited to the host probe" }
        if (!nativeAvailable || (!hostOnly && uid !in 1..0xffffffffL)) return false
        val app = context.applicationContext ?: context
        val installation = try {
            EngineBridge.requireSupportedInstallation(app)
        } catch (error: EngineBridge.InstallationUnavailable) {
            startupRetryable = false
            report(error.message.orEmpty())
            return false
        }
        if (loadedInstallation != null && loadedInstallation != installation) {
            startupRetryable = false
            report("Restart the bot session after updating eFootball.")
            return false
        }
        val selectedPack = try {
            GameDatabaseUpdate.selectedPack(app, installation.versionName)
        } catch (error: Exception) {
            startupRetryable = false
            report(error.message ?: "PeerLink could not check its saved eFootball data.")
            return false
        }
        if (client != 0L) {
            if (ownerUid == uid) {
                if (savedDatabasePack == selectedPack) return true
                report("Restart the bot session to change its eFootball data.")
                return false
            }
            AppState.appendLog("[ENGINE-HOST] another account owns this runtime; restart the app before switching")
            return false
        }
        return try {
            val journalDirectory = File(app.filesDir, "engine-events").apply { mkdirs() }
            val journalName = "${System.currentTimeMillis()}-${android.os.Process.myPid()}.log"
            val journalFile = File(journalDirectory, journalName)
            val journalOpened = nativeOpenJournal(journalFile.absolutePath)
            val keeperDirectory = File(app.filesDir, "keeper-events").apply { mkdirs() }
            val keeperOpened = nativeOpenKeeperJournal(File(keeperDirectory, journalName).absolutePath)
            val restartDirectory = File(app.filesDir, "restart-events").apply { mkdirs() }
            val restartOpened = nativeOpenRestartJournal(File(restartDirectory, journalName).absolutePath)
            audit("ENGINE_EVENT_JOURNAL opened=$journalOpened keeperTrace=$keeperOpened restartTrace=$restartOpened pid=${android.os.Process.myPid()}")
            if (journalOpened) {
                journal("APP_BUILD version=${com.peerlink.app.BuildConfig.VERSION_NAME} source=${com.peerlink.app.BuildConfig.SOURCE_COMMIT}")
            }
            for ((directory, opened) in listOf(journalDirectory to journalOpened, keeperDirectory to keeperOpened,
                restartDirectory to restartOpened)) {
                if (!opened) continue
                directory.listFiles()?.filter { it.isFile && it.name.matches(Regex("[0-9]+-[0-9]+\\.log")) }
                    ?.sortedByDescending { it.name }?.drop(8)?.forEach { it.delete() }
            }
            val engine = File(app.filesDir, "engine/libUE4.so")
            check(android.os.Build.VERSION.SDK_INT >= 31) { "Bot engine requires Android 12 or later" }
            if (!engine.isFile) return false
            val headless = BotRendering.headless(app)
            val deviceMemory = ActivityManager.MemoryInfo()
            app.getSystemService(ActivityManager::class.java).getMemoryInfo(deviceMemory)
            configureMemoryPolicy(headless, deviceMemory.totalMem, installation.versionName)
            // EngineBridge pins the staged library before this service starts.
            // Complete the asset scan and database decode before dlopen runs the
            // engine's constructors and increases the bot's resident memory.
            var readCacheAdvised = 0L
            val files = GameAssets.prepare(app, report, audit, allowMissingMatchResources = headless,
                releaseVerifiedCache = { file -> nativeReleaseVerifiedFileCache(file.absolutePath) },
                fingerprintPrivateFile = { file ->
                    if (!memoryPolicy.limitReadCache || file.length() < 32L * 1024 * 1024) {
                        GameFileIntegrity.fingerprintFile(file)
                    } else {
                        val descriptor = android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
                        android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                            GameFileIntegrity.fingerprint(input) { offset, length ->
                                if (nativeReleaseReadWindow(descriptor.fd, offset, length)) readCacheAdvised += length
                            }
                        }
                    }
                }, engineVersion = checkNotNull(installation.versionName),
                lightGraphics = headless && singleWorker && lightGraphics,
                preAccountHostOnly = hostOnly)
            journal("BOT_MEMORY_CACHE phase=verification_read advisedBytes=$readCacheAdvised")
            check(EngineBridge.installedGame(app) == installation) { "eFootball changed during bot startup." }
            val installedEngine = files.game.applicationInfo.nativeLibraryDir?.let { File(it, "libUE4.so") }
            val updatedLab = EngineBridge.updatedRoomLab(app) && installation.versionName == GameDatabaseSchema.CURRENT_VERSION
            val mappedEngine = onRuntime { load(engine, installedEngine, updatedLab) } ?: return false
            loadedInstallation = installation
            if (mappedEngine != engine) {
                val advised = nativeReleaseVerifiedFileCache(engine.absolutePath)
                audit("BOT_MEMORY_CACHE phase=unused_staged_engine advisedBytes=$advised")
            }
            if (headless) {
                val enabled = nativeEnableHeadless(base, files.useMissingMatchResourceFallback)
                audit("[BOT-FILES] HEADLESS_SETUP result=${if (enabled) "PASS" else "FAIL"} ${nativeHeadlessDiagnostics(base)}")
                if (!enabled) {
                    startupRetryable = false
                    error("The graphics-free bot could not start. Export diagnostics for the startup details.")
                }
            }
            // Process lifetime choice. Never change a pool that may already be running.
            if (gameHost == null && !singleWorkerRequested && headless && updatedLab && singleWorker) {
                singleWorkerRequested = true
                val result = nativeStartSingleWorker(base)
                singleWorkerInstalled = result == 1
                val state = when (result) {
                    1 -> "installed"
                    -2 -> "image_mismatch"
                    -3 -> "already_initialized"
                    -4 -> "mapping_unchanged"
                    else -> "unavailable"
                }
                val detail = "BOT_ENGINE_WORKERS requested=1 status=$state"
                audit(detail)
                journal(detail)
            }
            if (headless) gameplayTimingAvailable = nativeInstallGameplayTiming(base, updatedLab && frameRest)
            report("Starting bot simulation")
            check(nativeConfigureFiles(base, File(files.root, "assets").absolutePath)) { "Bot asset directory is unavailable" }
            // NativeActivity creates its own NativeCode. Its surface belongs
            // to the bot service and is never launched as a display task.
            if (gameHost == null) gameHost = GameAndroidRuntime.create(app, files.game, files.root, mappedEngine, originalLifecycle)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120)
            var nextReport = 0L
            var lastStartupInfo = ""
            while (!nativeApplicationReady(base)) {
                if (headless && nativeHeadlessState(base) < 0) {
                    startupRetryable = false
                    audit("[BOT-FILES] HEADLESS_INITIALIZE result=FAIL ${nativeHeadlessDiagnostics(base)}")
                    error("The graphics-free bot could not initialize. Export diagnostics for the startup details.")
                }
                if (System.nanoTime() >= nextReport) {
                    lastStartupInfo = nativeStartupInfo(base)
                    android.util.Log.i("PeerlinkEngineHost", lastStartupInfo)
                    nextReport = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                }
                check(System.nanoTime() < deadline) {
                    if (hostOnly && lastStartupInfo.isNotBlank()) "Bot simulation startup timed out; $lastStartupInfo"
                    else "Bot simulation startup timed out"
                }
                Thread.sleep(200)
            }
            if (headless) {
                val initialized = nativeHeadlessState(base) == 1
                audit("[BOT-FILES] HEADLESS_INITIALIZE result=${if (initialized) "PASS" else "FAIL"} ${nativeHeadlessDiagnostics(base)}")
                if (!initialized) {
                    startupRetryable = false
                    error("Graphics-free bot did not initialize")
                }
            }
            if (hostOnly) {
                checkNotNull(gameHost).engineReady()
                audit("[BOT-FILES] PRE_ACCOUNT_HOST result=READY login=not_checked room=not_checked")
                report("Game engine started; sign-in has not been checked.")
                return true
            }
            check(files.savedDatabasePack == selectedPack) { "The selected update changed during startup. Try again." }
            check(savedDatabasePack == null || savedDatabasePack == selectedPack) {
                "Restart the bot session to change its eFootball data."
            }
            check(onRuntime { nativeLoadDatabase(base, files.database.absolutePath) }) { "Bot game database could not start" }
            if (selectedPack != null) {
                report("Loading the saved eFootball update")
                startupRetryable = false
                val result = onRuntime {
                    if (updatedLab) nativeApplyUpdatedDatabaseLab(base, selectedPack.playerCount)
                    else nativeApplySavedDatabase(base, selectedPack.playerCount)
                }
                audit("[BOT-FILES] SAVED_DATABASE_UPDATE result=$result SHA256=${selectedPack.fingerprint.sha256}")
                check(result == 1) {
                    when (result) {
                        -2, -3 -> "The engine could not open the saved eFootball update."
                        -4 -> "The engine could not reload its database."
                        -5 -> "The engine loaded different player data from the saved update."
                        -6 -> "The engine timed out loading the saved eFootball update."
                        -7 -> "Restart the bot session before retrying the saved update."
                        else -> "The bot's database was unavailable."
                    }
                }
                savedDatabasePack = selectedPack
                startupRetryable = true
            } else if (installation.versionName == GameDatabaseSchema.LEGACY_VERSION) {
                val editSupplement = stageEditSupplement(app)
                try {
                    check(onRuntime { nativeMergeEditRecords(base, editSupplement.absolutePath) }) {
                        "Bot player data could not be prepared"
                    }
                } finally {
                    editSupplement.delete()
                }
            } else {
                error("The updated game's player data has not yet been verified for the bot.")
            }
            // The original Java resume callback checks kernel phase == 1.
            // Framework onResume runs before our native window is attached;
            // deliver its game-side notification once after the kernel/data
            // startup, matching the successful full-application host.
            gameHost?.engineReady()
            onRuntime {
                check(EngineBridge.installedGame(app) == installation) { "eFootball changed during bot startup." }
                if (headless) {
                    if (discovery == null) discovery = BotDiscoveryServer(audit)
                    check(nativeConfigureLocalDiscovery(base, BotDiscoveryServer.ADDRESS)) {
                        "The bot's local connection settings were rejected"
                    }
                }
                client = nativeStart(base, uid)
                if (client == 0L) return@onRuntime false
                ownerUid = uid
                releaseUnusedMemory("engine_prepared")
                // The original application's game thread owns heartbeat, message
                // dispatch and model updates. A second manual tick races it.
                report("Bot simulation started — waiting for your game")
                true
            }
        } catch (error: Exception) {
            report("Bot could not start: ${error.cause?.message ?: error.message}")
            false
        } catch (error: LinkageError) {
            report("Bot engine unavailable: ${error.message}")
            false
        }
    }

    fun setPeers(record: ByteArray): Boolean = record.size == RECORD_SIZE && onRuntime {
        client != 0L && nativeSetPeers(base, record)
    }

    /** Accepted by the original session manager; does not assert connectivity. */
    fun openSession(peerUid: Long, connectingStart: Long): Boolean = onRuntime {
        client != 0L && nativeOpenSession(base, peerUid, connectingStart)
    }
    fun beginIntroduction(peerUid: Long, connectingStart: Long): Boolean = onRuntime {
        client != 0L && nativeBeginIntroduction(base, peerUid, connectingStart)
    }
    fun transportIoReady(): Int = onRuntime { if (client == 0L) -1 else nativeTransportIoReady(base) }
    internal fun userSyncLab(start: Boolean): Int = onRuntime {
        if (!com.peerlink.app.BuildConfig.UPDATED_ENGINE_ROOM_LAB || client == 0L) -1
        else nativeUserSyncLab(base, start)
    }
    internal fun contextProbeLab(): Int = onRuntime {
        if (!com.peerlink.app.BuildConfig.UPDATED_ENGINE_ROOM_LAB || client == 0L) -1
        else nativeContextProbeLab(base)
    }
    internal fun bindLoginUidLab(): Int = onRuntime {
        if (!com.peerlink.app.BuildConfig.UPDATED_ENGINE_ROOM_LAB || client == 0L) -1
        else nativeBindLoginUidLab(base)
    }
    internal fun matchResourcesLab(): Int = onRuntime {
        if (!com.peerlink.app.BuildConfig.UPDATED_ENGINE_ROOM_LAB || client == 0L) -1
        else nativeMatchResourcesLab(base)
    }
    internal fun matchContextLab(input: ByteArray): Long = onRuntime {
        if (!com.peerlink.app.BuildConfig.UPDATED_ENGINE_ROOM_LAB || client == 0L || input.size !in 42..616)
            return@onRuntime -100L
        val cache = gameHost?.activity()?.cacheDir ?: return@onRuntime -101L
        val file = File.createTempFile("lab-match-context-", ".dto", cache)
        try {
            file.writeBytes(input)
            nativeMatchContextLab(base, file.absolutePath)
        } finally {
            file.delete()
        }
    }
    internal fun matchRulesLab(input: ByteArray): Long = onRuntime {
        if (!com.peerlink.app.BuildConfig.UPDATED_ENGINE_ROOM_LAB || client == 0L || input.size !in 72..776)
            return@onRuntime -100L
        val cache = gameHost?.activity()?.cacheDir ?: return@onRuntime -101L
        val file = File.createTempFile("lab-match-rules-", ".dto", cache)
        try {
            file.writeBytes(input)
            nativeMatchRulesLab(base, file.absolutePath)
        } finally {
            file.delete()
        }
    }
    internal fun settingsSyncLab(start: Boolean): Int = onRuntime {
        if (!com.peerlink.app.BuildConfig.UPDATED_ENGINE_ROOM_LAB || client == 0L) return@onRuntime -1
        nativeSettingsSyncLab(base, start)
    }
    internal fun matchReportingLab(start: Boolean): Int = onRuntime {
        if (!com.peerlink.app.BuildConfig.UPDATED_ENGINE_ROOM_LAB || client == 0L) return@onRuntime -1
        nativeMatchReportingLab(base, start)
    }
    internal fun preMenuLab(start: Boolean): Int = onRuntime {
        if (!com.peerlink.app.BuildConfig.UPDATED_ENGINE_ROOM_LAB || client == 0L) return@onRuntime -1
        nativePreMenuLab(base, start)
    }
    internal fun previewLab(diagnostics: Boolean): Long = onRuntime {
        if (!com.peerlink.app.BuildConfig.UPDATED_ENGINE_ROOM_LAB || client == 0L) return@onRuntime -1L
        nativePreviewLab(base, diagnostics)
    }
    internal fun introLab(diagnostics: Boolean, startPitch: Boolean): Long = onRuntime {
        if (!com.peerlink.app.BuildConfig.UPDATED_ENGINE_ROOM_LAB || client == 0L) return@onRuntime -1L
        nativeIntroLab(base, diagnostics, startPitch)
    }

    fun configureTurn(input: ByteArray): Boolean = onRuntime {
        client != 0L && nativeConfigureTurn(base, input)
    }

    internal fun configureServerSettings(settings: MatchServerSettings): Boolean = onRuntime {
        client != 0L && nativeConfigureServerSettings(base, settings.revisionCheck,
            settings.protocolOptions, settings.onlineOptions, settings.slowdownThresholds.toIntArray())
    }

    fun databaseDiagnostics(): String = onRuntime { nativeDatabaseDiagnostics(base) }
    fun verifySavedDatabase(): Boolean = onRuntime {
        val pack = savedDatabasePack
        pack != null && if (pack.engineVersion == GameDatabaseSchema.CURRENT_VERSION &&
            com.peerlink.app.BuildConfig.UPDATED_ENGINE_ROOM_LAB)
            nativeVerifyUpdatedDatabaseLab(base, pack.playerCount) else nativeVerifySavedDatabase(base, pack.playerCount)
    }
    fun networkStartupDiagnostics(): String = onRuntime {
        nativeNetworkStartupDiagnostics(base) + " " + (discovery?.diagnostics() ?: "localStunReady=false")
    }
    fun loadingDiagnostics(): String = onRuntime { nativeLoadingDiagnostics(base) }
    fun turnRequest(): ByteArray? = onRuntime { if (client == 0L) null else nativeTurnRequest(base) }

    fun turnAddress(): ByteArray? = onRuntime { if (client == 0L) null else nativeTurnAddress(base) }

    fun peerTurnAddress(input: ByteArray): Boolean = onRuntime {
        client != 0L && nativePeerTurnAddress(base, input)
    }

    /** Compatibility status query, derived only from published native states.
     * The SDK's check routine performs network work and belongs to the app's
     * original runtime; it must never be called by a status watcher. */
    fun check(): Long = if (EngineSnapshot(snapshot(passive = true)).transportConnected) 1L else 0L

    fun buildBlock(family: Int, address: String, port: Int): ByteArray? = onRuntime {
        if (base == 0L) return@onRuntime null
        val pointer = nativeAlloc(BLOCK_SIZE)
        if (pointer == 0L) return@onRuntime null
        try {
            if (nativeBuildBlock(base, pointer, family, address, port) == 0L) null
            else ByteArray(BLOCK_SIZE).also { nativeRead(pointer, it) }
        } finally {
            nativeFree(pointer)
        }
    }

    /** Original SDK input layout; NAT words are 32-bit values, not pointers. */
    fun buildPeerRecord(
        peerId: Long,
        v4Host: String, v4HostPort: Int, v4Reflexive: String, v4ReflexivePort: Int, v4NatType: Long,
        v6Host: String, v6HostPort: Int, v6Reflexive: String, v6ReflexivePort: Int, v6NatType: Long,
    ): ByteArray? {
        if (peerId !in 1..0xffffffffL || v4NatType !in 0..0xffffffffL || v6NatType !in 0..0xffffffffL) return null
        val blocks = listOf(
            0x00c to (buildBlock(1, v4Host, v4HostPort) ?: return null),
            0x08c to (buildBlock(1, v4Reflexive, v4ReflexivePort) ?: return null),
            0x110 to (buildBlock(2, v6Host, v6HostPort) ?: return null),
            0x190 to (buildBlock(2, v6Reflexive, v6ReflexivePort) ?: return null),
        )
        return ByteArray(RECORD_SIZE).also { record ->
            putInt(record, 8, peerId.toInt())
            for ((offset, block) in blocks) block.copyInto(record, offset)
            putInt(record, 0x10c, v4NatType.toInt())
            putInt(record, 0x210, v6NatType.toInt())
            putInt(record, 0x214, -1)
            // The JNI adapter supplies the original interface vtable in its
            // owned copy before submitting the record to the original SDK.
        }
    }

    private fun putInt(bytes: ByteArray, offset: Int, value: Int) {
        for (i in 0..3) bytes[offset + i] = (value ushr (8 * i)).toByte()
    }

    private fun storeSquad(squad: ByteArray): File {
        val root = File(gameHost!!.activity().filesDir.parentFile, "match-inputs").apply { mkdirs() }
        return File(root, "squad.dto").apply { writeBytes(squad) }
    }

    fun prepareChannels(peerUid: Long, squad: ByteArray, homeUid: Long): Boolean = onRuntime {
        if (client == 0L || peerUid == ownerUid || (homeUid != ownerUid && homeUid != peerUid)) return@onRuntime false
        nativePrepareChannels(base, peerUid, homeUid, storeSquad(squad).absolutePath)
    }

    fun setupMatch(peerUid: Long, gameId: Long, sid: String, category: String,
                   keyword: String, squad: ByteArray, roomRules: ByteArray,
                   extraSetupTime: Boolean = false): Boolean = onRuntime {
        if (client == 0L || peerUid == ownerUid || gameId <= 0) return@onRuntime false
        val squadFile = storeSquad(squad)
        val root = squadFile.parentFile!!
        val sidBytes = sid.toByteArray(Charsets.UTF_8)
        val categoryBytes = category.toByteArray(Charsets.UTF_8)
        val keywordBytes = keyword.toByteArray(Charsets.ISO_8859_1)
        require(sidBytes.size in 1..512 && categoryBytes.size in 1..64 && keywordBytes.size == 8)
        val input = java.nio.ByteBuffer.allocate(32 + sidBytes.size + categoryBytes.size + 8)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val teamId = java.nio.ByteBuffer.wrap(squad).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(12)
        input.put(byteArrayOf(82, 71, 73, 49)).putInt(ownerUid.toInt()).putLong(gameId)
            .putInt(teamId).putInt(sidBytes.size).putInt(categoryBytes.size).putInt(8)
            .put(sidBytes).put(categoryBytes).put(keywordBytes)
        val contextFile = File(root, "context.dto").apply { writeBytes(input.array()) }
        require(roomRules.size in 72..776) { "The room's native match rules are missing or invalid" }
        val rulesFile = File(root, "room-rules.dto").apply { writeBytes(roomRules) }
        nativeSetupMatch(base, peerUid, squadFile.absolutePath, contextFile.absolutePath, rulesFile.absolutePath, extraSetupTime)
    }

    fun snapshot(passive: Boolean = false): LongArray = onRuntime {
        if (base == 0L) LongArray(35) else nativeSnapshot(base, passive)
    }
    fun advanceMatch(controllerAllowed: Boolean): Int = onRuntime {
        if (base == 0L) -1 else nativeAdvanceMatch(base, controllerAllowed)
    }
    fun beforeKickoff(): Boolean = onRuntime { base != 0L && nativeBeforeKickoff(base) }
    data class PlayingPoll(val stage: Int, val values: LongArray?)
    fun pollPlayingMatch(controllerAllowed: Boolean): PlayingPoll = onRuntime {
        val stage = advanceMatch(controllerAllowed)
        PlayingPoll(stage, if (stage >= 0) snapshot() else null)
    }
    fun inputKey(code: Int, down: Boolean): Boolean = onRuntime {
        if (base == 0L) false else nativeInputKey(base, code, if (down) 0 else 1)
    }
    internal fun passLab(down: Boolean): Boolean = onRuntime {
        base != 0L && nativePassLab(base, down)
    }
    fun halftimeConfirm(presentation: Boolean): Boolean = onRuntime {
        base != 0L && nativeHalftimeConfirm(base, presentation)
    }
    fun playState(afterFrame: Int = 0): BotPlayState? = BotPlayState.decode(onRuntime {
        if (base == 0L) null else nativePlayState(base, afterFrame)
    })
    enum class ButtonInput { MOTION_FAILED, AIMED, PRESSED }

    fun aimAndPress(aim: BotStick?, action: BotAction): ButtonInput = onRuntime {
        when {
            base == 0L -> ButtonInput.MOTION_FAILED
            aim != null && !nativeInputMotion(base, aim.x, aim.y, if (aim.sprint) 1f else 0f) -> ButtonInput.MOTION_FAILED
            nativeInputKey(base, action.key, 0) -> ButtonInput.PRESSED
            else -> ButtonInput.AIMED
        }
    }
    fun inputMotion(x: Float, y: Float, dash: Boolean): Boolean = onRuntime {
        base != 0L && nativeInputMotion(base, x, y, if (dash) 1f else 0f)
    }
    fun neutral() = onRuntime { if (base != 0L) nativeNeutralInput(base) }
    fun probeController(): Boolean = onRuntime { base != 0L && nativeProbeController(base) }
    fun journal(line: String) { if (nativeAvailable) nativeJournal(line) }
    fun setupMemoryGroups(checkpoint: String): String = if (nativeAvailable) {
        nativeSetupMemoryGroups(checkpoint == "baseline", checkpoint == "setup_followup")
    } else "status=unavailable"
    fun probeHeapRecording(): Boolean = nativeAvailable && nativeHeapRecordingProbe(BotHeapRecording.PROBE_BYTES)
    fun configureMemoryPolicy(headless: Boolean, totalRamBytes: Long, engineVersion: String?) {
        val policy = EngineMemoryPolicy.select(headless, totalRamBytes, engineVersion)
        memoryPolicy = policy
        audit("BOT_MEMORY_POLICY engineVersion=$engineVersion limitReadCache=${policy.limitReadCache} " +
            "trimLegacyHeap=${policy.trimLegacyHeap}")
    }
    fun reclaimMatchPool() {
        val loaded = base
        if (nativeAvailable && memoryPolicy.trimLegacyHeap && loaded != 0L) nativeReclaimMatchPool(loaded)
    }
    fun reuseFreedMemoryDuringPlay() = onRuntime {
        if (base == 0L || reusingFreedMemory) return@onRuntime
        reusingFreedMemory = nativeSetEagerMemoryRelease(false)
        journal("BOT_ALLOCATOR phase=match_start reuse=$reusingFreedMemory")
    }

    fun finishMemoryReuse(reason: String) {
        runtime.execute {
            if (!reusingFreedMemory) return@execute
            val restored = nativeSetEagerMemoryRelease(true)
            if (restored) {
                reusingFreedMemory = false
                if (reason == "round_end") releaseUnusedMemory(reason)
            }
            journal("BOT_ALLOCATOR phase=$reason reuse=$reusingFreedMemory eagerRestored=$restored")
        }
    }

    fun releaseUnusedMemory(trigger: String) = onRuntime {
        val started = android.os.SystemClock.elapsedRealtime()
        val engineCacheDropped = if (memoryPolicy.trimLegacyHeap) nativeReleaseEngineCache(base) else -3L
        val result = nativeReleaseUnusedMemory()
        val elapsed = android.os.SystemClock.elapsedRealtime() - started
        // The sampler already measures PSS off this thread during loading.
        audit("BOT_MEMORY_RECLAIM trigger=$trigger eagerRelease=${result and 2 != 0} " +
            "purgeAccepted=${result and 1 != 0} durationMs=$elapsed engineCacheDroppedBytes=$engineCacheDropped")
    }
    fun probePreviewCallback(): Boolean = onRuntime { base != 0L && nativePreviewProbe(base) }
    fun stopPreview() = onRuntime { if (base != 0L) nativeStopPreview(base) }
    fun closeHost() {
        stopPreview(); gameHost?.close(); gameHost = null
        discovery?.close(); discovery = null
    }

    private external fun nativeLoad(path: String): Long
    private external fun nativeLoadUpdatedLab(path: String): Long
    private external fun nativeApplyUpdatedDatabaseLab(base: Long, expectedPlayers: Int): Int
    private external fun nativeVerifyUpdatedDatabaseLab(base: Long, expectedPlayers: Int): Boolean
    private external fun nativeInstallGameplayTiming(base: Long, frameRest: Boolean): Boolean
    external fun nativeSetupRest(waiting: Boolean)
    external fun nativeRoomWaiting(alone: Boolean, retiring: Boolean)
    external fun nativeBotCpuSnapshot(tid: Int): LongArray?
    external fun nativeSelectTickThread(tid: Int, sampleRunQueue: Boolean)
    external fun nativeDrainTickTiming(tid: Int): String?
    external fun nativeSetHiddenPitchPlay(active: Boolean)
    external fun nativeBotMediaBindings(): Int
    external fun nativeBotMedia(active: Boolean): Int
    external fun nativeSetDetailedMatchChecks(enabled: Boolean)
    private external fun nativeOpenJournal(path: String): Boolean
    private external fun nativeOpenKeeperJournal(path: String): Boolean
    private external fun nativeOpenRestartJournal(path: String): Boolean
    private external fun nativeJournal(line: String)
    private external fun nativeStartSingleWorker(base: Long): Int
    external fun nativeSingleWorkerThread(base: Long, game: Int): Int
    private external fun nativeEnableHeadless(base: Long, missingMatchResources: Boolean): Boolean
    private external fun nativeHeadlessState(base: Long): Int
    private external fun nativeHeadlessDiagnostics(base: Long): String
    private external fun nativeConfigureLocalDiscovery(base: Long, address: String): Boolean
    private external fun nativeBeginIntroduction(base: Long, peer: Long, connectingStart: Long): Boolean
    private external fun nativeTransportIoReady(base: Long): Int
    private external fun nativeConfigureTurn(base: Long, input: ByteArray): Boolean
    private external fun nativeConfigureServerSettings(base: Long, revisionCheck: Boolean,
        protocolOptions: String, onlineOptions: String, slowdownThresholds: IntArray): Boolean
    private external fun nativeDatabaseDiagnostics(base: Long): String
    private external fun nativeNetworkStartupDiagnostics(base: Long): String
    private external fun nativeLoadingDiagnostics(base: Long): String
    private external fun nativeTurnRequest(base: Long): ByteArray?
    private external fun nativeTurnAddress(base: Long): ByteArray?
    private external fun nativePeerTurnAddress(base: Long, input: ByteArray): Boolean
    private external fun nativeConfigureFiles(base: Long, assets: String): Boolean
    private external fun nativeMergeEditRecords(base: Long, path: String): Boolean
    private external fun nativeApplicationReady(base: Long): Boolean
    private external fun nativeStartupInfo(base: Long): String
    private external fun nativeLoadDatabase(base: Long, path: String): Boolean
    private external fun nativeApplySavedDatabase(base: Long, expectedPlayers: Int): Int
    private external fun nativeVerifySavedDatabase(base: Long, expectedPlayers: Int): Boolean
    private external fun nativeUserSyncLab(base: Long, start: Boolean): Int
    private external fun nativeContextProbeLab(base: Long): Int
    private external fun nativeBindLoginUidLab(base: Long): Int
    private external fun nativeMatchResourcesLab(base: Long): Int
    private external fun nativeMatchContextLab(base: Long, path: String): Long
    private external fun nativeMatchRulesLab(base: Long, path: String): Long
    private external fun nativeSettingsSyncLab(base: Long, start: Boolean): Int
    private external fun nativeMatchReportingLab(base: Long, start: Boolean): Int
    private external fun nativePreMenuLab(base: Long, start: Boolean): Int
    private external fun nativePreviewLab(base: Long, diagnostics: Boolean): Long
    private external fun nativeIntroLab(base: Long, diagnostics: Boolean, startPitch: Boolean): Long
    private external fun nativePrepareChannels(base: Long, peer: Long, home: Long, squad: String): Boolean
    private external fun nativeSetupMatch(base: Long, peer: Long, squad: String, context: String,
                                          roomRules: String, extraSetupTime: Boolean): Boolean
    private external fun nativeSnapshot(base: Long, passive: Boolean): LongArray
    private external fun nativeAdvanceMatch(base: Long, controllerAllowed: Boolean): Int
    private external fun nativeBeforeKickoff(base: Long): Boolean
    private external fun nativeReleaseUnusedMemory(): Int
    private external fun nativeSetEagerMemoryRelease(eager: Boolean): Boolean
    private external fun nativeSetupMemoryGroups(baseline: Boolean, last: Boolean): String
    private external fun nativeHeapRecordingProbe(bytes: Int): Boolean
    private external fun nativeReleaseReadWindow(fd: Int, offset: Long, length: Long): Boolean
    private external fun nativeReclaimMatchPool(base: Long)
    private external fun nativeReleaseEngineCache(base: Long): Long
    private external fun nativeReleaseVerifiedFileCache(path: String): Long
    private external fun nativeHalftimeConfirm(base: Long, presentation: Boolean): Boolean
    private external fun nativeInputKey(base: Long, code: Int, action: Int): Boolean
    private external fun nativePassLab(base: Long, down: Boolean): Boolean
    private external fun nativePlayState(base: Long, afterFrame: Int): IntArray?
    private external fun nativeInputMotion(base: Long, x: Float, y: Float, dash: Float): Boolean
    private external fun nativeNeutralInput(base: Long)
    private external fun nativeProbeController(base: Long): Boolean
    private external fun nativePreviewProbe(base: Long): Boolean
    private external fun nativeStopPreview(base: Long)
    private external fun nativeStart(base: Long, uid: Long): Long
    private external fun nativeSetPeers(base: Long, record: ByteArray): Boolean
    private external fun nativeOpenSession(base: Long, peer: Long, connectingStart: Long): Boolean
    private external fun nativeCall(base: Long, offset: Long, a0: Long, a1: Long, a2: Long, a3: Long): Long
    private external fun nativeAlloc(size: Int): Long
    private external fun nativeFree(address: Long)
    private external fun nativeRead(address: Long, bytes: ByteArray)
    private external fun nativeBuildBlock(base: Long, destination: Long, family: Int, address: String, port: Int): Long
}
