package com.peerlink.app.bot

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Optional integration check against unmodified installation splits on the build machine.
 * Set PEERLINK_GAME_SPLITS to a directory containing the verified base and split APKs.
 * There is no game account, network access or launch of the game in this test.
 */
class InstalledGamePackageTest {
    @Test fun checkInstallationWithBothAssetPacksAndTheArm64Engine() {
        val path = System.getenv("PEERLINK_GAME_SPLITS")
        assumeTrue("No external installation supplied", !path.isNullOrBlank())
        val folder = File(checkNotNull(path))
        fun snapshot() = folder.listFiles().orEmpty().filter { it.isFile && it.extension == "apk" }
            .sortedBy { it.name }.map { Triple(it.absolutePath, it.length(), it.lastModified()) }
        val source = snapshot()
        assertTrue("Supply the base, ARM64 split and install-time asset packs", source.size >= 4)
        val manifest = File("src/main/assets", BotBuildCheck.MANIFEST)
        val visits = mutableListOf<Int>()
        val count = BotBuildCheck.verify(BotBuildCheck.VERSION, BotBuildCheck.CODE,
            source.map { it.first }, { manifest.readLines() }, { snapshot() == source }
        ) { done, total ->
            assertEquals(49, total)
            visits.add(done)
        }
        assertEquals(49, count)
        assertEquals((1..count).toList(), visits)
    }
}
