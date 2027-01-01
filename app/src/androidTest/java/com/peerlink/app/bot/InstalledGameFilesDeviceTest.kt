package com.peerlink.app.bot

import androidx.test.platform.app.InstrumentationRegistry
import com.peerlink.app.play.PlayRoomController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Checks the APKs visible to the actual application UID, including both asset
 * packs. Run explicitly on a device with the game installed. No game launch.
 */
class InstalledGameFilesDeviceTest {
    @Test fun roomPreflightChecksTheRealPackageBeforeAccessingAGuest() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val installed = EngineBridge.installedGame(context)
        assumeTrue("Requires the 11.2.1 engine test", EngineBridge.updatedRoomLab(context) &&
            installed?.versionName == BotBuildCheck.VERSION)
        val game = checkNotNull(installed)
        val before = PlayRoomController.state.value
        assertEquals(311020101L, game.versionCode)
        assertEquals("6.2.1", BotLoginConfiguration.release(game.versionName, game.versionCode)?.patch)
        val error = try {
            BotRoomService.requireRoomBuild(context)
            null
        } catch (expected: EngineBridge.InstallationUnavailable) {
            expected.message
        }
        assertEquals(BotBuildCheck.ROOM_STATUS, error)
        assertEquals(before, PlayRoomController.state.value)
    }

    @Test fun appCanVerifyTheInstalledGameWithoutStartingARoom() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val installed = EngineBridge.installedGame(context)
        assumeTrue("Requires eFootball 11.2.1", installed?.versionName == BotBuildCheck.VERSION)
        val game = checkNotNull(installed)
        assertEquals(BotBuildCheck.VERSION, game.versionName)
        assertEquals(BotBuildCheck.CODE, game.versionCode)
        val before = PlayRoomController.state.value
        val seen = mutableListOf<String>()
        val result = BotLocalFiles.check(context) { seen.add(it) }
        assertTrue(result.summary, result.summary.startsWith("All 49 installed files match eFootball 11.2.1."))
        assertTrue(result.report.contains("Installed files verified\t49"))
        assertEquals(30, result.report.lineSequence().count { it.startsWith("pc") })
        assertTrue(result.report.contains("Comparison baseline\t11.2.0"))
        assertTrue(result.report.contains("Published game patch\t6.2.1"))
        assertTrue(result.report.contains("Android packages\t${game.archivePaths.size}"))
        assertTrue(result.report.contains("Sign-in attempted by file check\tfalse"))
        assertTrue(!result.report.contains("/data/") && !result.report.contains("jp.konami.pesam"))
        assertEquals(49, seen.count { it.startsWith("Checking installed game") })
        assertEquals(30, seen.count { it.startsWith("Checking previous import") })
        assertEquals(game, EngineBridge.installedGame(context))
        assertEquals(before, PlayRoomController.state.value)
    }
}
