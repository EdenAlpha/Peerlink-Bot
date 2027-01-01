package com.peerlink.app.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import com.peerlink.app.core.AppState
import com.peerlink.app.core.PeerInfo
import com.peerlink.app.core.PeerSessionPhase
import com.peerlink.app.godmode.GodModeManager
import com.peerlink.app.bot.BotPacketCounts
import com.peerlink.app.bot.RoomSessionConnection
import com.peerlink.app.play.RoomState
import com.peerlink.app.play.BotRoomBackend
import com.peerlink.app.play.PlayRoomController
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.io.File

/** Real Compose rendering and interaction with a local, service-free fixture. */
class PeerLinkUiTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun show(active: Boolean = false, largeText: Boolean = false, searching: Boolean = false, connect: () -> Unit = {}, disconnect: () -> Unit = {}, prime: () -> Unit = {}) {
        GodModeManager.init(context)
        context.getSharedPreferences("peerlink_prefs", Context.MODE_PRIVATE).edit().putString("username", "Emmanuel").commit()
        AppState.isRunning.set(active)
        AppState.sessionPhase.set(if (active) PeerSessionPhase.ACTIVE else PeerSessionPhase.IDLE)
        AppState.sessionError.set(null)
        AppState.connectedPeerName = if (active) "Alex" else ""
        AppState.sessionStartedElapsedMs.set(if (active) android.os.SystemClock.elapsedRealtime() else 0)
        compose.setContent {
            val current = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(current.density, if (largeText) 1.5f else 1f)) {
                PeerLinkTheme {
                    PeerLinkScreen(context, if (searching) emptyList() else listOf(PeerInfo("Alex", "192.0.2.2")),
                        if (searching) DiscoveryUiState(phase = DiscoveryPhase.SCANNING) else
                        DiscoveryUiState(phase = DiscoveryPhase.PEERS_FOUND, message = "One player nearby", peerCount = 1),
                        PeerLinkActions(saveName = {}, connectToPeer = { connect() }, disconnect = disconnect,
                            onSetupPrimeMode = prime))
                }
            }
        }
    }

    private fun screenshot(name: String) {
        val dir = File(context.getExternalFilesDir(null), "ui-checks").apply { mkdirs() }
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val preview = Bitmap.createScaledBitmap(bitmap, 540, (bitmap.height * 540f / bitmap.width).toInt(), true)
        File(dir, "$name-preview.jpg").outputStream().use { preview.compress(Bitmap.CompressFormat.JPEG, 80, it) }
    }

    @After fun reset() {
        AppState.isRunning.set(false)
        AppState.sessionPhase.set(PeerSessionPhase.IDLE)
        AppState.connectedPeerName = ""
        AppState.sessionStartedElapsedMs.set(0)
    }

    @Test fun searchProvidesNetworkInstructionsAndPrimeShortcut() {
        var opened = 0
        show(searching = true, prime = { opened++ })
        compose.onNodeWithText("Looking for players…").assertIsDisplayed()
        compose.onNodeWithText("same Wi-Fi or hotspot", substring = true).assertIsDisplayed()
        screenshot("search")
        compose.onNodeWithText("Prime Mode").performClick()
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test fun accessControlsShowRemainingTimeAndAcceptInput() {
        var submitted = ""
        val input = mutableStateOf("")
        compose.setContent {
            PeerLinkTheme {
                AccessScreen("6B48EA", "4:30", input.value, false, { input.value = it }, { submitted = input.value })
            }
        }
        compose.onNodeWithText("4:30").assertIsDisplayed()
        screenshot("access")
        compose.onNode(hasSetTextAction()).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetText) {
            it(androidx.compose.ui.text.AnnotatedString("example"))
        }
        compose.onNodeWithText("Unlock").performClick()
        compose.runOnIdle { assertEquals("example", submitted) }
    }

    @Test fun profileCanStillBeEdited() {
        show()
        compose.onNodeWithContentDescription("Edit player name").performClick()
        compose.onNode(hasSetTextAction()).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetText) {
            it(androidx.compose.ui.text.AnnotatedString("Keeper"))
        }
        screenshot("edit-name")
        compose.onNodeWithText("Save").performClick()
        compose.onNodeWithText("Keeper").assertIsDisplayed()
    }

    @Test fun nearbyPlayerCanBeSelected() {
        var selected = 0
        show(connect = { selected++ })
        compose.onNodeWithText("LOCAL", substring = true).assertIsDisplayed()
        screenshot("home")
        compose.onNodeWithTag("home-list").performScrollToNode(hasText("Clear RAM"))
        compose.onNodeWithText("Clear RAM").assertIsDisplayed()
        compose.onNodeWithTag("home-list").performScrollToNode(hasText("Alex"))
        compose.onNodeWithText("Alex").performClick()
        compose.runOnIdle { assertEquals(1, selected) }
        compose.onNodeWithText("Activity", useUnmergedTree = true).performClick()
        compose.onNodeWithText("Your activity").assertIsDisplayed()
        screenshot("activity")
    }

    @Test fun connectionActionsRequireConfirmationToDisconnect() {
        var disconnected = 0
        show(active = true, disconnect = { disconnected++ })
        compose.onNodeWithText("Open eFootball").performScrollTo().assertIsDisplayed()
        screenshot("connected")
        compose.onNodeWithText("Clear RAM").assertDoesNotExist()
        compose.onNodeWithTag("home-list").performScrollToNode(hasText("Disconnect"))
        compose.onNodeWithText("Disconnect").performClick()
        compose.onNodeWithText("End this connection?").assertIsDisplayed()
        compose.onNodeWithText("Keep playing").performClick()
        compose.runOnIdle { assertEquals(0, disconnected) }
    }

    @Test fun largeTextKeepsPlayerAndSettingsReachable() {
        show(largeText = true)
        screenshot("large-text")
        compose.onNodeWithTag("home-list").performScrollToNode(hasText("Alex"))
        compose.onNodeWithText("Alex").assertIsDisplayed()
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.onNodeWithTag("settings-screen").assertIsDisplayed()
        compose.onNodeWithTag("settings-prime").assertIsDisplayed()
        screenshot("settings-large-text")
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithTag("home-list").assertIsDisplayed()
    }

    @Test fun wifiSettingsKeepDetailedCaptureOptional() {
        val prefs = context.getSharedPreferences("peerlink_prefs", Context.MODE_PRIVATE)
        val key = com.peerlink.app.godmode.WifiMatchSupport.CAPTURE
        val previous = prefs.all[key] as? Boolean
        try {
            prefs.edit().remove(key).commit()
            assertEquals(false, com.peerlink.app.godmode.WifiMatchSupport.recordPackets(context))
            show()
            compose.onNodeWithContentDescription("Settings").performClick()
            compose.onNodeWithTag("settings-list").performScrollToNode(hasText("Wi-Fi background protection"))
            compose.onNodeWithText("Wi-Fi background protection").assertIsDisplayed()
            compose.onNodeWithTag("settings-list").performScrollToNode(hasText("Detailed packet recording"))
            compose.onNodeWithText("Detailed packet recording").assertIsDisplayed()
            screenshot("wifi-settings")
            compose.onNodeWithText("Detailed packet recording").assertIsOff().performClick()
            compose.onNodeWithText("Detailed packet recording").assertIsOn()
            assertTrue(com.peerlink.app.godmode.WifiMatchSupport.recordPackets(context))
            compose.onNodeWithText("Detailed packet recording").performClick()
            assertEquals(false, com.peerlink.app.godmode.WifiMatchSupport.recordPackets(context))
        } finally {
            prefs.edit().apply { if (previous == null) remove(key) else putBoolean(key, previous) }.commit()
        }
    }

    @Test fun botTabChecksTheInstalledGameBeforeOfferingRoomControls() {
        show()
        compose.onNodeWithText("Play PeerLink", useUnmergedTree = true).performClick()
        compose.onNodeWithTag("bot-match-page").assertIsDisplayed()
        compose.waitUntil(15_000) { BotDataSelection.state.value.busy == null }
        val data = BotDataSelection.state.value
        if (data.localOnly || data.unavailable != null) {
            compose.onNodeWithTag("bot-compatibility").assertIsDisplayed()
            compose.onNodeWithTag("bot-create-room").assertDoesNotExist()
            compose.onNodeWithTag("bot-clear-ram").assertDoesNotExist()
            compose.onNodeWithTag("bot-room-code").assertDoesNotExist()
            if (data.localOnly) compose.onNodeWithTag("bot-check-install").performScrollTo().assertIsDisplayed()
            else compose.onNodeWithText(checkNotNull(data.unavailable)).assertIsDisplayed()
        } else {
            compose.onNodeWithTag("bot-create-room").performScrollTo().assertIsDisplayed()
            if (data.canCreateRoom) compose.onNodeWithTag("bot-create-room").assertIsEnabled()
            else compose.onNodeWithTag("bot-create-room").assertIsNotEnabled()
        }
        screenshot("bot-game-status")
    }

    @Test fun botPageShowsBothRoomActionsWithoutOpeningAMenu() {
        compose.setContent {
            PeerLinkTheme {
                PlayPeerLinkContent(context, RoomState.Idle, primeReady = false, primeActive = false,
                    botSession = false, traffic = BotPacketCounts(), onExportLogs = {})
            }
        }
        compose.onNodeWithTag("bot-create-room").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("bot-clear-ram").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("Create room").assertCountEquals(1)
        screenshot("bot-match")
    }

    @Test fun localCheckDoesNotOfferAnUnverifiedRoomOrRamCleanup() {
        compose.setContent {
            PeerLinkTheme {
                PlayPeerLinkContent(context, RoomState.Idle, primeReady = true, primeActive = true,
                    botSession = false, traffic = BotPacketCounts(), onExportLogs = {},
                    data = BotDataState(localOnly = true))
            }
        }
        compose.onNodeWithTag("bot-check-install").assertIsDisplayed()
        compose.onNodeWithText(com.peerlink.app.bot.BotBuildCheck.ROOM_STATUS).assertIsDisplayed()
        compose.onNodeWithTag("bot-create-room").assertDoesNotExist()
        compose.onNodeWithTag("bot-clear-ram").assertDoesNotExist()
        compose.onNodeWithTag("bot-room-code").assertDoesNotExist()
        screenshot("bot-1121-compatibility")
    }

    @Test fun controlChecksExerciseBothSidesWithoutGuestOrRoomAccess() {
        org.junit.Assume.assumeTrue(com.peerlink.app.BuildConfig.UPDATED_ENGINE_ROOM_LAB)
        val before = PlayRoomController.state.value
        compose.setContent {
            PeerLinkTheme {
                PlayPeerLinkContent(context, RoomState.Idle, primeReady = false, primeActive = false,
                    botSession = false, traffic = BotPacketCounts(), onExportLogs = {},
                    data = BotDataState(localOnly = true),
                    onCreateRoom = { error("Offline checks must never request a room") })
            }
        }
        compose.onNodeWithTag("bot-control-result").assertDoesNotExist()
        compose.onNodeWithTag("bot-test-controls").performScrollTo().performClick()
        compose.onNodeWithTag("bot-control-result").performScrollTo().assertTextEquals("4 of 4 offline checks passed")
        compose.onNodeWithText("Stalled frames and free kicks").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("bot-room-code").assertDoesNotExist()
        assertEquals(before, PlayRoomController.state.value)
        screenshot("bot-offline-control-checks")
    }

    @Test fun fileReportShowsOnlyAfterTheInstalledGameScanAndDoesNotStartARoom() {
        val app = com.peerlink.app.bot.EngineBridge.installedGame(context)
        org.junit.Assume.assumeTrue("Requires eFootball 11.2.1",
            app != null && com.peerlink.app.bot.BotBuildCheck.supportsFiles(app.versionName, app.versionCode))
        val before = PlayRoomController.state.value
        show()
        compose.onNodeWithText("Play PeerLink", useUnmergedTree = true).performClick()
        compose.waitUntil(30_000) { BotDataSelection.state.value.localOnly && BotDataSelection.state.value.busy == null }
        compose.onNodeWithTag("bot-check-install").performScrollTo().performClick()
        compose.waitUntil(420_000) {
            val data = BotDataSelection.state.value
            data.busy == null && (data.fileReport != null || data.error != null)
        }
        val result = BotDataSelection.state.value
        assertTrue(result.error ?: "No file report", result.fileReport != null)
        assertTrue(result.localResult.orEmpty().contains("49 installed files"))
        assertTrue(result.localResult.orEmpty().contains("previous import"))
        assertEquals(30, result.fileReport.orEmpty().lineSequence().count { it.startsWith("pc") })
        compose.onNodeWithTag("bot-copy-file-report").performScrollTo().assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("bot-create-room").assertDoesNotExist()
        compose.onNodeWithTag("bot-room-code").assertDoesNotExist()
        assertEquals(before, PlayRoomController.state.value)
        screenshot("bot-1121-file-report")
    }

    @Test fun roomButtonsRequestTheRightModeAndRespectDataVerification() {
        val primeActive = androidx.compose.runtime.mutableStateOf(false)
        val data = androidx.compose.runtime.mutableStateOf(BotDataState())
        val pack = com.peerlink.app.bot.GameDatabaseUpdate.current
        val requested = mutableListOf<Boolean>()
        compose.setContent {
            PeerLinkTheme {
                PlayPeerLinkContent(context, RoomState.Idle, primeReady = primeActive.value,
                    primeActive = primeActive.value, botSession = false, traffic = BotPacketCounts(),
                    onExportLogs = {}, data = data.value, onCreateRoom = { requested.add(it) })
            }
        }
        val create = compose.onNodeWithTag("bot-create-room")
        val clear = compose.onNodeWithTag("bot-clear-ram")
        create.assertIsDisplayed().performClick()
        clear.assertIsDisplayed().assertTextEquals("Clear RAM and create room").performClick()
        compose.runOnIdle { primeActive.value = true }
        clear.assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(listOf(false, true, true), requested)
            data.value = BotDataState(busy = "Checking saved data…")
        }
        create.assertIsNotEnabled()
        clear.assertIsNotEnabled()
        compose.runOnIdle { data.value = BotDataState(invalid = true) }
        create.assertIsNotEnabled()
        clear.assertIsNotEnabled()
        compose.runOnIdle { data.value = BotDataState(pack = pack) }
        create.assertIsEnabled()
        clear.assertIsEnabled()
        compose.onNodeWithTag("bot-match-page").performScrollToNode(hasText("Saved update · ${pack.date}"))
        compose.onNodeWithTag("bot-match-page").performScrollToNode(hasText("Replace saved update"))
        compose.onNodeWithText("Replace saved update").assertIsDisplayed()
    }

    @Test fun recordedRoomRetryPreservesRecordingAndOffersOrdinaryRoom() {
        val requested = mutableListOf<Boolean>()
        compose.setContent {
            PeerLinkTheme {
                PlayPeerLinkContent(context, RoomState.Failed("Prime did not respond.", clearRamOnRetry = true),
                    primeReady = true, primeActive = false, botSession = false, traffic = BotPacketCounts(),
                    onExportLogs = {}, onCreateRoom = { requested.add(it) })
            }
        }
        compose.onNodeWithText("Retry RAM cleanup and create room").performClick()
        compose.onNodeWithText("Create room without cleanup").performClick()
        compose.runOnIdle { assertEquals(listOf(true, false), requested) }
    }

    @Test fun settingsOpensPrimeSetupAndKeepsCrashLogsReachable() {
        var openedPrime = 0
        show(prime = { openedPrime++ })
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.onNodeWithTag("settings-prime").performClick()
        compose.runOnIdle { assertEquals(1, openedPrime) }
        screenshot("settings")
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText("Crash logs & advanced"))
        compose.onNodeWithText("Crash logs & advanced").performClick()
        compose.onNodeWithText("Crash Logs").performScrollTo().assertIsDisplayed()
    }

    @Test fun readyBotRoomShowsCodeAndSeparateGameTraffic() {
        compose.setContent {
            PeerLinkTheme {
                Surface(Modifier.fillMaxSize(), color = PL.bg) {
                PlayPeerLinkContent(context, RoomState.Ready("123456789", "your game joined -- the bot is firing its half",
                    diagnosticsNote = "Android returned no verified live memory samples for the bot."), primeReady = false, primeActive = false,
                    botSession = true, traffic = BotPacketCounts(2765, 2774, android.os.SystemClock.elapsedRealtime()),
                    onExportLogs = {})
                }
            }
        }
        compose.onNodeWithTag("bot-room-code").assertTextEquals("123456789")
        compose.onNodeWithText("Your game joined. The bot is getting ready.").assertIsDisplayed()
        compose.onNodeWithText("Android returned no verified live memory samples for the bot.").assertIsDisplayed()
        compose.onNodeWithTag("bot-open-game").assertIsDisplayed()
        screenshot("bot-room-ready")
        compose.onNodeWithTag("bot-match-page").performScrollToNode(hasTestTag("bot-traffic-card"))
        compose.onNodeWithText("From your game").assertIsDisplayed()
        compose.onNodeWithText("Sent to your game").assertIsDisplayed()
        compose.onNodeWithText(java.text.NumberFormat.getIntegerInstance().format(2765)).assertIsDisplayed()
        compose.onNodeWithText(java.text.NumberFormat.getIntegerInstance().format(2774)).assertIsDisplayed()
        screenshot("bot-traffic")
    }

    @Test fun blockedBotRoomOffersANewRoomInsteadOfSendingThePlayerBackToTheOldCode() {
        var replaced: String? = null
        val reason = "eFootball is still holding this room for the previous match."
        compose.setContent {
            PeerLinkTheme {
                Surface(Modifier.fillMaxSize(), color = PL.bg) {
                    PlayPeerLinkContent(context, RoomState.Ready("123456789", recoveryReason = reason),
                        false, false, true, BotPacketCounts(), onExportLogs = {},
                        onReplaceRoom = { replaced = it })
                }
            }
        }
        compose.onNodeWithText(reason).assertIsDisplayed()
        compose.onNodeWithTag("bot-open-game").assertDoesNotExist()
        compose.onNodeWithTag("bot-replace-room").assertTextEquals("Create a new room").performClick()
        compose.runOnIdle { assertEquals("123456789", replaced) }
    }

    @Test fun connectionRepliesShowDistinctReasonsAfterReady() {
        val ready = RoomState.Ready("12345678")
        val room = mutableStateOf(ready)
        var replaced: String? = null
        compose.setContent {
            PeerLinkTheme {
                Surface(Modifier.fillMaxSize(), color = PL.bg) {
                    PlayPeerLinkContent(context, room.value, false, false, true, BotPacketCounts(),
                        onExportLogs = {}, onReplaceRoom = { replaced = it })
                }
            }
        }

        val incomplete = mapOf("result" to "NOERR")
        val direct = incomplete + ("game_sycom" to "P2P")
        val peer = mapOf("user_id" to 2L)
        var reads = 0
        fun decision(first: Map<*, *>, next: Map<*, *>) = RoomSessionConnection.await(
            first, null, { true }, { reads++; next }, { peer }, {}, {}, {},
        )

        assertTrue(decision(incomplete, direct) is RoomSessionConnection.Direct)
        assertEquals(1, reads)
        compose.onNodeWithTag("bot-replace-room").assertDoesNotExist()

        val unknown = decision(incomplete, incomplete) as RoomSessionConnection.Unavailable
        assertEquals(3, reads)
        compose.runOnIdle { room.value = ready.copy(recoveryReason = unknown.message, offerPhoneNetwork = unknown.relayAssigned) }
        compose.onNodeWithText("hasn't confirmed", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("bot-replace-room").assertTextEquals("Create a new room")

        val assigned = incomplete + mapOf("game_sycom" to "SC",
            "gamerelay" to mapOf("ip_addr" to "192.0.2.7", "port" to 5000))
        val relay = decision(assigned, incomplete) as RoomSessionConnection.Unavailable
        assertEquals(3, reads)
        compose.runOnIdle { room.value = ready.copy(recoveryReason = relay.message, offerPhoneNetwork = relay.relayAssigned) }
        compose.onNodeWithText("assigned a relay", substring = true).assertIsDisplayed()
        compose.onNodeWithText("hasn't confirmed", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("bot-open-game").assertDoesNotExist()
        compose.onNodeWithTag("bot-replace-room").assertTextEquals("Retry with phone network").performClick()
        compose.runOnIdle { assertEquals(ready.number, replaced) }
    }

    @Test fun failedBotRoomOffersDiagnostics() {
        var exported = 0
        compose.setContent {
            PeerLinkTheme {
                Surface(Modifier.fillMaxSize(), color = PL.bg) {
                PlayPeerLinkContent(context, RoomState.Failed("The room could not be reached."), false, false,
                    false, BotPacketCounts(), onExportLogs = { exported++ })
                }
            }
        }
        compose.onNodeWithText("Couldn't open the room").assertIsDisplayed()
        compose.onNodeWithText("Export diagnostics").performClick()
        compose.runOnIdle { assertEquals(1, exported) }
        screenshot("bot-error")
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun startupFailureLeavesPreparationAndShowsRetry() {
        val previous = PlayRoomController.backend
        val failingBackend = object : BotRoomBackend {
            override suspend fun createRoom(ctx: Context, allowResourceDownload: Boolean, verifyEngine: ((Int) -> Unit)?,
                                            onMatchStarting: (() -> Unit)?, phoneNetwork: Boolean): String {
                error("The graphics-free bot could not start.")
            }
        }
        try {
            // Use the failing service in isolation. An emulator without the game
            // cannot legitimately enable a production room request.
            PlayRoomController.attach(failingBackend, context)
            compose.setContent {
                PeerLinkTheme {
                    PlayPeerLinkContent(context, PlayRoomController.state.collectAsState().value,
                        primeReady = false, primeActive = false, botSession = false,
                        traffic = BotPacketCounts(), onExportLogs = {})
                }
            }
            compose.waitUntilAtLeastOneExists(hasTestTag("bot-create-room") and isEnabled(), 5000)
            compose.onNodeWithTag("bot-create-room").performScrollTo().performClick()
            compose.waitUntil(5000) { PlayRoomController.state.value is RoomState.Failed }
            compose.onNodeWithText("Couldn't open the room").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("The graphics-free bot could not start.").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Try again").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Export diagnostics").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Setting things up").assertDoesNotExist()
            screenshot("bot-startup-failure")
        } finally {
            PlayRoomController.backend = previous
            // No service was started by this deliberately failing backend.
            PlayRoomController.endSession()
            compose.waitUntil(5000) { PlayRoomController.state.value is RoomState.Idle }
        }
    }

    @Test fun primeSetupShowsPairingActions() {
        GodModeManager.init(context)
        compose.setContent { PeerLinkTheme { PrimeSetupScreen(context, onBack = {}, onStartPairing = {}) } }
        compose.onNodeWithTag("prime-setup-screen").assertIsDisplayed()
        compose.onNodeWithText("Prime Mode").assertIsDisplayed()
        screenshot("prime-setup")
    }

    @Test fun primeMemoryOffersBothActionsAndKeepsLatestReadingsVisible() {
        GodModeManager.init(context)
        // Robolectric can recreate the test application while Prime's process singleton remains alive.
        val owner = GodModeManager::class.java.getDeclaredField("appContext").apply { isAccessible = true }
            .get(GodModeManager) as Context
        // Only the disconnected, disposable lab needs a fresh local keypair.
        // No actual pairing, certificate exchange, or privileged command.
        if (InstrumentationRegistry.getArguments().getString("freshPhoneLab") == "true") {
            check(owner.packageName == "com.peerlink.app.preview.enginetest")
            com.peerlink.app.godmode.AdbKeyManager.getPublicKey(owner)
        }
        val prefs = owner.getSharedPreferences("godmode_prefs", Context.MODE_PRIVATE)
        val original = prefs.all
        val paired = "paired_trust_confirmed"
        val reading = "prime_last_ram_report"
        val reclaim = "prime_last_system_reclaim"
        try {
            prefs.edit().putBoolean(paired, true).putString(reading, "Available  1137 of 3744 MiB")
                .putString(reclaim, "After 10 seconds  1400 MiB (+40 MiB)").commit()
            GodModeManager.refreshSetupState(checkServer = false)
            assertTrue(GodModeManager.setupSnapshot.value.pairedTrusted)
            compose.setContent { PeerLinkTheme { PrimeSetupScreen(context, onBack = {}, onStartPairing = {}) } }
            compose.onNodeWithText("Advanced controls").performScrollTo().performClick()
            compose.onNodeWithTag("prime-ram-report").performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("prime-system-reclaim").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Available  1137 of 3744 MiB").assertExists()
            compose.onNodeWithText("After 10 seconds  1400 MiB (+40 MiB)").assertExists()
        } finally {
            prefs.edit().apply {
                if (paired in original) putBoolean(paired, original[paired] as Boolean) else remove(paired)
                putString(reading, original[reading] as? String)
                putString(reclaim, original[reclaim] as? String)
            }.commit()
            GodModeManager.refreshSetupState(checkServer = false)
        }
    }

    @Test fun launcherIconRendersAsAnAndroidDrawable() {
        val icon = requireNotNull(context.getDrawable(com.peerlink.app.R.mipmap.ic_launcher))
        val bitmap = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        icon.setBounds(0, 0, bitmap.width, bitmap.height)
        icon.draw(android.graphics.Canvas(bitmap))
        assertTrue(android.graphics.Color.alpha(bitmap.getPixel(128, 128)) > 0)
        val dir = File(context.getExternalFilesDir(null), "ui-checks").apply { mkdirs() }
        File(dir, "launcher-icon.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
