package com.peerlink.app.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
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

    @Test fun playPeerLinkIsAPreviewWithAWayBackToWifi() {
        show()
        compose.onNodeWithText("Play PeerLink").performClick()
        compose.onNodeWithText("Coming soon").assertIsDisplayed()
        compose.onNodeWithTag("bot-create-room").assertDoesNotExist()
        compose.onNodeWithTag("bot-clear-ram").assertDoesNotExist()
        compose.onNodeWithText("Create room").assertDoesNotExist()
        screenshot("coming-soon")
        compose.onNodeWithTag("back-to-wifi").performScrollTo().performClick()
        compose.onNodeWithText("LOCAL", substring = true).assertIsDisplayed()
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
