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
        assertTrue(result, result.startsWith("All 49 installed files match eFootball 11.2.1."))
        assertEquals(49, seen.count { it.startsWith("Checking installed game") })
        assertEquals(30, seen.count { it.startsWith("Checking previous import") })
        assertEquals(game, EngineBridge.installedGame(context))
        assertEquals(before, PlayRoomController.state.value)
    }
}
