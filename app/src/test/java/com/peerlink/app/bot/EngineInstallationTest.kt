package com.peerlink.app.bot

import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineInstallationTest {
    private val installed = EngineBridge.GameInstallation(
        "11.1.1", 311010101, 1000, "/data/app/old/lib/arm64",
        listOf("/data/app/old/base.apk", "/data/app/old/split_config.arm64_v8a.apk"),
    )

    @Test fun reinstalledGameUsesADifferentEngineIdentityEvenWithTheSameVersion() {
        assertNotEquals(installed, installed.copy(lastUpdateTime = 2000))
        assertNotEquals(installed, installed.copy(archivePaths = listOf("/data/app/new/base.apk")))
    }

    @Test fun updatedGameIsRecognizedBeforeItCanStageTheOldEngine() {
        assertSame(installed, EngineBridge.requireSupportedInstallation(installed))
        val updated = installed.copy(versionName = "11.2.0", versionCode = 311020001)
        assertThrows(EngineBridge.InstallationUnavailable::class.java) {
            EngineBridge.requireSupportedInstallation(updated)
        }
    }

    @Test fun patchNeedsBothTheExpectedNameAndPlayBuildCode() {
        val current = installed.copy(versionName = "11.2.1", versionCode = 311020101)
        assertSame(current, EngineBridge.requireSupportedInstallation(current, updatedLab = true))
        assertThrows(EngineBridge.InstallationUnavailable::class.java) {
            EngineBridge.requireSupportedInstallation(current)
        }
        for (candidate in listOf(current.copy(versionCode = 311020001), current.copy(versionName = "11.2.0"),
                current.copy(versionCode = 311020102), current.copy(versionName = "11.2.2"))) {
            assertThrows(EngineBridge.InstallationUnavailable::class.java) {
                EngineBridge.requireSupportedInstallation(candidate, updatedLab = true)
            }
        }
        assertThrows(IllegalArgumentException::class.java) { GateProtocol.forGameVersion(current.versionName) }
        assertNotEquals(current.versionName, GameDatabaseUpdate.updated.engineVersion)
    }

    @Test fun updatedEngineIsRestrictedToExplicitlyEnabledTestPackages() {
        for (name in listOf("com.peerlink.app.enginetest", "com.peerlink.app.preview.enginetest")) {
            assertTrue(EngineBridge.isUpdatedRoomLabPackage(true, name))
            assertFalse(EngineBridge.isUpdatedRoomLabPackage(false, name))
        }
        assertFalse(EngineBridge.isUpdatedRoomLabPackage(true, "com.peerlink.app"))
        assertFalse(EngineBridge.isUpdatedRoomLabPackage(true, "com.peerlink.app.other.enginetest"))
    }
}
