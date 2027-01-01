package com.peerlink.app.bot

import org.junit.Assert.*
import org.junit.Test

/** Exercise the same selection used before room creation, with no HTTP or identities. */
class BotLoginConfigurationTest {
    private val current = EngineBridge.GameInstallation(
        "11.2.1", 311020101L, 10, null, (1..8).map { "package-$it.apk" }
    )
    private val previous = current.copy(versionName = "11.2.0", versionCode = 311020001)

    @Test fun playInstallationAndOfflineInstallationResolveTheSameRelease() {
        for (game in listOf(current, current.copy(archivePaths = current.archivePaths.take(6)))) {
            val release = BotLoginConfiguration.release(game.versionName, game.versionCode)
            assertEquals(BotLoginConfiguration.Release("11.2.1", 311020101L, "6.2.1"), release)
            assertTrue(BotBuildCheck.supportsFiles(game.versionName, game.versionCode))
        }
    }

    @Test fun previousLoginDoesNotBecomeCompatibleByChangingThePatchLabel() {
        val old = checkNotNull(BotLoginConfiguration.protocolFor(previous))
        val target = checkNotNull(BotLoginConfiguration.release(current.versionName, current.versionCode))
        assertEquals("6.2.0", old.clientVersion)
        assertNotEquals(old.clientVersion, target.patch)
        assertNotEquals(old.build, target.androidVersion)
        assertNull(BotLoginConfiguration.protocolFor(current))
        assertNull(BotLoginConfiguration.protocolFor(previous.copy(versionName = current.versionName)))
        assertNull(BotLoginConfiguration.protocolFor(previous.copy(versionCode = current.versionCode)))
    }

    @Test fun currentReleasePassesEngineSelectionButStopsBeforeAccountAccess() {
        assertSame(current, EngineBridge.requireSupportedInstallation(current, updatedLab = true))
        val error = assertThrows(EngineBridge.InstallationUnavailable::class.java) {
            BotLoginConfiguration.requireForRoom(current, lab = true)
        }
        assertEquals(BotBuildCheck.ROOM_STATUS, error.message)
        assertTrue(error.message.orEmpty().contains("6.2.1"))
    }

    @Test fun anUnsupportedInstallationIsDistinctFromAMissingLogin() {
        for (game in listOf(null, current.copy(versionCode = 311020001),
            current.copy(versionName = "11.2.2"), previous, current.copy(versionName = null))) {
            val error = assertThrows(EngineBridge.InstallationUnavailable::class.java) {
                BotLoginConfiguration.requireForRoom(game, lab = true)
            }
            assertNotEquals(BotBuildCheck.ROOM_STATUS, error.message)
        }
    }

    @Test fun aValidLegacySelectionRetainsBothTheInstallationAndTheExistingLogin() {
        val legacy = current.copy(versionName = "11.1.1", versionCode = 311010101)
        val binding = BotLoginConfiguration.requireForRoom(legacy, lab = false)
        assertSame(legacy, binding.installation)
        assertEquals(GateProtocol.LEGACY, binding.protocol)
        assertNull(BotLoginConfiguration.release("11.2.1", 311020102L))
        assertNull(BotLoginConfiguration.release("11.2.0", 311020101L))
    }
}
