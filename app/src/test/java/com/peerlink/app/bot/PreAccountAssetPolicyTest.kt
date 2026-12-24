package com.peerlink.app.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PreAccountAssetPolicyTest {
    @Test fun startupProbeUsesTheNormalHeadlessEngineArguments() {
        val project = File("/probe/project/PesMobile")
        val ordinary = GameAssets.startupCommand(project, false)
        assertTrue(ordinary.contains("-nosound -unattended -NoSplash"))
        assertTrue(ordinary.contains("-ResX=320 -ResY=180 -ProjectDir=${project.absolutePath}/"))
        assertFalse(ordinary.contains("-norenderthread"))
        assertTrue(GameAssets.startupCommand(project, true).startsWith("-norenderthread -norhithread "))
    }

    @Test fun absentCorePacksAreAllowedOnlyForTheHeadlessIsolatedHostProbe() {
        for (hostOnly in listOf(false, true)) for (lab in listOf(false, true)) for (headless in listOf(false, true)) {
            assertEquals(hostOnly && lab && headless, GameAssets.mayProbeWithoutCorePacks(hostOnly, lab, headless))
        }
        assertFalse(GameAssets.mayProbeWithoutCorePacks(false, true, true))
    }

    @Test fun missingMatchFilesAreAllowedOnlyForTheHeadlessIsolatedHostProbe() {
        for (hostOnly in listOf(false, true)) {
            for (lab in listOf(false, true)) {
                for (headless in listOf(false, true)) {
                    val audit = mutableListOf<String>()
                    val allowed = hostOnly && lab && headless
                    if (allowed) {
                        GameAssets.enforceCurrentLabMatchResources(30, hostOnly, lab, headless, audit::add)
                        assertTrue(audit.single().contains("missingMatchFiles=30 matchReady=false"))
                    } else {
                        val error = assertThrows(IllegalStateException::class.java) {
                            GameAssets.enforceCurrentLabMatchResources(30, hostOnly, lab, headless, audit::add)
                        }
                        assertTrue(error.message.orEmpty().contains("30 verified eFootball match files"))
                        assertTrue(audit.isEmpty())
                    }
                }
            }
        }
    }

    @Test fun aCompleteMatchResourceSetNeedsNoExceptionOrProbeOverride() {
        val audit = mutableListOf<String>()
        GameAssets.enforceCurrentLabMatchResources(0, false, false, false, audit::add)
        assertEquals(emptyList<String>(), audit)
        assertThrows(IllegalArgumentException::class.java) {
            GameAssets.enforceCurrentLabMatchResources(-1, true, true, true, audit::add)
        }
    }
}
