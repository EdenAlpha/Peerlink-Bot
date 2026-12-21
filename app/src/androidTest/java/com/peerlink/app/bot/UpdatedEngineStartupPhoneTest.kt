package com.peerlink.app.bot

import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.peerlink.app.BuildConfig
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A reason to try an input, not a claim that the player possesses the ball.
 * The 11.1 bot checks distance because the native owner can be stale. Require
 * complete coordinates and an unambiguous selected player by the ball.
 */
private fun nearbySelectedPlayerCandidate(s: LongArray): Boolean {
    if (s.size < 87 || s[11] != 1L || s[29] != 1L || s[37] != 1L ||
        s[35] !in 0L..1L || s[36] !in 0L..21L || s[36] / 11 != s[35] ||
        s[13] !in 0L..1350L || s[15] !in 0L..149L) return false
    var nearest = -1
    var first = Double.POSITIVE_INFINITY
    var second = Double.POSITIVE_INFINITY
    for (player in 0 until 22) {
        val x = s[43 + 2 * player]
        val z = s[44 + 2 * player]
        if (x == Long.MIN_VALUE || z == Long.MIN_VALUE) return false
        val distance = kotlin.math.hypot((x - s[12]).toDouble(), (z - s[14]).toDouble())
        if (distance < first) { second = first; first = distance; nearest = player }
        else if (distance < second) second = distance
    }
    return nearest.toLong() == s[36] && first <= 1450 && second - first >= 650
}

/** Runs the updated engine in the disposable test app; room creation is opt-in. */
@RunWith(AndroidJUnit4::class)
class UpdatedEngineStartupPhoneTest {
    private external fun labLoad(path: String): Long
    private external fun labEnableHeadless(base: Long): Boolean
    private external fun labHeadlessState(base: Long): Int
    private external fun labHeadlessDiagnostics(): String
    private external fun labConfigureFiles(base: Long, assets: String): Boolean
    private external fun labApplicationReady(base: Long): Boolean
    private external fun labStartupInfo(base: Long): String
    private external fun labLoadDatabase(base: Long, directory: String): Boolean
    private external fun labDatabaseHasStadiums(base: Long): Boolean
    private external fun labDatabaseImportUsed(base: Long): Boolean
    private external fun labApplyUpdatedArchive(base: Long, expectedPlayers: Int): Int
    private external fun labConfigureLocalDiscovery(base: Long, address: String): Boolean
    private external fun labOpenRestart(path: String): Boolean
    private external fun labStartClient(base: Long, uid: Long): Long
    private external fun labTurnRequest(base: Long): ByteArray?
    private external fun labConfigureTurn(base: Long, input: ByteArray): Boolean
    private external fun labBuildBlock(base: Long, family: Int, address: String, port: Int): ByteArray?
    private external fun labSetPeers(base: Long, record: ByteArray): Boolean
    private external fun labBeginIntroduction(base: Long, peer: Long, connectingStart: Long): Boolean
    private external fun labTransportIoReady(base: Long): Int
    private external fun labOpenSession(base: Long, peer: Long, connectingStart: Long): Boolean
    private external fun labPrepareChannels(base: Long, peer: Long, home: Long, path: String): Boolean
    private external fun labUserSync(base: Long, start: Boolean): Int
    private external fun labNormalSetup(base: Long, peer: Long, squad: String, context: String, rules: String): Boolean
    private external fun labNormalAdvance(base: Long): Int
    private external fun labNormalInput(base: Long, key: Int, down: Boolean): Boolean
    private external fun labNormalMotion(base: Long, x: Float, y: Float, dash: Float): Boolean
    private external fun labHalftimeConfirm(base: Long): Boolean
    private external fun labNormalPlayState(base: Long, afterFrame: Int): IntArray?
    private external fun labContextProbe(base: Long): Int
    private external fun labBindLoginUid(base: Long): Int
    private external fun labMatchResources(base: Long): Int
    private external fun labMatchContext(base: Long, path: String): Long
    private external fun labMatchRules(base: Long, path: String): Long
    private external fun labSettingsSync(base: Long, start: Boolean): Int
    private external fun labMatchReporting(base: Long, start: Boolean): Int
    private external fun labPreMenu(base: Long, start: Boolean): Int
    private external fun labPreview(base: Long, diagnostics: Boolean): Long
    private external fun labIntro(base: Long, diagnostics: Boolean, startPitch: Boolean): Long
    private external fun labProbeController(base: Long): Boolean
    private external fun labPass(base: Long, down: Boolean): Boolean
    private external fun labDatabaseDiagnostics(base: Long): String
    private external fun labLoadingDiagnostics(base: Long): String
    private external fun labSnapshot(base: Long): LongArray?
    private external fun labConfigureServerSettings(base: Long, revision: Boolean, protocol: String,
        online: String, thresholds: IntArray): Boolean
    private external fun labServerSettingsState(base: Long): IntArray?
    private external fun labVerifySquadMetadata(base: Long, account: Int, path: String): Int
    private external fun labVerifySquadParameters(base: Long, account: Int, path: String): Int
    private external fun labLiveSquadMetadata(base: Long, side: Int, account: Int, path: String, install: Boolean): Int
    private external fun labLivePlayerCache(base: Long, account: Int, path: String, install: Boolean): Int

    @Test
    fun nearbyPlayerCheckRejectsAmbiguousOrMissingState() {
        fun fixture(): LongArray = LongArray(87).also { s ->
            s[11] = 1; s[13] = 108; s[29] = 1; s[35] = 0; s[36] = 9; s[37] = 1; s[38] = 0
            for (player in 0 until 22) { s[43 + 2 * player] = 10_000L + player * 200; s[44 + 2 * player] = 20_000 }
            s[43 + 2 * 9] = 400; s[44 + 2 * 9] = 0
        }
        assertTrue(nearbySelectedPlayerCandidate(fixture())) // Reported owner 0 is far away.
        assertFalse(nearbySelectedPlayerCandidate(fixture().also { it[37] = 0 }))
        assertFalse(nearbySelectedPlayerCandidate(fixture().also { it[36] = 10 }))
        assertFalse(nearbySelectedPlayerCandidate(fixture().also { it[43 + 2 * 9] = 2000 }))
        assertFalse(nearbySelectedPlayerCandidate(fixture().also { it[43 + 2 * 10] = 800; it[44 + 2 * 10] = 0 }))
        assertFalse(nearbySelectedPlayerCandidate(fixture().also { it[43 + 2 * 10] = Long.MIN_VALUE }))
        assertFalse(nearbySelectedPlayerCandidate(fixture().also { it[15] = 150 }))
        assertFalse(nearbySelectedPlayerCandidate(fixture().copyOf(43)))
    }

    @Test(timeout = 900_000)
    fun initializesUpdatedEngineAndDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName.endsWith(".enginetest"))
        val args = InstrumentationRegistry.getArguments()
        val combinedRoom = args.getString("combinedRoom") == "true"
        val verifyTurn = args.getString("verifyTurn") == "true"
        val secondEngine = args.getString("secondEngine") == "true"
        val connectTwo = args.getString("connectTwo") == "true"
        val verifyDataChannels = args.getString("verifyDataChannels") == "true"
        val verifyMetadata = args.getString("verifyMetadata") == "true"
        val verifyUserSync = args.getString("verifyUserSync") == "true"
        val inspectMatchContext = args.getString("inspectMatchContext") == "true"
        val bindLoginUid = args.getString("bindLoginUid") == "true"
        val verifyMatchResources = args.getString("verifyMatchResources") == "true"
        val verifyMatchContext = args.getString("verifyMatchContext") == "true"
        val verifyMatchRules = args.getString("verifyMatchRules") == "true"
        val inspectSettingsSync = args.getString("inspectSettingsSync") == "true"
        val inspectMatchReporting = args.getString("inspectMatchReporting") == "true"
        val inspectPreMenu = args.getString("inspectPreMenu") == "true"
        val ownedSquadFixture = args.getString("ownedSquadFixture") == "true"
        val authenticatedPair = args.getString("authenticatedPair") == "true"
        val inspectPreview = args.getString("inspectPreview") == "true"
        val inspectPostPreview = args.getString("inspectPostPreview") == "true"
        val inspectIntro = args.getString("inspectIntro") == "true"
        val inspectKickoff = args.getString("inspectKickoff") == "true"
        val inspectPass = args.getString("inspectPass") == "true"
        check(!authenticatedPair || (secondEngine && connectTwo && inspectPreMenu && !combinedRoom)) {
            "An authenticated lab pair requires the complete two-engine pre-menu test"
        }
        check(!inspectPreview || authenticatedPair) { "Preview test requires the authenticated lab pair" }
        check(!inspectPostPreview || inspectPreview) { "Post-preview observation requires the preview test" }
        check(!inspectIntro || inspectPreview) { "Introduction test requires the preview test" }
        check(!inspectKickoff || inspectIntro) { "Kickoff test requires the introduction test" }
        check(!inspectPass || inspectKickoff) { "Pass test requires the kickoff test" }
        val profile = args.getString("profilePair") == "true"
        if (profile) {
            check(EngineBridge.updatedRoomLab(context) && MatchWork.singleAvailable(context))
            check(authenticatedPair && !ownedSquadFixture && verifyMetadata &&
                listOf("normalSetupProbe", "normalFlowProbe", "automationProbe").all { args.getString(it) == "true" })
        }
        val pair = if (authenticatedPair) UpdatedAuthenticatedPair.login(context, profile) else null
        val firstUid = pair?.owner?.uid ?: 123L
        val secondUid = pair?.guest?.uid ?: 456L
        check(firstUid in 1..0xffffffffL && secondUid in 1..0xffffffffL && firstUid != secondUid)
        val nonParticipant = (1L..3L).first { it != firstUid && it != secondUid }
        check(args.getString("verifyLivePlayerCache") != "true" || args.getString("verifyLiveSquadMetadata") == "true") {
            "A player-cache test requires the synthetic live-team lab"
        }
        check(!verifyDataChannels || connectTwo) { "A data-channel test requires two connected engines" }
        check(!verifyMetadata || verifyDataChannels) { "A metadata test requires connected data channels" }
        check(!verifyUserSync || verifyMetadata) { "A user-sync test requires initial metadata" }
        check(!inspectMatchContext || verifyUserSync) { "A context inspection requires completed user synchronization" }
        check(!bindLoginUid || inspectMatchContext) { "A login ID test requires context inspection" }
        check(!verifyMatchResources || bindLoginUid) { "A match-resource test requires the login ID check" }
        check(!verifyMatchContext || verifyMatchResources) { "A match-context test requires match initialization" }
        check(!verifyMatchRules || verifyMatchContext) { "A rules test requires match context" }
        check(!inspectSettingsSync || verifyMatchRules) { "A settings-sync probe requires match rules" }
        check(!inspectMatchReporting || inspectSettingsSync) { "A reporting probe requires settings sync" }
        check(!inspectPreMenu || inspectMatchReporting) { "A pre-menu probe requires reporting setup" }
        check(!ownedSquadFixture || verifyDataChannels) { "An owned squad fixture requires the two-engine test" }
        check(!connectTwo || secondEngine) { "A connection test requires two engines" }
        // This is the disposable bot's own server-provided roster. It stays in
        // the test process and is encoded for the synthetic local identities.
        val ownedFixture = if (ownedSquadFixture) {
            val (_, gate) = UpdatedRoomLab.login(context)
            val flow = BotMatchFlow(gate, gate, BotMatchFlow.SquadSource { emptyList() })
            val response = flow.userSquad(gate, gate.uid)
            assertEquals("The disposable bot's squad was unavailable", "NOERR", response["result"])
            val count = (response["player_list"] as? List<*>)?.size ?: 0
            assertTrue("The disposable bot's squad was empty", count >= 11)
            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_SERVER_SQUAD_FIXTURE players=$count")
            response
        } else null
        if (secondEngine) {
            check(!combinedRoom && args.getString("updatedArchive") == "true" &&
                args.getString("verifySessionInput") == "true") {
                "The two-engine lab requires updated data and synthetic session input"
            }
            updatedPack(context).inputStream().use {
                GameDatabaseUpdate.save(it, GameDatabaseUpdate.source(context.filesDir, GameDatabaseSchema.CURRENT_VERSION),
                    listOf(GameDatabaseUpdate.updated))
            }
            assertTrue("The updated engine could not be staged", EngineBridge.stageEngine(context))
            val prepared = if (!profile) EngineHost.prepare(context, secondUid) else {
                val originalOne = MatchWork.single(context)
                val originalRest = MatchWork.frameRest(context)
                val originalGraphics = MatchWork.lightGraphics(context)
                val graphics = args.getString("lightGraphics")?.toBooleanStrictOrNull() ?: false
                val one = requireNotNull(args.getString("oneWorker")?.toBooleanStrictOrNull())
                val rest = requireNotNull(args.getString("frameRest")?.toBooleanStrictOrNull())
                try {
                    MatchWork.setSingle(context, one)
                    MatchWork.setFrameRest(context, rest)
                    MatchWork.setLightGraphics(context, graphics)
                    check(MatchWork.lightGraphics(context) == graphics)
                    check(MatchWork.single(context) == one && MatchWork.frameRest(context) == rest)
                    Log.i("PeerlinkUpdatedEngineTest", "LOCAL_PAIR_PROFILE oneWorker=$one frameRest=$rest lightGraphics=$graphics")
                    EngineHost.prepare(context, secondUid)
                } finally {
                    MatchWork.setSingle(context, originalOne)
                    MatchWork.setFrameRest(context, originalRest)
                    MatchWork.setLightGraphics(context, originalGraphics)
                }
            }
            assertTrue("The second bot engine could not start", prepared)
            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_SECOND_ENGINE_READY")
        }
        check(!verifyTurn || (combinedRoom && args.getString("verifySquad") == "true")) {
            "A transport test requires a room and verified squad"
        }
        if (combinedRoom) {
            check(args.getString("updatedArchive") == "true" &&
                args.getString("localDiscovery") == "true" && args.getString("localClient") == "true") {
                "A combined room test requires the updated archive, local discovery, and client"
            }
        }
        // Match the normal setup order: log in and prepare the bot squad,
        // then start the engine, then ask the server to open the room.
        val session = if (combinedRoom) UpdatedRoomLab.login(context) else null
        val files = GameAssets.prepare(context, {}, allowMissingMatchResources = true,
            engineVersion = GameDatabaseSchema.CURRENT_VERSION)
        val updatedData = InstrumentationRegistry.getArguments().getString("updatedDataTables") == "true"
        val updatedArchive = InstrumentationRegistry.getArguments().getString("updatedArchive") == "true"
        check(!updatedData || !updatedArchive) { "Use one database test mode at a time" }
        val stagedArchive = File(files.root, "internal/Download/dt870_mobile_and.cpk")
        if (updatedArchive) {
            check(stagedArchive.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
            updatedPack(context).copyTo(stagedArchive, overwrite = true)
        } else {
            check(!stagedArchive.exists() || stagedArchive.delete())
        }
        val database = if (updatedData) extractUpdatedDataTables(context) else files.database
        val engine = File(files.game.applicationInfo.nativeLibraryDir, "libUE4.so")
        assertEquals("1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4",
            GameFileIntegrity.fingerprintFile(engine).sha256)

        System.loadLibrary("peerlinkbackend")
        val base = labLoad(engine.absolutePath)
        assertNotEquals("Could not load the 11.2.0 engine", 0L, base)
        val enabled = labEnableHeadless(base)
        assertTrue("Graphics-free setup failed: ${labHeadlessDiagnostics()}", enabled)
        assertTrue(labConfigureFiles(base, File(files.root, "assets").absolutePath))
        val host = GameAndroidRuntime.create(context, files.game, files.root, engine)
        var discovery: BotDiscoveryServer? = null
        var relay: TwoEngineRelay? = null
        try {
            val deadline = SystemClock.elapsedRealtime() + 120_000
            while (!labApplicationReady(base) && SystemClock.elapsedRealtime() < deadline) {
                check(labHeadlessState(base) >= 0) { labHeadlessDiagnostics() }
                Thread.sleep(200)
            }
            assertTrue(labStartupInfo(base), labApplicationReady(base))
            while (labHeadlessState(base) == 0 && SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(200)
            }
            assertEquals(labHeadlessDiagnostics(), 1, labHeadlessState(base))
            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_ENGINE_READY ${labStartupInfo(base)}")
            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_ENGINE_PRELOAD_STADIUMS ${labDatabaseHasStadiums(base)}")
            assertTrue("Updated database could not start", labLoadDatabase(base, database.absolutePath))
            if (updatedData) {
                assertTrue("The engine used its existing database instead of the downloaded update",
                    labDatabaseImportUsed(base))
                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_ENGINE_DOWNLOADED_TABLES_IMPORTED tables=44")
            }
            if (updatedArchive) {
                assertEquals(-1, labApplyUpdatedArchive(base + 4, 42557))
                assertEquals(-1, labApplyUpdatedArchive(base, 0))
                val result = labApplyUpdatedArchive(base, 42557)
                assertEquals("Original update archive loader failed with $result", 1, result)
                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_ENGINE_DOWNLOADED_ARCHIVE_IMPORTED players=42557 appearances=42557")
            }
            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_ENGINE_DATABASE_READY")
            if (InstrumentationRegistry.getArguments().getString("localDiscovery") == "true") {
                assertFalse("A different engine base must be rejected",
                    labConfigureLocalDiscovery(base + 4, "127.0.0.80"))
                assertFalse("An unapproved address must be rejected",
                    labConfigureLocalDiscovery(base, "127.0.0.81"))
                assertTrue("The updated engine rejected local discovery settings",
                    labConfigureLocalDiscovery(base, "127.0.0.80"))
                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_ENGINE_LOCAL_DISCOVERY_READY")
            }
            if (args.getString("verifySessionInput") == "true") {
                check(args.getString("verifyPeerInput") == "true") { "A session test requires peer input" }
                if (!secondEngine) discovery = BotDiscoveryServer { }
            }
            // Production delivers the game-side resume after database startup.
            // Exercise the same lifecycle before ending this isolated test.
            host.engineReady()
            Thread.sleep(5_000)
            assertTrue("Engine stopped after resume: ${labStartupInfo(base)}", labApplicationReady(base))
            assertEquals(labHeadlessDiagnostics(), 1, labHeadlessState(base))
            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_ENGINE_RESUME_READY")
            if (args.getString("verifyLiveSquadMetadata") == "true") {
                check(updatedArchive && !secondEngine && !combinedRoom && args.getString("localClient") != "true") {
                    "Live squad installation is restricted to the single-engine, offline lab"
                }
                val first = File.createTempFile("synthetic-home-", ".dto", context.cacheDir)
                val second = File.createTempFile("synthetic-away-", ".dto", context.cacheDir)
                try {
                    first.writeBytes(SquadInput.encode(syntheticSquad(), 123L, GameDatabaseSchema.CURRENT_VERSION))
                    second.writeBytes(SquadInput.encode(syntheticSquad(1), 123L, GameDatabaseSchema.CURRENT_VERSION))
                    assertEquals(-1, labLiveSquadMetadata(base + 4, 0, 123, first.absolutePath, true))
                    assertEquals(-1, labLiveSquadMetadata(base, 2, 123, first.absolutePath, true))
                    assertEquals(40, labLiveSquadMetadata(base, 0, 123, first.absolutePath, true))
                    assertEquals(40, labLiveSquadMetadata(base, 1, 123, second.absolutePath, true))
                    assertEquals(40, labLiveSquadMetadata(base, 0, 123, first.absolutePath, false))
                    assertEquals(40, labLiveSquadMetadata(base, 1, 123, second.absolutePath, false))
                    assertEquals(0, labLiveSquadMetadata(base, 0, 123, second.absolutePath, false))
                    assertEquals(0, labLiveSquadMetadata(base, 1, 123, first.absolutePath, false))
                    assertTrue("Engine stopped after synthetic team installation", labApplicationReady(base))
                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_ENGINE_SYNTHETIC_LIVE_TEAMS_READY teams=2 players=80")
                    if (args.getString("verifyLivePlayerCache") == "true") {
                        assertEquals(-1, labLivePlayerCache(base + 4, 123, first.absolutePath, true))
                        assertEquals(40, labLivePlayerCache(base, 123, first.absolutePath, true))
                        assertEquals(40, labLivePlayerCache(base, 123, second.absolutePath, true))
                        assertEquals(40, labLivePlayerCache(base, 123, first.absolutePath, false))
                        assertEquals(40, labLivePlayerCache(base, 123, second.absolutePath, false))
                        assertTrue("Engine stopped after synthetic player-cache installation", labApplicationReady(base))
                        Log.i("PeerlinkUpdatedEngineTest", "UPDATED_ENGINE_SYNTHETIC_PLAYER_CACHE_READY players=80 parameters_each=149")
                    }
                } finally {
                    first.delete()
                    second.delete()
                }
            }
            if (args.getString("verifyOwnedSquadNative") == "true") {
                val gate = requireNotNull(session) { "A disposable bot session is required" }.second
                val flow = BotMatchFlow(gate, gate, BotMatchFlow.SquadSource { emptyList() })
                val response = flow.userSquad(gate, gate.uid)
                assertEquals("The disposable bot squad was unavailable", "NOERR", response["result"])
                val squad = response["squad_data"] as? Map<*, *> ?: error("Missing bot squad")
                val selected = squad["player_list"] as? List<*> ?: error("Missing selected bot players")
                val fixture = File.createTempFile("live-squad-scratch-", ".dto", context.cacheDir)
                try {
                    // Use a synthetic account header; only the disposable bot's
                    // team structure and attributes are tested in scratch memory.
                    fixture.writeBytes(SquadInput.encode(response, 123L, GameDatabaseSchema.CURRENT_VERSION))
                    assertEquals("Updated engine rejected the live squad metadata", selected.size,
                        labVerifySquadMetadata(base, 123, fixture.absolutePath))
                    assertEquals("Updated engine rejected live squad parameters", selected.size,
                        labVerifySquadParameters(base, 123, fixture.absolutePath))
                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_ENGINE_LIVE_SQUAD_SCRATCH_READY players=${selected.size}")
                } finally {
                    fixture.delete()
                }
            }
            if (InstrumentationRegistry.getArguments().getString("localClient") == "true") {
                assertEquals("The local discovery override must be verified first", "true",
                    InstrumentationRegistry.getArguments().getString("localDiscovery"))
                val uid = session?.first?.userId ?: firstUid
                check(uid in 1..0xffffffffL) { "The disposable bot ID is not supported by the engine" }
                val otherUid = if (uid == 0xffffffffL) uid - 1 else uid + 1
                if (profile || args.getString("cacheProbe") == "true" || args.getString("halftimeProbe") == "true") {
                    assertTrue("Could not open the match-frame observation journal",
                        labOpenRestart(File(context.cacheDir, "restart-frame-probe-${SystemClock.elapsedRealtimeNanos()}.log").absolutePath))
                }
                assertEquals("A different engine base must be rejected", 0L, labStartClient(base + 4, uid))
                assertEquals("An invalid user ID must be rejected", 0L, labStartClient(base, 0))
                assertNotEquals("Updated native client did not start", 0L, labStartClient(base, uid))
                assertEquals("A different account must not reuse the same client", 0L, labStartClient(base, otherUid))
                Thread.sleep(3_000)
                assertTrue("Engine stopped after local client startup", labApplicationReady(base))
                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_ENGINE_LOCAL_CLIENT_READY")
            }
            if (args.getString("verifyPeerInput") == "true") {
                check(args.getString("localClient") == "true" && session == null) {
                    "The peer-input lab requires a disposable local client and no gate session"
                }
                val authenticatedRoom = pair?.let { UpdatedAuthenticatedPair.open(it) }
                assertNull(labBuildBlock(base + 4, 1, "127.0.0.1", 1162))
                assertNull(labBuildBlock(base, 1, "not-an-address", 1162))
                if (connectTwo) relay = TwoEngineRelay()
                val inputs = listOf(
                    0x00c to requireNotNull(labBuildBlock(base, 1, "127.0.0.1", relay?.port(0, 0) ?: 1162)),
                    0x08c to requireNotNull(labBuildBlock(base, 1, "127.0.0.2", relay?.port(0, 1) ?: 1163)),
                    0x110 to requireNotNull(labBuildBlock(base, 2, "::", 0)),
                    0x190 to requireNotNull(labBuildBlock(base, 2, "::", 0)),
                )
                val record = ByteArray(0x218)
                val fields = ByteBuffer.wrap(record).order(ByteOrder.LITTLE_ENDIAN)
                fields.putInt(8, secondUid.toInt()).putInt(0x10c, KgsGate.NatProfile.NAT_P2P_A.toInt())
                    .putInt(0x210, 0).putInt(0x214, -1)
                for ((offset, block) in inputs) {
                    assertEquals(0x80, block.size)
                    block.copyInto(record, offset)
                }
                assertFalse(labSetPeers(base + 4, record))
                assertFalse(labSetPeers(base, record.copyOf(record.size - 1)))
                assertTrue("Updated engine rejected the synthetic peer record", labSetPeers(base, record))
                val timestamp = authenticatedRoom?.connectingStart ?: (System.currentTimeMillis() / 1000)
                assertFalse(labBeginIntroduction(base + 4, secondUid, timestamp))
                assertTrue("Updated engine rejected the synthetic peer introduction",
                    labBeginIntroduction(base, secondUid, timestamp))
                assertTrue("Repeated peer introduction was not idempotent",
                    labBeginIntroduction(base, secondUid, timestamp))
                assertFalse("A different peer must not reuse the introduction",
                    labBeginIntroduction(base, nonParticipant, timestamp))
                assertTrue("Engine stopped after synthetic peer setup", labApplicationReady(base))
                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_ENGINE_SYNTHETIC_PEER_INPUT_READY")
                if (verifyDataChannels) {
                    val fixture = File.createTempFile("premature-squad-", ".dto", context.cacheDir)
                    try {
                        fixture.writeBytes(pair?.ownerSquad ?: SquadInput.encode(syntheticSquad(), firstUid, GameDatabaseSchema.CURRENT_VERSION))
                        assertFalse("An unconnected engine must reject early channel construction",
                            labPrepareChannels(base, secondUid, firstUid, fixture.absolutePath))
                    } finally {
                        fixture.delete()
                    }
                }
                if (args.getString("verifySessionInput") == "true") {
                    assertEquals(-1, labTransportIoReady(base + 4))
                    val ioDeadline = SystemClock.elapsedRealtime() + 60_000
                    var ioState = labTransportIoReady(base)
                    while (ioState == 0 && SystemClock.elapsedRealtime() < ioDeadline) {
                        Thread.sleep(250)
                        ioState = labTransportIoReady(base)
                    }
                    assertEquals("Updated engine did not prepare network I/O", 1, ioState)
                    assertFalse(labOpenSession(base + 4, secondUid, timestamp))
                    assertFalse(labOpenSession(base, firstUid, timestamp))
                    assertTrue("Updated engine rejected the synthetic session input",
                        labOpenSession(base, secondUid, timestamp))
                    assertTrue("Engine stopped after synthetic session setup", labApplicationReady(base))
                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_ENGINE_SYNTHETIC_SESSION_INPUT_READY")
                    assertNull("Snapshot accepted a different engine base", labSnapshot(base + 4))
                    repeat(3) {
                        val state = requireNotNull(labSnapshot(base)) { "Updated connection snapshot was unavailable" }
                        assertTrue("Updated snapshot is missing the lab control fields", state.size >= 38)
                        assertTrue("Updated engine was not running", state[0] >= 1)
                        assertEquals("Unsupported SDK verdict must stay unavailable", -1L, state[1])
                        assertTrue("Invalid session state", state[2] >= 0)
                        Thread.sleep(300)
                    }
                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_ENGINE_CONNECTION_SNAPSHOT_READY")
                    if (secondEngine) {
                        val peerRecord = requireNotNull(EngineHost.buildPeerRecord(
                            firstUid, "127.0.0.1", relay?.port(1, 0) ?: 1164,
                            "127.0.0.2", relay?.port(1, 1) ?: 1165,
                            KgsGate.NatProfile.NAT_P2P_A, "::", 0, "::", 0, 0))
                        assertTrue("Second engine rejected synthetic peer input", EngineHost.setPeers(peerRecord))
                        assertTrue("Second engine rejected synthetic introduction", EngineHost.beginIntroduction(firstUid, timestamp))
                        if (verifyDataChannels) {
                            val squad = pair?.guestSquad ?: SquadInput.encode(syntheticSquad(1), secondUid, GameDatabaseSchema.CURRENT_VERSION)
                            assertFalse("The second unconnected engine must reject early channel construction",
                                EngineHost.prepareChannels(firstUid, squad, firstUid))
                        }
                        val otherDeadline = SystemClock.elapsedRealtime() + 60_000
                        var otherIo = EngineHost.transportIoReady()
                        while (otherIo == 0 && SystemClock.elapsedRealtime() < otherDeadline) {
                            Thread.sleep(250)
                            otherIo = EngineHost.transportIoReady()
                        }
                        assertEquals("Second engine did not prepare network I/O", 1, otherIo)
                        assertTrue("Second engine rejected synthetic session input", EngineHost.openSession(firstUid, timestamp))
                        val otherState = EngineHost.snapshot().values
                        assertTrue("Second updated snapshot is missing the lab control fields", otherState.size >= 38)
                        assertTrue("The second engine stopped", EngineHost.isReady)
                        assertTrue("The first engine stopped", labApplicationReady(base))
                        Log.i("PeerlinkUpdatedEngineTest", "UPDATED_TWO_ENGINES_SESSION_INPUT_READY")
                        if (connectTwo) {
                            val ferry = requireNotNull(relay)
                            val exchangeDeadline = SystemClock.elapsedRealtime() + 60_000
                            var counts = ferry.counts()
                            var firstState = requireNotNull(labSnapshot(base))
                            var secondState = EngineHost.snapshot().values
                            while ((counts.any { it == 0L } || firstState[2] != 4L || secondState[2] != 4L) &&
                                SystemClock.elapsedRealtime() < exchangeDeadline) {
                                Thread.sleep(1_000)
                                counts = ferry.counts()
                                firstState = requireNotNull(labSnapshot(base))
                                secondState = EngineHost.snapshot().values
                            }
                            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_TWO_ENGINE_RELAY_COUNTS " +
                                "receivedA=${counts[0]} receivedB=${counts[1]} " +
                                "forwardedA=${counts[2]} forwardedB=${counts[3]} " +
                                "sessionA=${firstState[2]} sessionB=${secondState[2]}")
                            assertTrue("The engines did not exchange packets in both directions", counts.all { it > 0 })
                            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_TWO_ENGINES_PACKETS_EXCHANGED")
                            if (firstState[2] == 4L && secondState[2] == 4L) {
                                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_TWO_ENGINES_SESSION_CONNECTED")
                            }
                            if (verifyDataChannels) {
                                assertEquals("The first base session did not connect", 4L, firstState[2])
                                assertEquals("The second base session did not connect", 4L, secondState[2])
                                val squadA = pair?.ownerSquad ?: SquadInput.encode(ownedFixture ?: syntheticSquad(), firstUid, GameDatabaseSchema.CURRENT_VERSION)
                                val squadB = pair?.guestSquad ?: SquadInput.encode(ownedFixture ?: syntheticSquad(1), secondUid, GameDatabaseSchema.CURRENT_VERSION)
                                val fixture = File.createTempFile("synthetic-pair-squad-", ".dto", context.cacheDir)
                                try {
                                    fixture.writeBytes(squadA)
                                    assertFalse(labPrepareChannels(base + 4, secondUid, firstUid, fixture.absolutePath))
                                    assertFalse(labPrepareChannels(base, secondUid, nonParticipant, fixture.absolutePath))
                                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_CHANNEL_PREPARE_A_START")
                                    assertTrue("The first engine rejected its team/channel input",
                                        labPrepareChannels(base, secondUid, firstUid, fixture.absolutePath))
                                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_CHANNEL_PREPARE_A_READY")
                                    assertTrue("The second engine rejected its team/channel input",
                                        EngineHost.prepareChannels(firstUid, squadB, firstUid))
                                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_CHANNEL_PREPARE_B_READY")
                                    val channelDeadline = SystemClock.elapsedRealtime() + 60_000
                                    firstState = requireNotNull(labSnapshot(base))
                                    secondState = EngineHost.snapshot().values
                                    fun ready(state: LongArray) = state[2] == 4L && state[3] == 4L && state[4] == 4L
                                    while ((!ready(firstState) || !ready(secondState)) &&
                                        SystemClock.elapsedRealtime() < channelDeadline) {
                                        Thread.sleep(500)
                                        firstState = requireNotNull(labSnapshot(base))
                                        secondState = EngineHost.snapshot().values
                                    }
                                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_CHANNEL_STATES " +
                                        "a=${firstState[2]},${firstState[3]},${firstState[4]} " +
                                        "b=${secondState[2]},${secondState[3]},${secondState[4]}")
                                    assertTrue("Updated engines did not establish both data channels",
                                        ready(firstState) && ready(secondState))
                                    Thread.sleep(5_000)
                                    assertTrue("The first updated engine lost its data channels", ready(requireNotNull(labSnapshot(base))))
                                    assertTrue("The second updated engine lost its data channels", ready(EngineHost.snapshot().values))
                                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_DATA_CHANNELS_CONNECTED_HELD")
                                    // Only an actual, connected native pair can be reported to the server.
                                    val liveGameId = authenticatedRoom?.let { UpdatedAuthenticatedPair.confirmConnected(it) }
                                    if (verifyMetadata) {
                                        val metadataDeadline = SystemClock.elapsedRealtime() + 60_000
                                        fun metadata(state: LongArray) = ready(state) && state[5] == 5L &&
                                            state[6] == 1L && state[7] == 0L
                                        firstState = requireNotNull(labSnapshot(base))
                                        secondState = EngineHost.snapshot().values
                                        while ((!metadata(firstState) || !metadata(secondState)) &&
                                            SystemClock.elapsedRealtime() < metadataDeadline) {
                                            Thread.sleep(500)
                                            firstState = requireNotNull(labSnapshot(base))
                                            secondState = EngineHost.snapshot().values
                                        }
                                        Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_METADATA_STATES " +
                                            "a=${firstState[5]},${firstState[6]},${firstState[7]},${firstState[23]},${firstState[24]} " +
                                            "b=${secondState[5]},${secondState[6]},${secondState[7]},${secondState[23]},${secondState[24]}")
                                        assertTrue("The updated engines did not complete initial metadata synchronization",
                                            metadata(firstState) && metadata(secondState))
                                        Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_INITIAL_METADATA_SYNCHRONIZED")
                                        if (args.getString("normalSetupProbe") == "true") {
                                            val actualPair = requireNotNull(pair) { "Normal setup probe requires disposable accounts" }
                                            val gameId = requireNotNull(liveGameId) { "Normal setup probe requires the server game ID" }
                                            val serverRules = requireNotNull(authenticatedRoom).rules
                                            val contextFile = File.createTempFile("setup-context-", ".dto", context.cacheDir)
                                            val rulesFile = File.createTempFile("setup-rules-", ".dto", context.cacheDir)
                                            try {
                                                contextFile.writeBytes(matchContext(firstUid, gameId,
                                                    ByteBuffer.wrap(squadA).order(ByteOrder.LITTLE_ENDIAN).getInt(12), actualPair.owner.sid))
                                                rulesFile.writeBytes(serverRules)
                                                assertFalse(labNormalSetup(base + 4, secondUid, fixture.absolutePath, contextFile.absolutePath, rulesFile.absolutePath))
                                                assertTrue("The first normal setup path was rejected",
                                                    labNormalSetup(base, secondUid, fixture.absolutePath, contextFile.absolutePath, rulesFile.absolutePath))
                                                assertTrue("The second normal setup path was rejected",
                                                    EngineHost.setupMatch(firstUid, gameId, actualPair.guest.sid, squadB, serverRules))
                                                assertFalse("Duplicate setup must be rejected",
                                                    labNormalSetup(base, secondUid, fixture.absolutePath, contextFile.absolutePath, rulesFile.absolutePath))
                                                if (args.getString("normalFlowProbe") == "true") {
                                                    probeNormalMatchFlow(base, args.getString("normalInputProbe") == "true",
                                                        args.getString("tacticalProbe") == "true", args.getString("automationProbe") == "true", relay)
                                                    return
                                                }
                                                val deadline = SystemClock.elapsedRealtime() + 60_000
                                                var stateA = labUserSync(base, false)
                                                var stateB = EngineHost.userSyncLab(false)
                                                while ((stateA != 4 || stateB != 4) && stateA in 0..4 && stateB in 0..4 &&
                                                    SystemClock.elapsedRealtime() < deadline) {
                                                    Thread.sleep(200)
                                                    stateA = labUserSync(base, false)
                                                    stateB = EngineHost.userSyncLab(false)
                                                }
                                                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_NORMAL_SETUP_SYNC a=$stateA b=$stateB")
                                                assertEquals("The first normal setup's user sync did not finish", 4, stateA)
                                                assertEquals("The second normal setup's user sync did not finish", 4, stateB)
                                                assertTrue(labApplicationReady(base))
                                                assertTrue(EngineHost.isReady)
                                                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_NORMAL_SETUP_SYNC_COMPLETE")
                                            } finally {
                                                contextFile.delete()
                                                rulesFile.delete()
                                            }
                                            return
                                        }
                                        if (verifyUserSync) {
                                            assertEquals(-1, labUserSync(base + 4, true))
                                            assertEquals("The first user-sync task did not start", 1, labUserSync(base, true))
                                            assertEquals("The second user-sync task did not start", 1, EngineHost.userSyncLab(true))
                                            assertEquals("A second user-sync task must be rejected", -3, labUserSync(base, true))
                                            val syncDeadline = SystemClock.elapsedRealtime() + 60_000
                                            var syncA = labUserSync(base, false)
                                            var syncB = EngineHost.userSyncLab(false)
                                            while ((syncA != 4 || syncB != 4) && syncA in 0..4 && syncB in 0..4 &&
                                                SystemClock.elapsedRealtime() < syncDeadline) {
                                                Thread.sleep(200)
                                                syncA = labUserSync(base, false)
                                                syncB = EngineHost.userSyncLab(false)
                                            }
                                            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_USER_SYNC_STATES a=$syncA b=$syncB")
                                            assertEquals("The first original user-sync task did not complete", 4, syncA)
                                            assertEquals("The second original user-sync task did not complete", 4, syncB)
                                            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_USER_SYNC_COMPLETE")
                                            if (inspectMatchContext) {
                                                assertEquals(-1, labContextProbe(base + 4))
                                                val contextA = labContextProbe(base)
                                                val contextB = EngineHost.contextProbeLab()
                                                assertTrue("The first engine's context was unavailable", contextA >= 0)
                                                assertTrue("The second engine's context was unavailable", contextB >= 0)
                                                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_CONTEXT_FLAGS a=$contextA b=$contextB")
                                                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_CONTEXT_INSPECTED")
                                                if (args.getString("expectAutoLoginUid") == "true") {
                                                    assertEquals("The first engine did not bind the bot ID at startup", 7, contextA)
                                                    assertEquals("The second engine did not bind the bot ID at startup", 7, contextB)
                                                }
                                                if (bindLoginUid) {
                                                    assertEquals(-1, labBindLoginUid(base + 4))
                                                    val boundA = labBindLoginUid(base)
                                                    val boundB = EngineHost.bindLoginUidLab()
                                                    assertTrue("The first native login ID could not be bound safely", boundA == 1 || boundA == 2)
                                                    assertTrue("The second native login ID could not be bound safely", boundB == 1 || boundB == 2)
                                                    assertEquals(7, labContextProbe(base))
                                                    assertEquals(7, EngineHost.contextProbeLab())
                                                    assertEquals(2, labBindLoginUid(base))
                                                    assertEquals(2, EngineHost.bindLoginUidLab())
                                                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_LOGIN_IDS_BOUND")
                                                    if (verifyMatchResources) {
                                                        assertEquals(-1, labMatchResources(base + 4))
                                                        Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_MATCH_RESOURCES_A_START")
                                                        assertEquals("The first engine could not initialize match resources", 1, labMatchResources(base))
                                                        Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_MATCH_RESOURCES_A_READY")
                                                        assertEquals("The second engine could not initialize match resources", 1, EngineHost.matchResourcesLab())
                                                        assertEquals(2, labMatchResources(base))
                                                        assertEquals(2, EngineHost.matchResourcesLab())
                                                        assertTrue("The first engine stopped during match-resource initialization", labApplicationReady(base))
                                                        assertTrue("The second engine stopped during match-resource initialization", EngineHost.isReady)
                                                        Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_MATCH_RESOURCES_READY")
                                                        if (verifyMatchContext) {
                                                            val contextA = if (pair != null && liveGameId != null)
                                                                matchContext(firstUid, liveGameId, ByteBuffer.wrap(squadA).order(ByteOrder.LITTLE_ENDIAN).getInt(12), pair.owner.sid)
                                                            else syntheticMatchContext(123, 456)
                                                            val contextB = if (pair != null && liveGameId != null)
                                                                matchContext(secondUid, liveGameId, ByteBuffer.wrap(squadB).order(ByteOrder.LITTLE_ENDIAN).getInt(12), pair.guest.sid)
                                                            else syntheticMatchContext(456, 457)
                                                            val input = File.createTempFile("synthetic-match-context-", ".dto", context.cacheDir)
                                                            try {
                                                                input.writeBytes(contextA)
                                                                assertEquals(-100L, labMatchContext(base + 4, input.absolutePath))
                                                                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_MATCH_CONTEXT_A_START")
                                                                val resultA = labMatchContext(base, input.absolutePath)
                                                                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_MATCH_CONTEXT_A_RESULT result=$resultA")
                                                                assertEquals("The first engine rejected synthetic match context", 1L, resultA)
                                                                val resultB = EngineHost.matchContextLab(contextB)
                                                                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_MATCH_CONTEXT_B_RESULT result=$resultB")
                                                                assertEquals("The second engine rejected synthetic match context", 1L, resultB)
                                                                assertTrue("The first engine stopped after context setup", labApplicationReady(base))
                                                                assertTrue("The second engine stopped after context setup", EngineHost.isReady)
                                                                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_MATCH_CONTEXT_READY")
                                                                if (verifyMatchRules) {
                                                                    val rules = authenticatedRoom?.rules ?: RoomMatchRules.encode(linkedMapOf<String, Any>(
                                                                        "condition_home" to "CONDITION_RANDOM", "condition_away" to "CONDITION_GOOD",
                                                                        "cpu_level" to "EASY", "match_time" to 6L, "injury" to "NO", "ball_type" to 22L,
                                                                        "exTime" to "NO", "pk" to "YES", "substitution_times" to 3L, "substitution" to 5L,
                                                                        "exSubstitution" to "", "limitTime" to "MIDDLE", "equalization" to "NO",
                                                                        "regulation" to "NORMAL", "can_use_mobile_controller" to "YES"))
                                                                    val rulesFile = File.createTempFile("synthetic-match-rules-", ".dto", context.cacheDir)
                                                                    try {
                                                                        rulesFile.writeBytes(rules)
                                                                        assertEquals(-100L, labMatchRules(base + 4, rulesFile.absolutePath))
                                                                        Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_MATCH_RULES_A_START")
                                                                        val rulesA = labMatchRules(base, rulesFile.absolutePath)
                                                                        Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_MATCH_RULES_A_RESULT result=$rulesA")
                                                                        assertEquals("The first engine rejected the match rules", 1L, rulesA)
                                                                        Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_MATCH_RULES_B_START")
                                                                        val rulesB = EngineHost.matchRulesLab(rules)
                                                                        Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_MATCH_RULES_B_RESULT result=$rulesB")
                                                                        assertEquals("The second engine rejected the match rules", 1L, rulesB)
                                                                        assertEquals(2L, labMatchRules(base, rulesFile.absolutePath))
                                                                        assertEquals(2L, EngineHost.matchRulesLab(rules))
                                                                        assertTrue("The first engine stopped after applying match rules", labApplicationReady(base))
                                                                        assertTrue("The second engine stopped after applying match rules", EngineHost.isReady)
                                                                        Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_MATCH_RULES_READY")
                                                                        if (inspectSettingsSync) {
                                                                            assertEquals(-1, labSettingsSync(base + 4, true))
                                                                            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_SETTINGS_SYNC_A_START")
                                                                            val startedA = labSettingsSync(base, true)
                                                                            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_SETTINGS_SYNC_A_RESULT result=$startedA")
                                                                            assertEquals("The first settings-sync task did not start", 1, startedA)
                                                                            val startedB = EngineHost.settingsSyncLab(true)
                                                                            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_SETTINGS_SYNC_B_RESULT result=$startedB")
                                                                            assertEquals("The second settings-sync task did not start", 1, startedB)
                                                                            assertEquals(-3, labSettingsSync(base, true))
                                                                            Thread.sleep(5_000)
                                                                            val syncA = labSettingsSync(base, false)
                                                                            val syncB = EngineHost.settingsSyncLab(false)
                                                                            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_SETTINGS_SYNC_STATES a=$syncA b=$syncB")
                                                                            assertTrue("The first settings-sync task failed or disappeared", syncA in 0..4)
                                                                            assertTrue("The second settings-sync task failed or disappeared", syncB in 0..4)
                                                                            assertTrue("The first engine stopped after settings sync started", labApplicationReady(base))
                                                                            assertTrue("The second engine stopped after settings sync started", EngineHost.isReady)
                                                                            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_SETTINGS_SYNC_INSPECTED")
                                                                            if (inspectMatchReporting) {
                                                                                assertEquals(-1, labMatchReporting(base + 4, true))
                                                                                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_REPORTING_A_START")
                                                                                val reportingA = labMatchReporting(base, true)
                                                                                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_REPORTING_A_RESULT result=$reportingA")
                                                                                assertEquals("The first coordinator rejected reporting setup", 1, reportingA)
                                                                                val reportingB = EngineHost.matchReportingLab(true)
                                                                                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_REPORTING_B_RESULT result=$reportingB")
                                                                                assertEquals("The second coordinator rejected reporting setup", 1, reportingB)
                                                                                assertEquals(-5, labMatchReporting(base, true))
                                                                                val reportingDeadline = SystemClock.elapsedRealtime() + 15_000
                                                                                var stateA = labMatchReporting(base, false)
                                                                                var stateB = EngineHost.matchReportingLab(false)
                                                                                while ((stateA == 7 || stateB == 7) && stateA >= 0 && stateB >= 0 &&
                                                                                    SystemClock.elapsedRealtime() < reportingDeadline) {
                                                                                    Thread.sleep(200)
                                                                                    stateA = labMatchReporting(base, false)
                                                                                    stateB = EngineHost.matchReportingLab(false)
                                                                                }
                                                                                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_REPORTING_STATES a=$stateA b=$stateB")
                                                                                assertEquals("The first original coordinator did not create its reporting children", 8, stateA)
                                                                                assertEquals("The second original coordinator did not create its reporting children", 8, stateB)
                                                                                assertTrue(labApplicationReady(base))
                                                                                assertTrue(EngineHost.isReady)
                                                                                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_REPORTING_READY")
                                                                                if (inspectPreMenu) {
                                                                                    fun verifySafeDiagnostics() {
                                                                                        val database = "DATABASE_SIGNATURES unavailable=unverified_engine_version"
                                                                                        fun verifyMatchLoading(text: String) {
                                                                                            assertTrue(text, text.startsWith("MATCH_LOADING_1120 "))
                                                                                            val fields = text.split(' ').toSet()
                                                                                            for (key in listOf("resourceReady", "contextReady", "rulesReady", "settingsTask"))
                                                                                                assertTrue("Missing $key in $text", "$key=1" in fields)
                                                                                        }
                                                                                        assertEquals(database, labDatabaseDiagnostics(base))
                                                                                        verifyMatchLoading(labLoadingDiagnostics(base))
                                                                                        assertEquals(database, EngineHost.databaseDiagnosticsLab())
                                                                                        verifyMatchLoading(EngineHost.loadingDiagnostics())
                                                                                    }
                                                                                    verifySafeDiagnostics()
                                                                                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_DIAGNOSTICS_SAFE")
                                                                                    assertEquals(-1, labPreMenu(base + 4, true))
                                                                                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_PRE_MENU_A_START")
                                                                                    val menuA = labPreMenu(base, true)
                                                                                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_PRE_MENU_A_RESULT result=$menuA")
                                                                                    assertEquals("The first engine rejected the pre-menu route", 1, menuA)
                                                                                    val menuB = EngineHost.preMenuLab(true)
                                                                                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_PRE_MENU_B_RESULT result=$menuB")
                                                                                    assertEquals("The second engine rejected the pre-menu route", 1, menuB)
                                                                                    assertEquals(2, labPreMenu(base, true))
                                                                                    val menuDeadline = SystemClock.elapsedRealtime() + 40_000
                                                                                    var progressA = labPreMenu(base, false)
                                                                                    var progressB = EngineHost.preMenuLab(false)
                                                                                    var lastConnection = ""
                                                                                    fun observeConnection() {
                                                                                        val first = requireNotNull(labSnapshot(base))
                                                                                        val second = EngineHost.snapshot().values
                                                                                        val fields = intArrayOf(2, 3, 4, 5, 6, 7, 23)
                                                                                        val current = "a=${fields.joinToString(",") { first[it].toString() }} " +
                                                                                            "b=${fields.joinToString(",") { second[it].toString() }}"
                                                                                        if (current != lastConnection) {
                                                                                            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_PRE_MENU_NETWORK $current " +
                                                                                                "relay=${ferry.counts().joinToString(",")}")
                                                                                            lastConnection = current
                                                                                        }
                                                                                    }
                                                                                    observeConnection()
                                                                                    var samples = 0
                                                                                    while ((progressA != 4 || progressB != 4) && progressA >= 0 && progressB >= 0 &&
                                                                                        SystemClock.elapsedRealtime() < menuDeadline) {
                                                                                        Thread.sleep(500)
                                                                                        progressA = labPreMenu(base, false)
                                                                                        progressB = EngineHost.preMenuLab(false)
                                                                                        observeConnection()
                                                                                        if (++samples % 10 == 0) verifySafeDiagnostics()
                                                                                    }
                                                                                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_PRE_MENU_STATES a=$progressA b=$progressB")
                                                                                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_PRE_MENU_SETTINGS_SYNC " +
                                                                                        "a=${labSettingsSync(base, false)} b=${EngineHost.settingsSyncLab(false)}")
                                                                                    assertEquals("The first engine did not reach its preview", 4, progressA)
                                                                                    assertEquals("The second engine did not reach its preview", 4, progressB)
                                                                                    assertTrue(labApplicationReady(base))
                                                                                    assertTrue(EngineHost.isReady)
                                                                                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_PRE_MENU_READY")
                                                                                    if (inspectPreview) {
                                                                                        assertEquals(-1L, labPreview(base + 4, false))
                                                                                        val previewDeadline = SystemClock.elapsedRealtime() + 90_000
                                                                                        var previewA = 0L
                                                                                        var previewB = 0L
                                                                                        var settingsA = labSettingsSync(base, false)
                                                                                        var settingsB = EngineHost.settingsSyncLab(false)
                                                                                        var previous = ""
                                                                                        var nextPreviewDiagnostics = 0L
                                                                                        val previewPollDelay = if (inspectIntro) 25L else 500L
                                                                                        while (SystemClock.elapsedRealtime() < previewDeadline &&
                                                                                            (previewA != 1L || previewB != 1L || settingsA != 4 || settingsB != 4)) {
                                                                                            val now = SystemClock.elapsedRealtime()
                                                                                            val diagnostics = now >= nextPreviewDiagnostics
                                                                                            if (diagnostics) nextPreviewDiagnostics = now + 5_000
                                                                                            previewA = labPreview(base, diagnostics)
                                                                                            previewB = EngineHost.previewLab(diagnostics)
                                                                                            settingsA = labSettingsSync(base, false)
                                                                                            settingsB = EngineHost.settingsSyncLab(false)
                                                                                            val state = "preview=$previewA,$previewB settings=$settingsA,$settingsB"
                                                                                            if (state != previous) {
                                                                                                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_PREVIEW $state")
                                                                                                previous = state
                                                                                            }
                                                                                            assertTrue("The first preview driver failed", previewA >= 0)
                                                                                            assertTrue("The second preview driver failed", previewB >= 0)
                                                                                            assertTrue("The first settings task failed", settingsA in 0..4)
                                                                                            assertTrue("The second settings task failed", settingsB in 0..4)
                                                                                            assertTrue(labApplicationReady(base))
                                                                                            assertTrue(EngineHost.isReady)
                                                                                            // A peer can enter the introduction before the other peer leaves preview.
                                                                                            if (inspectIntro && previewA == 1L && settingsA == 4)
                                                                                                assertTrue(labIntro(base, false, inspectKickoff) >= 0)
                                                                                            if (inspectIntro && previewB == 1L && settingsB == 4)
                                                                                                assertTrue(EngineHost.introLab(false, inspectKickoff) >= 0)
                                                                                            if (previewA != 1L || previewB != 1L || settingsA != 4 || settingsB != 4)
                                                                                                Thread.sleep(previewPollDelay)
                                                                                        }
                                                                                        assertEquals("The first preview did not complete", 1L, previewA)
                                                                                        assertEquals("The second preview did not complete", 1L, previewB)
                                                                                        assertEquals("The first settings synchronization did not complete", 4, settingsA)
                                                                                        assertEquals("The second settings synchronization did not complete", 4, settingsB)
                                                                                        Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_PREVIEW_COMPLETE")
                                                                                        if (inspectPostPreview) {
                                                                                            var last = ""
                                                                                            repeat(40) {
                                                                                                val sceneA = labPreMenu(base, false)
                                                                                                val sceneB = EngineHost.preMenuLab(false)
                                                                                                val a = requireNotNull(labSnapshot(base))
                                                                                                val b = EngineHost.snapshot().values
                                                                                                val current = "scene=$sceneA,$sceneB session=${a[2]},${b[2]} " +
                                                                                                    "channels=${a[3]},${a[4]},${b[3]},${b[4]}"
                                                                                                if (current != last) {
                                                                                                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_POST_PREVIEW $current")
                                                                                                    last = current
                                                                                                }
                                                                                                assertTrue("The first engine stopped after preview", labApplicationReady(base))
                                                                                                assertTrue("The second engine stopped after preview", EngineHost.isReady)
                                                                                                Thread.sleep(500)
                                                                                            }
                                                                                            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_POST_PREVIEW_OBSERVED")
                                                                                        }
                                                                                        if (inspectIntro) {
                                                                                            assertEquals(-1L, labIntro(base + 4, false, false))
                                                                                            val introDeadline = SystemClock.elapsedRealtime() + 90_000
                                                                                            var introA = 0L
                                                                                            var introB = 0L
                                                                                            var previousIntro = ""
                                                                                            var nextIntroDiagnostics = 0L
                                                                                            while ((introA != 1L || introB != 1L) &&
                                                                                                SystemClock.elapsedRealtime() < introDeadline) {
                                                                                                val now = SystemClock.elapsedRealtime()
                                                                                                val diagnostics = now >= nextIntroDiagnostics
                                                                                                if (diagnostics) nextIntroDiagnostics = now + 5_000
                                                                                                introA = labIntro(base, diagnostics, inspectKickoff)
                                                                                                introB = EngineHost.introLab(diagnostics, inspectKickoff)
                                                                                                val sceneA = labPreMenu(base, false)
                                                                                                val sceneB = EngineHost.preMenuLab(false)
                                                                                                val state = "intro=$introA,$introB scene=$sceneA,$sceneB"
                                                                                                if (state != previousIntro) {
                                                                                                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_INTRO $state")
                                                                                                    previousIntro = state
                                                                                                }
                                                                                                assertTrue("The first introduction driver failed", introA >= 0)
                                                                                                assertTrue("The second introduction driver failed", introB >= 0)
                                                                                                assertTrue("The first engine stopped during the introduction", labApplicationReady(base))
                                                                                                assertTrue("The second engine stopped during the introduction", EngineHost.isReady)
                                                                                                if (introA != 1L || introB != 1L) Thread.sleep(25)
                                                                                            }
                                                                                            assertEquals("The first introduction did not complete", 1L, introA)
                                                                                            assertEquals("The second introduction did not complete", 1L, introB)
                                                                                            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_INTRO_COMPLETE")
                                                                                            if (inspectKickoff) verifyPlayingFrames(base)
                                                                                            if (inspectPass) {
                                                                                                assertTrue("The lab room does not allow controllers", authenticatedRoom?.controllersAllowed == true)
                                                                                                if (args.getString("passNegativeControl") == "true")
                                                                                                    observeOpeningWithoutPass(base)
                                                                                                else if (args.getString("passInPlay") == "true")
                                                                                                    probePassAfterKickoff(base)
                                                                                                else probeOpeningPass(base)
                                                                                            }
                                                                                        }
                                                                                    }
                                                                                }
                                                                            }
                                                                        }
                                                                    } finally {
                                                                        rulesFile.delete()
                                                                    }
                                                                }
                                                            } finally {
                                                                input.delete()
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                } finally {
                                    fixture.delete()
                                }
                            }
                        }
                    }
                }
            }
            if (session != null) {
                UpdatedRoomLab.create(session.second)
                if (verifyTurn) {
                    val settings = MatchServerSettings.fromResponse(session.second.step("CMD_GET_SERVER_ENV"))
                    assertTrue("Updated engine rejected the live server's match settings",
                        labConfigureServerSettings(base, settings.revisionCheck, settings.protocolOptions,
                            settings.onlineOptions, settings.slowdownThresholds.toIntArray()))
                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_ENGINE_LIVE_SERVER_SETTINGS_READY")
                }
                if (args.getString("verifySquad") == "true") UpdatedRoomLab.verifyOwnedSquad(session.second)
                if (verifyTurn) {
                    assertNull("A different engine base must be rejected", labTurnRequest(base + 4))
                    val request = requireNotNull(labTurnRequest(base)) { "Updated engine supplied no transport request" }
                    assertFalse("An empty transport configuration must be rejected", labConfigureTurn(base, byteArrayOf()))
                    val flow = BotMatchFlow(session.second, session.second, BotMatchFlow.SquadSource { emptyList() })
                    val response = flow.turnServerList(session.second, request)
                    assertEquals("Server rejected the updated engine's transport request", "NOERR", response["result"])
                    val input = TurnConfiguration.encode(response)
                    assertFalse("A different engine base must be rejected", labConfigureTurn(base + 4, input))
                    assertTrue("Updated engine rejected the server's transport configuration", labConfigureTurn(base, input))
                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_ENGINE_LIVE_TURN_CONFIGURATION_READY")
                }
                assertTrue("Engine stopped while creating the room", labApplicationReady(base))
                assertEquals(labHeadlessDiagnostics(), 1, labHeadlessState(base))
                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_ENGINE_AND_GATE_ROOM_READY")
            }
            if (InstrumentationRegistry.getArguments().getString("serverSettings") == "true") {
                assertEquals("The local client must be started first", "true",
                    InstrumentationRegistry.getArguments().getString("localClient"))
                val protocol = "eyJkZWZhdWx0Ijp7fX0="
                val online = "eyJkZWZhdWx0Ijp7InRpbWVvdXRfc2V0dGluZ3MiOnt9fX0="
                val thresholds = intArrayOf(51, 25, 17)
                assertFalse(labConfigureServerSettings(base + 4, true, protocol, online, thresholds))
                assertNull(labServerSettingsState(base + 4))
                assertFalse(labConfigureServerSettings(base, true, protocol, online, intArrayOf(1, 2, 3, 4)))
                assertTrue("Updated engine rejected synthetic server settings",
                    labConfigureServerSettings(base, true, protocol, online, thresholds))
                assertArrayEquals(intArrayOf(1, 51, 25, 17), labServerSettingsState(base))
                assertFalse(labConfigureServerSettings(base, false, protocol, online, intArrayOf(1, 2, 3, 4)))
                assertArrayEquals("Rejected settings changed the engine state", intArrayOf(1, 51, 25, 17),
                    labServerSettingsState(base))
                assertTrue(labConfigureServerSettings(base, false, protocol, online, intArrayOf()))
                assertArrayEquals(intArrayOf(0), labServerSettingsState(base))
                assertTrue("Engine stopped after applying server settings", labApplicationReady(base))
                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_ENGINE_SERVER_SETTINGS_READY synthetic=1")
            }
            if (InstrumentationRegistry.getArguments().getString("scratchMetadata") == "true") {
                val account = 123
                val fixture = File.createTempFile("scratch-squad-", ".dto", context.cacheDir)
                try {
                    fixture.writeBytes(SquadInput.encode(syntheticSquad(), account.toLong(), GameDatabaseSchema.CURRENT_VERSION))
                    assertEquals(-1, labVerifySquadMetadata(base + 4, account, fixture.absolutePath))
                    val copied = labVerifySquadMetadata(base, account, fixture.absolutePath)
                    assertEquals("11.2 scratch metadata result $copied", 40, copied)
                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_ENGINE_SCRATCH_METADATA_READY players=40 positions=44")
                } finally {
                    fixture.delete()
                }
            }
            if (InstrumentationRegistry.getArguments().getString("gracefulClose") == "true") {
                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_ENGINE_CLOSE_START")
                host.close()
                val mainThreadAvailable = CountDownLatch(1)
                Handler(Looper.getMainLooper()).post { mainThreadAvailable.countDown() }
                assertTrue("Offscreen host did not close within 15 seconds",
                    mainThreadAvailable.await(15, TimeUnit.SECONDS))
                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_ENGINE_CLOSE_COMPLETE")
            }
        } finally {
            relay?.close()
            discovery?.close()
            // This disposable test runs the engine in the instrumentation
            // process. Production stops that isolated process on service
            // destruction, so let the test runner end it instead of blocking
            // its main thread in a synthetic surface teardown.
            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_ENGINE_TEST_PROCESS_OWNS_CLEANUP")
        }
    }

    /** Extract a pinned, disposable-lab update; never replace the installed game's files. */
    private fun updatedPack(context: android.content.Context): File {
        val pack = File(checkNotNull(context.getExternalFilesDir(null)), "dt870-1120.cpk")
        assertEquals("The test update is not the expected downloaded game data",
            "d70df022cf6667be805d45cb67fcdf772a5ff270b4ae592afac4d7c78eb9fdde",
            GameFileIntegrity.fingerprintFile(pack).sha256)
        return pack
    }

    private fun extractUpdatedDataTables(context: android.content.Context): File {
        val pack = updatedPack(context)
        val target = File(context.cacheDir, "downloaded-database-lab")
        check(target.isDirectory || target.mkdirs())
        val strides = GameDatabaseSchema.stridesFor(GameDatabaseSchema.CURRENT_VERSION)
        assertEquals(44, strides.size)
        GameArchive(pack).use { archive ->
            for (table in strides.keys) {
                val name = "common/etc/pesdb/$table"
                assertTrue("Update data is missing $table", archive.contains(name))
                val bytes = GameArchive.decodeDatabase(archive.read(name))
                GameDatabaseSchema.validate(table, bytes.size, GameDatabaseSchema.CURRENT_VERSION)
                File(target, table.removeSuffix(".bin") + ".decoded").writeBytes(bytes)
            }
        }
        return target
    }

    private fun syntheticSquad(variant: Int = 0): Map<String, Any> {
        val players = List(40) { index ->
            mapOf("gameplayer_id" to mapOf("id" to 1001 + index + 1000 * variant,
                "serial" to 0x100000001L + index + 1000 * variant),
                "uniform_number" to 40 - index)
        }
        val roster = players.asReversed().mapIndexed { index, player ->
            val parameters = List(149) { slot ->
                when (slot) {
                    in 14..32, in 34..40 -> (index + slot + variant) % 128
                    in 63..145 -> (index + slot + variant) % 2
                    in 146..148 -> (index * 7 + slot + variant) % 1024
                    else -> 0
                }
            }
            mapOf("gameplayer_id" to player.getValue("gameplayer_id"), "parameters" to parameters)
        }
        val coach = mapOf("coach_id" to mapOf("id" to 0x300070, "serial" to 0x123456789L))
        fun positions(variant: Int, phase: Int) = List(11) { index ->
            mapOf("role" to (index + variant * 3 + phase) % 13,
                "position_x" to 20 * variant + 30 * phase + index,
                "position_y" to 255 - 50 * phase - 17 * variant - index)
        }
        val formations = List(2) { variant ->
            mapOf("team_style" to 0, "use_multi_formation" to "NO",
                "formation_offensive" to positions(variant, 0), "formation_defensive" to positions(variant, 1))
        }
        val settings = mapOf("order" to (39 downTo 0).toList(), "captain" to 39,
            "set_piece_taker" to List(6) { 255 }, "df_overlap_setplay" to List(3) { 255 },
            "auto_member_change" to 0, "auto_offside_trap" to 0, "auto_plan_change" to 0,
            "use_multi_tactics_plan" to 0, "auto_attack_level" to 0, "member_assisit" to 0)
        return mapOf(
            "squad_data" to mapOf("player_list" to players, "coach" to listOf(coach),
                "squad_gameplan" to mapOf("formation" to formations, "match_plan_settings" to settings)),
            "player_list" to roster,
            "coach_list" to listOf(coach),
            "team_data" to mapOf("base_team_id" to 456 + variant,
                "team_name" to if (variant == 0) "Synthetic lab squad" else "Synthetic second squad",
                "team_name_short" to if (variant == 0) "SYN" else "ALT"),
        )
    }

    private fun verifyPlayingFrames(base: Long) {
        val deadline = SystemClock.elapsedRealtime() + 60_000
        var polls = 0
        var firstFrames: Pair<Long, Long>? = null
        var lastPhase: Pair<Long, Long>? = null
        while (SystemClock.elapsedRealtime() < deadline) {
            val diagnostics = ++polls % 10 == 0
            assertTrue("First pitch transition failed", labIntro(base, diagnostics, true) >= 0)
            assertTrue("Second pitch transition failed", EngineHost.introLab(diagnostics, true) >= 0)
            val a = requireNotNull(labSnapshot(base))
            val b = EngineHost.snapshot().values
            assertTrue("The peers lost a match channel before kickoff",
                (2..4).all { a[it] == 4L && b[it] == 4L })
            val phases = a[8] to b[8]
            val frames = a[30] to b[30]
            if (phases != lastPhase || diagnostics) {
                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_PITCH a=${a[8]},${a[30]} b=${b[8]},${b[30]}")
            }
            lastPhase = phases
            if (a[8] == 17L && b[8] == 17L && minOf(a[30], b[30]) > 0L) {
                val started = firstFrames ?: frames.also { firstFrames = it }
                if (frames.first - started.first >= 60 && frames.second - started.second >= 60) {
                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_KICKOFF_FRAMES_ADVANCED")
                    return
                }
            } else {
                firstFrames = null
            }
            Thread.sleep(500)
        }
        error("Both engines did not advance match frames after their introductions")
    }

    // Independent control for the pass probe: use the same room and kickoff
    // setup but send no controller input. This can expose spontaneous ball
    // motion that would otherwise be attributed to the test's button press.
    private fun observeOpeningWithoutPass(base: Long) {
        fun snapshotPair() = requireNotNull(labSnapshot(base)) to EngineHost.snapshot().values
        val initial = snapshotPair()
        for (side in listOf(initial.first, initial.second)) {
            check(side[11] == 1L && kotlin.math.abs(side[12]) < 1000 &&
                kotlin.math.abs(side[14]) < 1000 && side[15] < 100) {
                "No-input control inconclusive: the ball was not stationary at the start"
            }
        }
        val deadline = SystemClock.elapsedRealtime() + 45_000
        var nextReport = 0L
        var movedA = false
        var movedB = false
        var missingA = 0
        var missingB = 0
        var peakA = 0L
        var peakB = 0L
        while (SystemClock.elapsedRealtime() < deadline) {
            val (a, b) = snapshotPair()
            check((2..4).all { a[it] == 4L && b[it] == 4L }) {
                "No-input control inconclusive: a match channel stopped"
            }
            fun moved(pitch: LongArray, baseline: LongArray) = pitch[11] == 1L &&
                maxOf(kotlin.math.abs(pitch[12] - baseline[12]),
                    kotlin.math.abs(pitch[14] - baseline[14])) >= 300
            if (a[11] == 1L) {
                if (!movedA && moved(a, initial.first)) {
                    movedA = true
                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_CONTROL_FIRST_MOTION side=A frame=${a[30]} x=${a[12]} z=${a[14]} speed=${a[15]}")
                }
            } else missingA++
            if (b[11] == 1L) {
                if (!movedB && moved(b, initial.second)) {
                    movedB = true
                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_CONTROL_FIRST_MOTION side=B frame=${b[30]} x=${b[12]} z=${b[14]} speed=${b[15]}")
                }
            } else missingB++
            peakA = maxOf(peakA, a[15])
            peakB = maxOf(peakB, b[15])
            val now = SystemClock.elapsedRealtime()
            if (now >= nextReport) {
                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_CONTROL_SAMPLE " +
                    "a=${a[8]},${a[11]},${a[12]},${a[13]},${a[14]},${a[15]},${a[30]} " +
                    "b=${b[8]},${b[11]},${b[12]},${b[13]},${b[14]},${b[15]},${b[30]}")
                nextReport = now + 5000
            }
            Thread.sleep(100)
        }
        Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_CONTROL_COMPLETE " +
            "movedA=$movedA movedB=$movedB missingA=$missingA missingB=$missingB peakA=$peakA peakB=$peakB")
    }

    private fun probeNormalMatchFlow(base: Long, checkInput: Boolean, checkTactical: Boolean, checkAutomation: Boolean, relay: TwoEngineRelay?) {
        val deadline = SystemClock.elapsedRealtime() + 120_000
        var nextReport = 0L
        var firstFrames: Pair<Long, Long>? = null
        while (SystemClock.elapsedRealtime() < deadline) {
            val advance = labNormalAdvance(base)
            assertTrue("The first normal match driver failed at $advance", advance >= 0)
            val a = requireNotNull(labSnapshot(base))
            val b = EngineHost.snapshot().values
            fun value(state: LongArray, index: Int) = state.getOrElse(index) { -1 }
            val now = SystemClock.elapsedRealtime()
            if (now >= nextReport) {
                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_NORMAL_FLOW stageA=$advance " +
                    "a=${listOf(2,3,4,5,6,7,8,9,10,30).joinToString(",") { value(a,it).toString() }} " +
                    "b=${listOf(2,3,4,5,6,7,8,9,10,30).joinToString(",") { value(b,it).toString() }}")
                nextReport = now + 5_000
            }
            fun playable(state: LongArray) = state.size >= 31 && (2..4).all { state[it] == 4L } &&
                state[8] == 17L && state[9] == 54L && state[10] == 22L && state[30] > 0
            if (playable(a) && playable(b)) {
                val initial = firstFrames
                if (initial == null) firstFrames = a[30] to b[30]
                else if (a[30] >= initial.first + 30 && b[30] >= initial.second + 30) {
                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_NORMAL_FLOW_KICKOFF_FRAMES_ADVANCED")
                    if (checkTactical) probeUpdatedTacticalReader(base)
                    if (InstrumentationRegistry.getArguments().getString("cacheProbe") == "true") probeRestartFrameCache(base)
                    if (checkAutomation) probeAutonomousBot(base, relay)
                    if (checkInput) probePassAfterKickoff(base, normalInput = true)
                    return
                }
            }
            assertTrue("The first engine stopped", labApplicationReady(base))
            assertTrue("The second engine stopped", EngineHost.isReady)
            Thread.sleep(100)
        }
        error("Normal match flow did not reach advancing kickoff on both engines")
    }

    private fun probeRestartFrameCache(base: Long) {
        val deadline = SystemClock.elapsedRealtime() + 30_000
        val seen = mutableSetOf<Long>()
        var nextReport = 0L
        while (SystemClock.elapsedRealtime() < deadline) {
            assertTrue("Match driver stopped during the frame cache probe", labNormalAdvance(base) >= 0)
            val s = requireNotNull(labSnapshot(base))
            if (s.size >= 105 && SystemClock.elapsedRealtime() >= nextReport) {
                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_CACHE_STATUS frame=${s[30]} source=${s[96]} " +
                    "cache=${s[98]} latest=${s[101]} world=${s[102]} sameController=${s[103]} count=${s[104]}")
                nextReport = SystemClock.elapsedRealtime() + 3000
            }
            if (s.size >= 105 && s[8] == 17L && s[96] == 2L && s[98] == 1L && s[99] >= 0 && seen.add(s[30])) {
                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_CACHE_SAMPLE frame=${s[30]} " +
                    "side=${s[35]} restart=${s[99]} selected=${s[100]} selectedSource=2 source=${s[96]}")
                if (seen.size >= 8) {
                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_CACHE_CAPTURED samples=${seen.size}")
                    return
                }
            }
            Thread.sleep(50)
        }
        error("The game-thread cache did not provide enough same-frame restart samples (${seen.size})")
    }

    private fun probeUpdatedTacticalReader(base: Long) {
        val deadline = SystemClock.elapsedRealtime() + 45_000
        var examined = 0
        var matched = 0
        while (SystemClock.elapsedRealtime() < deadline) {
            assertTrue("Normal match driver stopped during the tactical probe", labNormalAdvance(base) >= 0)
            val tactical = labNormalPlayState(base, -1)
            val raw = requireNotNull(labSnapshot(base))
            if (tactical != null && tactical.size == 56 && raw.size >= 92 && tactical[0].toLong() == raw[30]) {
                examined++
                val expectedSelected = if (raw[36] in 0L..21L && raw[36] / 11 == raw[35]) raw[36] else -1
                val headersAgree = tactical[1].toLong() == raw[35] && tactical[2].toLong() == expectedSelected && tactical[3].toLong() == raw[38] &&
                    tactical[4].toLong() == raw[90] && tactical[5].toLong() == raw[91] &&
                    tactical[6].toLong() == raw[12] && tactical[7].toLong() == raw[14] &&
                    tactical[8].toLong() == raw[13] && tactical[9].toLong() == raw[87] &&
                    tactical[10].toLong() == raw[88] && tactical[11].toLong() == raw[89]
                val playersAgree = (0 until 44).all { i ->
                    tactical[12 + i] == if (raw[43 + i] == Long.MIN_VALUE) Int.MIN_VALUE else raw[43 + i].toInt()
                }
                if (headersAgree && playersAgree) {
                    assertNotNull("The bot rejected the updated tactical state", BotPlayState.decode(tactical))
                    matched++
                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_NORMAL_TACTICAL_SAMPLE " +
                        "frame=${tactical[0]} values=${tactical.joinToString(",")}")
                    if (matched >= 8) {
                        Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_NORMAL_TACTICAL_MATCH frame=${tactical[0]} " +
                            "side=${tactical[1]} selected=${tactical[2]} restart=${tactical[11]} matched=$matched examined=$examined")
                        return
                    }
                }
            }
            Thread.sleep(100)
        }
        error("Too few tactical states matched a second same-frame pitch snapshot ($matched matches, $examined candidates)")
    }

    private fun probeAutonomousBot(base: Long, relay: TwoEngineRelay?) {
        assertTrue("The updated bot did not accept automatic control", EngineHost.startInputTest(true, automatic = true))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pid = EngineHost.enginePid
        require(pid > 0)
        val journal = File(context.filesDir, "engine-events").listFiles()?.singleOrNull { it.name.endsWith("-$pid.log") }
            ?: error("The test bot's event journal is unavailable")
        val firstA = requireNotNull(labSnapshot(base))[30]
        val firstB = EngineHost.snapshot().values[30]
        val args = InstrumentationRegistry.getArguments()
        val profile = args.getString("profilePair") == "true"
        val checkHalftime = args.getString("halftimeProbe") == "true"
        val naturalHalftime = checkHalftime && BuildConfig.NATURAL_HALFTIME_TEST
        val durationSeconds = args.getString("automationDurationSec")
            ?.toLongOrNull()?.coerceIn(10, 420) ?: if (naturalHalftime) 420L else 30L
        val minimumFrames = if (naturalHalftime) 600L else 30L
        val resumedFrames = args.getString("halftimeResumeFrames")
            ?.toLongOrNull()?.coerceIn(minimumFrames, 900) ?: minimumFrames
        val deadline = SystemClock.elapsedRealtime() + durationSeconds * 1000
        var lastA = firstA
        var lastB = firstB
        var nextReport = 0L
        var sawBreakA = false
        var sawBreakB = false
        var lastBreakFrame = 0L
        var enteredBreakAt = 0L
        var playableAgainAt = 0L
        var resumedAt: Pair<Long, Long>? = null
        var resumed = false
        var nextConfirm = 0L
        var confirmMenu = -1L
        var confirms = 0
        val firstBrain = BotBrain()
        val firstTracker = BotControlTracker()
        val firstActionWindow = BotActionWindow()
        val firstCelebration = GoalCelebration()
        var nextSample = 0L
        var firstLastFrame = 0
        var firstHeld: BotAction? = null
        var firstRelease = 0L
        while (SystemClock.elapsedRealtime() < deadline) {
            val stage = labNormalAdvance(base)
            if (stage < 0) {
                val stoppedA = labSnapshot(base)
                val stoppedB = EngineHost.snapshot().values
                fun flags(s: LongArray?) = if (s != null && s.size > 7) (2..7).joinToString(",") { s[it].toString() } else "unavailable"
                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_AUTOMATION_FAILURE stage=$stage " +
                    "a=${flags(stoppedA)} b=${flags(stoppedB)} relay=${relay?.diagnostic()}")
            }
            assertTrue("The first match driver stopped during automatic play ($stage)", stage >= 0)
            val a = requireNotNull(labSnapshot(base))
            val b = EngineHost.snapshot().values
            assertTrue("A data channel stopped during automatic play", (2..4).all { a[it] == 4L && b[it] == 4L })
            lastA = a[30]; lastB = b[30]
            val now = SystemClock.elapsedRealtime()
            if (profile && now >= nextSample) {
                Log.i("PeerlinkUpdatedEngineTest", "LOCAL_PAIR_FRAME ms=$now home=$lastA away=$lastB phases=${a[8]},${b[8]}")
                nextSample = now + 500
            }
            if (checkHalftime || profile) {
                firstHeld?.let { held ->
                    if (now >= firstRelease || a[8] != 17L) {
                        labNormalInput(base, held.key, false)
                        firstHeld = null
                    }
                }
                if (a[8] == 17L && firstHeld == null) {
                    val state = BotPlayState.decode(labNormalPlayState(base, firstLastFrame))
                    if (state != null) {
                        firstLastFrame = state.frame
                        if (!state.defendingFreeKick && !firstCelebration.observingGoal(state)) {
                            val control = firstTracker.resolve(state)
                            val plan = firstBrain.decide(control)
                            val action = plan.action
                            val canPress = action != null && firstTracker.canKick(control) &&
                                firstActionWindow.available(now, action, control)
                            val stick = if (action != null && !action.defensive && !canPress)
                                firstBrain.carryBetweenKicks(control) else plan.stick
                            if (labNormalMotion(base, stick.x, stick.y, if (stick.sprint) 1f else 0f) &&
                                canPress && action != null && labNormalInput(base, action.key, true)) {
                                firstHeld = action
                                firstRelease = now + action.holdMs
                                firstTracker.kickSent(control)
                                firstActionWindow.sent(now, action, control.selected, control.centreRestart)
                            }
                        } else {
                            labNormalMotion(base, 0f, 0f, 0f)
                        }
                    }
                }
            }
            if (checkHalftime) {
                if (a[8] == 21L) {
                    sawBreakA = true
                    lastBreakFrame = maxOf(lastBreakFrame, a[30])
                    if (enteredBreakAt == 0L) enteredBreakAt = now
                    if (a[32] != confirmMenu) { confirmMenu = a[32]; confirms = 0; nextConfirm = 0 }
                    if (!naturalHalftime && (a[32] == 3L || a[32] == 5L) && confirms < 2 &&
                        now >= nextConfirm && labHalftimeConfirm(base)) {
                        Thread.sleep(120)
                        assertTrue("The first engine could not release its halftime button", labNormalInput(base, 96, false))
                        confirms++
                        nextConfirm = now + 2500
                        Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_HALFTIME_CONFIRM menu=${a[32]} attempt=$confirms")
                    }
                }
                if (b[8] == 21L) {
                    sawBreakB = true
                    lastBreakFrame = maxOf(lastBreakFrame, b[30])
                    if (enteredBreakAt == 0L) enteredBreakAt = now
                }
                val playable = !naturalHalftime ||
                    (EngineSnapshot(a).canTestPass && EngineSnapshot(b).canTestPass)
                if (sawBreakA && sawBreakB && a[8] == 17L && b[8] == 17L && playable) {
                    val first = resumedAt
                    if (first == null) {
                        resumedAt = a[30] to b[30]
                        playableAgainAt = now
                    } else if (a[30] >= first.first + resumedFrames && b[30] >= first.second + resumedFrames) {
                        resumed = true
                        Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_HALFTIME_RESUMED a=${a[30]} b=${b[30]}")
                        break
                    }
                }
            }
            if (now >= nextReport && b.size >= 98) {
                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_AUTOMATION_SAMPLE frame=${b[30]} phase=${b[8]} " +
                    "ready=${b[29]} waiting=${b[92]} tick=${b[93]} stop=${b[94]},${b[95]} " +
                    "cursor=${b[37]} selected=${b[36]} restart=${b[89]} " +
                    "restartSource=${b[96]} selectedSource=${b[97]} ball=${b[12]},${b[14]} " +
                    "halfA=${a[8]},${a[32]} halfB=${b[8]},${b[32]} relay=${relay?.diagnostic()}")
                nextReport = now + 3000
            }
            Thread.sleep(if (profile) 40 else 250)
        }
        firstHeld?.let { labNormalInput(base, it.key, false) }
        val lines = journal.readLines().filter { it.contains("BOT_PLAY_STATE ") || it.contains("BOT_PLAY_ACTION ") ||
            it.contains("BOT_PLAY_TACTICS_STOPPED ") || it.contains("BOT_PLAY_READ_REJECT_1120 ") }
        val states = lines.count { it.contains("BOT_PLAY_STATE ") }
        val actions = lines.count { it.contains("BOT_PLAY_ACTION ") }
        val stopped = lines.count { it.contains("BOT_PLAY_TACTICS_STOPPED ") }
        val rejects = lines.count { it.contains("BOT_PLAY_READ_REJECT_1120 ") }
        val movement = Regex("stick[XY]=(-?[0-9.]+)")
        val moved = lines.any { line -> movement.findAll(line).any { it.groupValues[1].toDoubleOrNull()?.let { n -> kotlin.math.abs(n) > 0.01 } == true } }
        Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_AUTOMATION_SUMMARY seconds=$durationSeconds frames=${lastA-firstA},${lastB-firstB} " +
            "states=$states actions=$actions moved=$moved tacticsStopped=$stopped readRejectSamples=$rejects")
        assertTrue("The matches did not continue advancing", lastA - firstA > 300 && lastB - firstB > 300)
        if (checkHalftime) assertTrue("Both engines did not resume after halftime (breakA=$sawBreakA breakB=$sawBreakB)", resumed)
        assertEquals("The bot's tactical worker stopped", 0, stopped)
        // Action records are emitted only after a tactical state was decoded;
        // the periodic state log can be skipped when input is briefly unavailable.
        assertTrue("The bot did not report any readable tactical state", states > 0 || actions > 0)
        assertTrue("No movement or action from the bot was recorded", moved || actions > 0)
        if (naturalHalftime) {
            val lastCommonFrame = minOf(lastA, lastB)
            val verified = verifyNaturalHalftimeChecksums(journal, lastBreakFrame, lastCommonFrame)
            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_NATURAL_HALFTIME_VERIFIED " +
                "breakMs=${playableAgainAt - enteredBreakAt} frames=$resumedFrames checks=$verified " +
                "frameRange=${lastBreakFrame + 1}..$lastCommonFrame")
        }
    }

    private fun verifyNaturalHalftimeChecksums(journal: File, breakFrame: Long, lastCommonFrame: Long): Int {
        check(breakFrame > 0 && lastCommonFrame > breakFrame) { "Invalid halftime verification frame range" }
        val comparison = Regex("""\bMATCH_CHECK_COMPARE frame=(\d+) localValue=(\d+) peerValue=(\d+) equal=([01])\b""")
        val checkedFrames = mutableSetOf<Long>()
        journal.forEachLine { line ->
            check("BOT_HALFTIME_CONFIRM " !in line && "LAB_HALFTIME_HANDOFF event=" !in line) {
                "A halftime intervention was recorded in the automatic restart test"
            }
            val match = comparison.find(line) ?: return@forEachLine
            val (frameText, local, peer, equal) = match.destructured
            val frame = frameText.toLong()
            if (frame > breakFrame && frame <= lastCommonFrame) {
                assertTrue("Different engine checksums at second-half frame $frame", local == peer && equal == "1")
                checkedFrames += frame
            }
        }
        assertTrue("Only ${checkedFrames.size} distinct second-half frames had checksum comparisons", checkedFrames.size >= 8)
        return checkedFrames.size
    }

    // Move past automatic kickoff. Use the old bot's geometry check to find
    // an unambiguous selected player near the ball; this is not proof of
    // possession, so a press and subsequent motion remain inconclusive.
    private fun probePassAfterKickoff(base: Long, normalInput: Boolean = false) {
        fun snapshotPair() = requireNotNull(labSnapshot(base)) to EngineHost.snapshot().values
        fun playable(s: LongArray) = s.size >= 39 && s[8] == 17L && s[9] == 54L && s[10] == 22L && s[11] == 1L
        fun connected(a: LongArray, b: LongArray) = (2..4).all { a[it] == 4L && b[it] == 4L }
        fun displacement(a: LongArray, b: LongArray) = maxOf(kotlin.math.abs(a[12] - b[12]), kotlin.math.abs(a[14] - b[14]))
        fun fields(s: LongArray) = "phase=${s[8]} ball=${s[11]},${s[12]},${s[13]},${s[14]},${s[15]} " +
            "frame=${s.getOrElse(30) { -1 }} channels=${s[2]},${s[3]},${s[4]} modelError=${s[7]} reason=${s.getOrElse(23) { -1 }} " +
            "ready=${s.getOrElse(29) { 0 }} cursor=${s.getOrElse(37) { 0 }} side=${s.getOrElse(35) { -1 }} selected=${s.getOrElse(36) { -1 }} reportedOwner=${s.getOrElse(38) { -2 }} " +
            "selectedPos=${s.getOrElse(39) { Long.MIN_VALUE }},${s.getOrElse(40) { Long.MIN_VALUE }} " +
            "ownerPos=${s.getOrElse(41) { Long.MIN_VALUE }},${s.getOrElse(42) { Long.MIN_VALUE }}"
        fun report(label: String, a: LongArray, b: LongArray) =
            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_IN_PLAY_$label A[${fields(a)}] B[${fields(b)}]")
        fun nearestPlayer(s: LongArray): String {
            if (s.size < 87 || s[11] != 1L) return "unavailable"
            var nearest = -1
            var distance = Double.POSITIVE_INFINITY
            for (player in 0 until 22) {
                val x = s[43 + 2 * player]; val z = s[44 + 2 * player]
                if (x == Long.MIN_VALUE || z == Long.MIN_VALUE) continue
                val d = kotlin.math.hypot((x - s[12]).toDouble(), (z - s[14]).toDouble())
                if (d < distance) { nearest = player; distance = d }
            }
            return if (nearest < 0) "unavailable" else "$nearest,${distance.toLong()}"
        }

        val deadline = SystemClock.elapsedRealtime() + 120_000
        var sawKickoff = false
        var stableSince = 0L
        var anchor: Pair<LongArray, LongArray>? = null
        var nextReport = 0L
        var nextProbe = 0L
        while (SystemClock.elapsedRealtime() < deadline) {
            val pair = snapshotPair()
            val (a, b) = pair
            val now = SystemClock.elapsedRealtime()
            if (!connected(a, b)) {
                report("CHANNEL_STOP", a, b)
                error("In-play test inconclusive: a match channel stopped")
            }
            if (now >= nextReport) { report("WAIT", a, b); nextReport = now + 5000 }
            if (playable(a) && playable(b)) {
                if (maxOf(kotlin.math.abs(a[12]), kotlin.math.abs(a[14])) >= 2000 &&
                    maxOf(kotlin.math.abs(b[12]), kotlin.math.abs(b[14])) >= 2000) sawKickoff = true
                val atRest = a[15] < 150 && b[15] < 150
                val old = anchor
                if (sawKickoff && atRest && (old == null || displacement(a, old.first) <= 100 && displacement(b, old.second) <= 100)) {
                    if (stableSince == 0L) { stableSince = now; anchor = pair }
                } else {
                    stableSince = 0L
                    anchor = null
                }
                val side = when {
                    nearbySelectedPlayerCandidate(a) -> "home"
                    !normalInput && nearbySelectedPlayerCandidate(b) -> "away"
                    else -> null
                }
                if (side != null && stableSince != 0L && now - stableSince >= 2500 && now >= nextProbe) {
                    nextProbe = now + 1000
                    val enumerated = if (side == "home") labProbeController(base) else EngineHost.probeController()
                    if (enumerated) {
                        val before = snapshotPair()
                        val local = if (side == "home") before.first else before.second
                        if (connected(before.first, before.second) && playable(before.first) && playable(before.second) &&
                            before.first[15] < 150 && before.second[15] < 150 && nearbySelectedPlayerCandidate(local)) {
                            report("READY_$side", before.first, before.second)
                            val send: (Boolean) -> Boolean = if (normalInput)
                                { down -> labNormalInput(base, BotAction.PASS.key, down) }
                            else if (side == "home") { down -> labPass(base, down) }
                            else { down -> EngineHost.passLab(down) }
                            check(send(true)) { "In-play test inconclusive: the input gate closed" }
                            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_IN_PLAY_INPUT_SENT side=$side")
                            try { Thread.sleep(BotAction.PASS.holdMs) }
                            finally { check(send(false)) { "In-play test did not release the button" } }
                            val observeUntil = SystemClock.elapsedRealtime() + 15_000
                            while (SystemClock.elapsedRealtime() < observeUntil) {
                                val (afterA, afterB) = snapshotPair()
                                check(connected(afterA, afterB)) { "In-play test inconclusive: a match channel stopped after input" }
                                if (playable(afterA) && playable(afterB) && displacement(afterA, before.first) >= 300 &&
                                    displacement(afterB, before.second) >= 300 && afterA[30] == afterB[30] &&
                                    displacement(afterA, afterB) <= 100) {
                                    report("INPUT_AND_BALL_MOVED", afterA, afterB)
                                    // Follow the ball rather than treating motion alone as a pass.
                                    // A nearby player is only a positional observation, not
                                    // proof that the game assigned possession to that player.
                                    val followUntil = SystemClock.elapsedRealtime() + 10_000
                                    var nextFollow = 0L
                                    while (SystemClock.elapsedRealtime() < followUntil) {
                                        val (followA, followB) = snapshotPair()
                                        if (!connected(followA, followB)) {
                                            report("FOLLOW_CHANNEL_STOP", followA, followB)
                                            error("In-play result inconclusive: a match channel stopped during the follow-up")
                                        }
                                        val time = SystemClock.elapsedRealtime()
                                        if (time >= nextFollow && playable(followA) && playable(followB) &&
                                            followA[30] == followB[30] && displacement(followA, followB) <= 100) {
                                            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_IN_PLAY_FOLLOW " +
                                                "frame=${followA[30]} ball=${followA[12]},${followA[13]},${followA[14]} " +
                                                "speed=${followA[15]} nearestPlayer=${nearestPlayer(followA)}")
                                            nextFollow = time + 500
                                        }
                                        Thread.sleep(100)
                                    }
                                    error("In-play result needs command verification; motion alone does not prove a pass")
                                }
                                Thread.sleep(100)
                            }
                            val last = snapshotPair()
                            report("NO_RESPONSE", last.first, last.second)
                            error("No in-play ball response observed after the input")
                        }
                    }
                }
            } else {
                stableSince = 0L
                anchor = null
            }
            Thread.sleep(200)
        }
        val last = snapshotPair()
        report("INCONCLUSIVE", last.first, last.second)
        error("In-play test inconclusive: no unambiguous selected player near the ball")
    }

    private fun probeOpeningPass(base: Long) {
        fun snapshotPair() = requireNotNull(labSnapshot(base)) to EngineHost.snapshot().values
        fun atCentre(pitch: LongArray) = kotlin.math.abs(pitch[12]) < 1000 &&
            kotlin.math.abs(pitch[14]) < 1000 && pitch[15] < 100
        fun connected(a: LongArray, b: LongArray) = (2..4).all { a[it] == 4L && b[it] == 4L }
        fun playable(pitch: LongArray) = pitch[8] == 17L && pitch[9] == 54L &&
            pitch[10] == 22L && pitch[11] == 1L
        fun playerSelected(pitch: LongArray) = pitch.size >= 38 && pitch[37] == 1L &&
            pitch[35] in 0L..1L && pitch[36] in 0L..21L && pitch[36] / 11 == pitch[35]
        fun report(label: String, a: LongArray, b: LongArray) {
            fun fields(state: LongArray) = "phase=${state[8]} core=${state[9]} players=${state[10]} " +
                "ball=${state[11]},${state[12]},${state[13]},${state[14]},${state[15]} " +
                "frame=${state[30]} cursor=${state.getOrElse(37) { 0 }} " +
                "side=${state.getOrElse(35) { -1 }} selected=${state.getOrElse(36) { -1 }}"
            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_PASS_$label A[${fields(a)}] B[${fields(b)}]")
        }
        // An earlier successful 11.1 test observed eight stationary seconds
        // before one home pass. A separate success counted playable samples,
        // which need not be consecutive. Do not mistake an opening transition
        // for a pass failure, or press before a player actually has a cursor.
        fun awaitOpening(label: String, probe: () -> Boolean): Pair<LongArray, LongArray> {
            val deadline = SystemClock.elapsedRealtime() + 90_000
            var stableSince = 0L
            var firstFrames = 0L to 0L
            var nextReport = 0L
            var nextProbe = 0L
            while (SystemClock.elapsedRealtime() < deadline) {
                val pair = snapshotPair()
                val (a, b) = pair
                val now = SystemClock.elapsedRealtime()
                assertTrue("Pass test inconclusive: a match channel stopped before $label input", connected(a, b))
                if (now >= nextReport) {
                    report("BASELINE_${label.uppercase()}", a, b)
                    nextReport = now + 5000
                }
                if (playable(a) && playable(b) && atCentre(a) && atCentre(b)) {
                    if (stableSince == 0L) {
                        stableSince = now
                        firstFrames = a[30] to b[30]
                    }
                    val controlled = if (label == "home") a else b
                    if (now - stableSince >= 8000 && a[30] > firstFrames.first && b[30] > firstFrames.second &&
                        playerSelected(controlled) && controlled[29] == 1L && now >= nextProbe) {
                        nextProbe = now + 1000
                        if (probe()) {
                            val verified = snapshotPair()
                            val local = if (label == "home") verified.first else verified.second
                            if (connected(verified.first, verified.second) && playable(verified.first) &&
                                playable(verified.second) && atCentre(verified.first) && atCentre(verified.second) &&
                                playerSelected(local) && local[29] == 1L) {
                                report("READY_${label.uppercase()}", verified.first, verified.second)
                                Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_PASS_CONTROLLER side=$label enumerated=true")
                                return verified
                            }
                        }
                    }
                } else {
                    stableSince = 0L
                }
                Thread.sleep(200)
            }
            val last = snapshotPair()
            report("INCONCLUSIVE_${label.uppercase()}", last.first, last.second)
            error("Pass test inconclusive: no stable opening with a selected $label player")
        }
        fun attempt(label: String, send: (Boolean) -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + 4_000
            var sent = send(true)
            while (!sent && SystemClock.elapsedRealtime() < deadline) {
                // Wait for the original input gate without posting a press.
                Thread.sleep(75)
                sent = send(true)
            }
            assertTrue("The $label never became ready to send a pass", sent)
            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_PASS_INPUT_SENT side=$label")
            try {
                Thread.sleep(BotAction.PASS.holdMs)
            } finally {
                assertTrue("The $label did not release the pass button", send(false))
            }
        }
        fun waitForBall(label: String, before: Pair<LongArray, LongArray>, duration: Long): Boolean {
            val deadline = SystemClock.elapsedRealtime() + duration
            var firstMoved = false
            var secondMoved = false
            var peakA = 0L
            var peakB = 0L
            var lastReport = 0L
            do {
                val (a, b) = snapshotPair()
                assertTrue("Pass test inconclusive: a match channel stopped after $label input", connected(a, b))
                fun moved(pitch: LongArray, baseline: LongArray) = pitch[11] == 1L &&
                    maxOf(kotlin.math.abs(pitch[12] - baseline[12]),
                        kotlin.math.abs(pitch[14] - baseline[14])) >= 300
                firstMoved = firstMoved || moved(a, before.first)
                secondMoved = secondMoved || moved(b, before.second)
                peakA = maxOf(peakA, a[15])
                peakB = maxOf(peakB, b[15])
                val now = SystemClock.elapsedRealtime()
                if (now - lastReport >= 1000) {
                    report("AFTER_${label.uppercase()}", a, b)
                    lastReport = now
                }
                // Matching motion is useful evidence but cannot prove the
                // button caused a pass: the no-input control also moved.
                val sameFrame = a[30] == b[30] && a[30] > 0
                val sameBall = maxOf(kotlin.math.abs(a[12] - b[12]),
                    kotlin.math.abs(a[14] - b[14])) <= 100
                if (firstMoved && secondMoved && moved(a, before.first) && moved(b, before.second) &&
                    sameFrame && sameBall) {
                    report("INPUT_AND_BALL_MOVED", a, b)
                    Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_PASS_MOTION side=$label peakA=$peakA peakB=$peakB")
                    Thread.sleep(750) // Let the opt-in, read-only observer flush its last samples.
                    error("Pass result inconclusive: the ball also moved in the no-input control")
                }
                Thread.sleep(100)
            } while (SystemClock.elapsedRealtime() < deadline)
            Log.i("PeerlinkUpdatedEngineTest", "UPDATED_PAIR_PASS_OBSERVATION_END side=$label movedA=$firstMoved movedB=$secondMoved peakA=$peakA peakB=$peakB")
            check(!firstMoved && !secondMoved) {
                "Pass test inconclusive: motion was observed without matching the two engines at the same frame"
            }
            return false
        }
        // Send one home press as in the earlier successful test. Only try the
        // other participant if neither copy has moved in the observation window.
        val homeBefore = awaitOpening("home") { labProbeController(base) }
        attempt("home") { down -> labPass(base, down) }
        if (waitForBall("home", homeBefore, 15_000)) return
        val awayBefore = awaitOpening("away") { EngineHost.probeController() }
        attempt("away") { down -> EngineHost.passLab(down) }
        if (waitForBall("away", awayBefore, 15_000)) return
        val last = snapshotPair()
        report("TIMEOUT", last.first, last.second)
        error("No measurable ball response to either pass in this lab test")
    }

    private fun syntheticMatchContext(uid: Int, teamId: Int): ByteArray {
        return matchContext(uid.toLong(), 12345L, teamId, "lab-session-$uid")
    }

    private fun matchContext(uid: Long, gameId: Long, teamId: Int, sessionId: String): ByteArray {
        require(uid in 1..0xffffffffL && gameId > 0 && teamId > 0)
        val sid = sessionId.toByteArray(Charsets.UTF_8)
        require(sid.size in 1..512)
        val category = "MYCLUB_LOBBY_ROOM_MATCH_1VS1".toByteArray(Charsets.UTF_8)
        val protocol = GateProtocol.EFOOTBALL_11_2
        val keyword = GateCodec.sKeyword(protocol.clientVersion, protocol.build).toByteArray(Charsets.ISO_8859_1)
        check(keyword.size == 8)
        return ByteBuffer.allocate(32 + sid.size + category.size + keyword.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(byteArrayOf(82, 71, 73, 49)).putInt(uid.toInt()).putLong(gameId).putInt(teamId)
            putInt(sid.size).putInt(category.size).putInt(keyword.size)
            put(sid).put(category).put(keyword)
        }.array()
    }
}
