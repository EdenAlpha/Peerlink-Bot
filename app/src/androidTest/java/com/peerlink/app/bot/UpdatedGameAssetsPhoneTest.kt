package com.peerlink.app.bot

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Verifies the installed 11.2.1 assets in an isolated PeerLink test installation. */
@RunWith(AndroidJUnit4::class)
class UpdatedGameAssetsPhoneTest {
    @Test(timeout = 600_000)
    fun stagesUpdatedAssetsAndKeepsUnsupportedEngineClosed() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val installed = checkNotNull(EngineBridge.installedGame(context))
        assertEquals(GameDatabaseSchema.CURRENT_VERSION, installed.versionName)
        assertEquals(311020101L, installed.versionCode)

        val lines = mutableListOf<String>()
        val files = GameAssets.prepare(
            context,
            status = {},
            audit = { line -> lines.add(line); Log.i("PeerlinkUpdatedGameTest", line) },
            allowMissingMatchResources = true,
            engineVersion = GameDatabaseSchema.CURRENT_VERSION,
        )
        assertEquals(GameDatabaseSchema.CURRENT_VERSION, files.engineVersion)
        assertTrue(files.useMissingMatchResourceFallback)
        assertNull(files.savedDatabasePack)
        assertEquals(47, files.database.listFiles { file -> file.name.endsWith(".decoded") }?.size)
        for ((table, count) in mapOf("CompetitionUnit" to 82, "Country" to 219, "Team" to 984)) {
            val bytes = files.database.resolve("$table.decoded").length()
            assertEquals(count, GameDatabaseSchema.validate(
                "$table.bin", Math.toIntExact(bytes), GameDatabaseSchema.CURRENT_VERSION))
        }
        assertTrue(lines.any { it.contains("SUMMARY result=PASS") && it.contains("databaseTables=47") })
        assertThrows(EngineBridge.InstallationUnavailable::class.java) {
            EngineBridge.requireSupportedInstallation(installed)
        }
        if (EngineBridge.updatedRoomLab(context)) {
            assertEquals(installed, EngineBridge.requireSupportedInstallation(context))
            assertThrows(EngineBridge.InstallationUnavailable::class.java) {
                BotRoomService.requireRoomBuild(context)
            }
        }
        Log.i("PeerlinkUpdatedGameTest", "UPDATED_ASSETS_AND_ENGINE_GUARD_PASSED")
    }
}
