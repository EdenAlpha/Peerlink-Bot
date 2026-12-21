package com.peerlink.app.bot

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.peerlink.app.core.AppState
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Two original engines and an explicitly owned local TLS TURN server.
 * The separate fixture mailbox carries their opaque connection records.
 * No Konami authentication, server match ID or kickoff is asserted here.
 */
@RunWith(AndroidJUnit4::class)
class BotEngineTurnPairPhoneTest {
    @Test(timeout = 900_000) fun opensConfiguredTransportWithOriginalConnectionRecordsWhenNeeded() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val args = InstrumentationRegistry.getArguments()
        val uid = args.getString("botUid")!!.toLong()
        val peer = args.getString("peerUid")!!.toLong()
        val role = requireNotNull(args.getString("pairRole"))
        require(role == "A" || role == "B")
        val start = requireNotNull(args.getString("connectingStart")).toLong()
        val beforePeerDelay = args.getString("beforePeerDelayMs", "0").toLong()
        require(beforePeerDelay in 0..180_000)
        val root = File(context.filesDir, "early-channel-test")
        val squad = File(root, "squad.dto").readBytes()
        val input = File(root, "turn.dto").readBytes()
        val mailbox = DatagramSocket(InetSocketAddress("127.0.0.1", if (role == "A") 39205 else 39206))
            .apply { soTimeout = 25 }
        if (role == "A") BotWireRecorder.start(context)
        val ferry = if (role == "A") ProductionPairFerry(uid, peer) else null
        try {
            if (args.getString("verifyNoExtraFiles") == "true") {
                GameResourcePacks.prepare(context)
                val audit = AppState.getLogs()
                assertTrue("The phone-only discovery did not run", audit.contains("RESOURCE_DISCOVERY"))
                assertTrue("Extra resource downloads were not disabled", audit.contains("networkAllowed=false"))
                assertTrue("The no-extra-files setup was not exercised", audit.contains("HEADLESS_OPTIONAL missing=63"))
                Log.i("PeerlinkTurnTest", "NO_EXTRA_FILES_PREPARED role=$role downloads=0 missing=63")
            }
            assertTrue(EngineBridge.stageEngine(context))
            assertTrue(EngineHost.lastError, EngineHost.prepare(context, uid))
            assertTrue("File verification did not reach the exported log",
                AppState.getLogs().contains("[BOT-FILES] SUMMARY result=PASS"))
            // The physical failure occurs before match setup. Checking only
            // logcat or calling loadingDiagnostics from the test would miss
            // the user's actual export path, so assert the service delivered it.
            val diagnosticDeadline = System.nanoTime() + 5_000_000_000L
            while (!AppState.getLogs().contains("NETWORK_STARTUP networkSdkPhase=") &&
                System.nanoTime() < diagnosticDeadline) Thread.sleep(25)
            val startupAudit = AppState.getLogs()
            assertTrue("Network startup details were absent from the export before match setup",
                startupAudit.contains("NETWORK_STARTUP networkSdkPhase="))
            assertTrue("The original resolver observer was not installed",
                startupAudit.contains("networkResolverObserver=1"))
            assertTrue("The original socket observers were not installed",
                startupAudit.contains("socketObservers=127"))
            if (BotRendering.headless(context)) assertTrue(
                "The bot's local discovery service was not ready before network startup",
                startupAudit.contains("localStunReady=true"))
            Log.i("PeerlinkTurnTest", "NETWORK_STARTUP_${role}_EXPORTED_BEFORE_MATCH_SETUP")
            val settings = MatchServerSettings.fromResponse(mapOf("result" to "NOERR",
                "is_revision_check" to args.getString("revisionCheck", "YES")))
            val revisionCheck = settings.revisionCheck
            assertTrue("Could not apply the server revision policy", EngineHost.configureServerSettings(settings))
            val nativeTurnRequest = EngineHost.turnRequest()
            assertTrue(nativeTurnRequest.size in 5..1028)
            File(root, "turn-request.dto").writeBytes(nativeTurnRequest)
            assertTrue(EngineHost.configureTurn(input))
            Log.i("PeerlinkTurnTest", "ORIGINAL_TURN_${role}_CONFIGURED beforePeerDelayMs=$beforePeerDelay")
            if (beforePeerDelay > 0) Thread.sleep(beforePeerDelay)
            val record = requireNotNull(EngineHost.buildPeerRecord(peer,
                "127.0.0.1", if (role == "A") PeerSlot.ENGINE_PORT else 39202,
                "127.0.0.2", if (role == "A") PeerSlot.ENGINE_REFLEXIVE_PORT else 39204,
                if (role == "A") 271581328 else 270532787,
                "::", 0, "::", 0, 0))
            assertTrue(EngineHost.setPeers(record))
            if (role == "A") PeerSlot.engineAttached = true
            assertTrue(EngineHost.beginIntroduction(peer, start))
            assertTrue(PeerConnectionPhase.openAfterNetworkIo(
                running = { true }, transportIoReady = EngineHost::transportIoReady,
                openSession = { EngineHost.openSession(peer, start) },
                progress = { Log.i("PeerlinkTurnTest", "TURN_${role}_NETWORK_IO_READY state=$it") },
                timeoutSeconds = 45, pause = { Thread.sleep(100) },
            ))
            var prepared = false
            var acceptedPeerRecord = false
            var nextAnnouncement = 0L
            var lastState = ""
            val deadline = System.nanoTime() + 90_000_000_000L
            while (true) {
                val ownAddress = EngineHost.turnAddress()
                val now = System.nanoTime()
                if (ownAddress != null && now >= nextAnnouncement) {
                    mailbox.send(DatagramPacket(ownAddress, ownAddress.size,
                        InetSocketAddress("127.0.0.1", if (role == "A") 39206 else 39205)))
                    nextAnnouncement = now + 250_000_000
                }
                try {
                    val incoming = DatagramPacket(ByteArray(2048), 2048)
                    mailbox.receive(incoming)
                    assertTrue(EngineHost.peerTurnAddress(incoming.data.copyOf(incoming.length)))
                    if (!acceptedPeerRecord)
                        Log.i("PeerlinkTurnTest", "ORIGINAL_TURN_${role}_PEER_RECORD_ACCEPTED bytes=${incoming.length}")
                    acceptedPeerRecord = true
                } catch (_: SocketTimeoutException) { }
                val state = EngineHost.snapshot()
                val line = state.values.contentToString()
                if (line != lastState) {
                    Log.i("PeerlinkTurnTest", "TURN_$role state=$line")
                    lastState = line
                }
                assertTrue("The engine selected its fallback transport: $line", state.configuredTurnTransport)
                if (!prepared && state.sessionConnected) {
                    assertTrue(EngineHost.prepareChannels(peer, squad, if (role == "A") uid else peer))
                    prepared = true
                }
                if (prepared && state.connected) break
                assertTrue("Configured transport did not open: $line", now < deadline)
                Thread.sleep(50)
            }
            // Original direct P2P can connect without allocating TURN; in that
            // case the engine correctly publishes no relay connection record.
            // Any record that is published still travels unchanged via mailbox.
            Log.i("PeerlinkTurnTest", "ORIGINAL_CONFIGURED_TURN_${role}_METADATA localBytes=${EngineHost.turnAddress()?.size ?: 0} peerAccepted=$acceptedPeerRecord")
            assertFalse(EngineHost.snapshot().canTestPass)
            Log.i("PeerlinkTurnTest", "ORIGINAL_CONFIGURED_TURN_${role}_CHANNELS_CONNECTED")
            if (BotRendering.headless(context)) {
                val discoveryLog = AppState.getLogs()
                assertTrue("The original SDK did not receive local STUN replies",
                    Regex("localStunReplies=[1-9][0-9]*").containsMatchIn(discoveryLog))
                Log.i("PeerlinkTurnTest", "LOCAL_DISCOVERY_${role}_ORIGINAL_SDK_CONNECTED")
            }
            Thread.sleep(3000)
            val connected = EngineHost.snapshot()
            assertTrue(connected.connected)
            assertEquals(35, connected.values.size)
            assertEquals(0L, connected.values[23])
            assertEquals(1L, connected.values[26])
            assertEquals(2L, connected.values[28])
            assertEquals("Original model did not inherit the configured server policy", if (revisionCheck) 1L else 0L, connected.values[25])
            assertTrue("Native metadata synchronization did not complete", connected.metadataReady)
            assertFalse("Changing policy during an active match must be refused",
                EngineHost.configureServerSettings(settings.copy(revisionCheck = !revisionCheck)))
            assertEquals(if (revisionCheck) 1L else 0L, EngineHost.snapshot().values[25])
            Log.i("PeerlinkTurnTest", "ORIGINAL_SERVER_REVISION_POLICY_${role}_VERIFIED enabled=$revisionCheck")
            val side = if (role == "A") 0 else 1
            assertTrue("Native game-side assignment disagrees with the owned room fixture",
                EngineHost.loadingDiagnostics().contains("ownSide=$side"))
            Log.i("PeerlinkTurnTest", "ORIGINAL_ROOM_SIDE_${role}_VERIFIED ownSide=$side")
            assertTrue("Independent native monitor did not reach the export log",
                AppState.getLogs().contains("[BOT-DIAG] NATIVE_STATE"))
            Log.i("PeerlinkTurnTest", "ORIGINAL_CONFIGURED_TURN_${role}_DIAGNOSTICS_ACTIVE")
            // Explicit private lab fixture for observing the later production
            // loading path. A retained context is not fresh authentication or
            // proof of a server-authorized kickoff.
            if (args.getString("matchLoadingProbe") == "true") {
                val contextInput = java.nio.ByteBuffer.wrap(File(root, "context.dto").readBytes())
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN)
                require(contextInput.int == 0x31494752 && contextInput.int.toLong() == uid)
                val gameId = contextInput.long
                contextInput.int // team ID is read from the squad by the production adapter.
                val sidSize = contextInput.int
                val categorySize = contextInput.int
                val keywordSize = contextInput.int
                require(sidSize in 1..512 && categorySize in 1..64 && keywordSize == 8)
                require(contextInput.remaining() == sidSize + categorySize + keywordSize)
                val sid = ByteArray(sidSize).also { contextInput.get(it) }.toString(Charsets.UTF_8)
                val roomRules = File(root, "room-rules.dto").readBytes()
                val expectedMatchTime = java.nio.ByteBuffer.wrap(roomRules)
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(12)
                assertTrue("Production match setup rejected the private fixture",
                    EngineHost.setupMatch(peer, gameId, sid, squad, roomRules))
                val manualPassProbe = args.getString("manualPassProbe") == "true"
                val verifyAutomaticPass = args.getString("verifyAutomaticPass") == "true"
                require(!verifyAutomaticPass || !manualPassProbe)
                // Exercise the production controller path without a test-only
                // controller enumeration or any inputs from the away peer.
                // A stock touch-controlled reference peer does not receive the
                // host's explicit controller configuration. Allow that
                // asymmetry when comparing the real phone's state-check stop.
                val controllerConfiguration = args.getString("controllerConfiguration", "true").toBooleanStrict()
                assertEquals(controllerConfiguration, EngineHost.startInputTest(controllerConfiguration,
                    automatic = !manualPassProbe && role == "A"))
                var synchronizedBeforePrematch = false
                var passAccepted = false
                var playableSamples = 0
                val holdSeconds = args.getString("matchLoadingProbeSeconds", "30").toInt()
                require(holdSeconds in 30..600)
                val passDelaySeconds = args.getString("passProbeDelaySeconds", "0").toInt()
                require(passDelaySeconds in 0..180)
                val promptContinue = args.getString("requirePromptContinue") == "true"
                val kickoffDeadlineSeconds = args.getString("kickoffDeadlineSeconds", "0").toInt()
                require(kickoffDeadlineSeconds in 0..300)
                val loadingStartedAt = android.os.SystemClock.elapsedRealtime()
                var previewStartedAt = 0L
                var continueObserved = false
                var previewLeft = false
                var kickoffObserved = false
                var ballMotionObserved = false
                var simulationGateObserved = false
                repeat(holdSeconds) {
                    Thread.sleep(1000)
                    val loading = EngineHost.snapshot()
                    if (loading.matchConstructed && loading.ballOnPitch) playableSamples++
                    Log.i("PeerlinkTurnTest", "MATCH_LOADING_PROBE_$role state=${loading.values.contentToString()}")
                    val details = EngineHost.loadingDiagnostics()
                    if (loading.matchConstructed && loading.ballOnPitch) {
                        if (details.contains("simulationTickGate=1"))
                            assertTrue("The original peer setup exchange did not complete: $details",
                                details.contains("MATCH_SETUP_SYNC started=1 complete=1 state=4 "))
                        assertTrue("The original engine did not apply the actual server room rules: $details",
                            details.contains("ROOM_MATCH_RULES present=1 applied=1 lobbyKey=lobby " +
                                "requestedTime=$expectedMatchTime inputTime=$expectedMatchTime activeTime=$expectedMatchTime "))
                    }
                    if (loading.canTestPass && loading.ballSpeedMmPerSecond > 0) ballMotionObserved = true
                    if (details.contains("simulationWait=0 ") && details.contains("simulationTickGate=1")) simulationGateObserved = true
                    // Each scalar snapshot fits logcat's per-message limit.
                    // A single combined native report would truncate the
                    // initial/stop comparison that this test must retain.
                    details.lineSequence().forEach {
                        Log.i("PeerlinkTurnTest", "MATCH_LOADING_DETAILS_$role $it")
                    }
                    val elapsed = android.os.SystemClock.elapsedRealtime() - loadingStartedAt
                    if (details.contains("leaf=Match/Settings/MatchPreview") && previewStartedAt == 0L)
                        previewStartedAt = android.os.SystemClock.elapsedRealtime()
                    if (details.contains("previewContinueQueued=1")) continueObserved = true
                    if (previewStartedAt != 0L && !details.contains("leaf=Match/Settings/MatchPreview")) previewLeft = true
                    if (promptContinue && previewStartedAt != 0L &&
                        android.os.SystemClock.elapsedRealtime() - previewStartedAt >= 15_000L)
                        assertTrue("The bot is still relying on the preview countdown: $details", continueObserved && previewLeft)
                    if (loading.canTestPass && !kickoffObserved) {
                        kickoffObserved = true
                        Log.i("PeerlinkTurnTest", "KICKOFF_REACHED_$role elapsedMs=$elapsed")
                    }
                    if (kickoffDeadlineSeconds > 0 && elapsed >= kickoffDeadlineSeconds * 1000L)
                        assertTrue("Kickoff exceeded ${kickoffDeadlineSeconds}s: $details", kickoffObserved)
                    if (details.contains("hostStage=2")) {
                        assertTrue("Pre-match started before native user-data synchronization: $details",
                            details.contains("userDataSyncComplete=1"))
                        synchronizedBeforePrematch = true
                    }
                    if (manualPassProbe && role == "A" && !passAccepted && loading.canTestPass && playableSamples >= 3 + passDelaySeconds) {
                        assertTrue("The original engine did not enumerate its own bot controller", EngineHost.probeController())
                        Log.i("PeerlinkTurnTest", "PASS_PROBE_BEFORE_$role state=${loading.values.contentToString()}")
                        passAccepted = EngineHost.pass()
                        assertTrue("The original private-engine input queue rejected Pass", passAccepted)
                        Log.i("PeerlinkTurnTest", "PASS_PROBE_ACCEPTED_$role key=96")
                        repeat(30) { sample ->
                            Thread.sleep(100)
                            Log.i("PeerlinkTurnTest", "PASS_PROBE_AFTER_$role sample=$sample state=${EngineHost.snapshot().values.contentToString()}")
                        }
                    }
                }
                assertTrue("The native user-data task did not complete before pre-match", synchronizedBeforePrematch)
                if (promptContinue) assertTrue("No bot Continue event was observed", continueObserved)
                if (manualPassProbe) {
                    assertTrue("The original engine did not construct a playable match", playableSamples > 0)
                    if (role == "A") assertTrue("No Pass reached the original private engine", passAccepted)
                }
                if (verifyAutomaticPass) {
                    assertTrue("A loaded pitch never progressed to ball movement", ballMotionObserved)
                    assertTrue("The original simulation never released its wait gate", simulationGateObserved)
                    val inputSent = AppState.getLogs().contains("BOT_INPUT key=96 action=down nativeAccepted=true")
                    assertEquals("Only the home bot may receive automatic test inputs", role == "A", inputSent)
                    Log.i("PeerlinkTurnTest", "AUTOMATIC_PASS_VERIFIED_$role ballMotion=true originalSimulationGate=true inputsSent=$inputSent manualControllerProbe=false")
                    if (role == "A") {
                        val wire = requireNotNull(BotWireRecorder.snapshots(context)
                            .firstOrNull { it.name == "bot_transport.csv" }).readText()
                        for (point in PacketFlowTrace.Point.entries) assertTrue("Missing ferry boundary $point", wire.contains(",${point.name},"))
                        assertTrue("Capture lost payloads", wire.contains("queueOrCapDrops=0 writeErrors=0 capped=false"))
                        assertTrue("Capture snapshot did not finish flushing", wire.contains("flushCompleted=true"))
                        Log.i("PeerlinkTurnTest", "BOT_WIRE_CAPTURE_VERIFIED allBoundaries=true complete=true")
                    }
                }
                Log.i("PeerlinkTurnTest", "ORIGINAL_USER_SYNC_${role}_COMPLETED_BEFORE_PREMATCH")
            }
            if (args.getString("diagnosticPeerStop") == "true" && role == "A") {
                // B closes its actual process after the same successful hold.
                // Observe exported logs only: no driver/RPC polling to hide
                // whether the service monitor works during an HTTP wait.
                val failureDeadline = System.nanoTime() + 60_000_000_000L
                while (!AppState.getLogs().contains("FIRST_NATIVE_FAILURE") && System.nanoTime() < failureDeadline)
                    Thread.sleep(100)
                val logs = AppState.getLogs()
                assertTrue("Peer process stopped but no native failure reached the export", logs.contains("FIRST_NATIVE_FAILURE"))
                assertTrue(logs.contains("disconnectInitiator=unresolved"))
                assertTrue(logs.contains("trigger=first_native_failure"))
                assertTrue("Database signatures missing from failure export", logs.contains("DATABASE_SIGNATURES localPlayer="))
                Log.i("PeerlinkTurnTest", "ORIGINAL_CONFIGURED_TURN_A_PEER_STOP_OBSERVED")
                logs.lineSequence().filter { it.contains("[BOT-DIAG]") || it.contains("[BOT-FLOW]") }
                    .forEach { Log.i("PeerlinkTurnTest", "EXPORT_DIAGNOSTIC $it") }
            }
        } finally {
            Thread.sleep(1000)
            EngineHost.stop("configured_pair_test_finished")
            mailbox.close()
            ferry?.close()
            if (role == "A") BotWireRecorder.stop()
        }
    }
}
