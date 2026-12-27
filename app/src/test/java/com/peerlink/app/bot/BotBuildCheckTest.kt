package com.peerlink.app.bot

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BotBuildCheckTest {
    @get:Rule val work = TemporaryFolder()

    private fun archive(vararg entries: Pair<String, String>): String {
        val file = work.newFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((name, text) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
        return file.absolutePath
    }

    private val engine = "lib/arm64-v8a/libUE4.so" to "engine"
    private val data = "assets/sample.cpk" to "assets"
    private val expected = listOf(engine, data).associate { (path, bytes) ->
        path to bytes.byteInputStream().use { GameFileIntegrity.fingerprint(it) }
    }

    @Test fun acceptsDifferentSplitOrderAndSkipsUnrelatedFiles() {
        val progress = mutableListOf<Int>()
        BotBuildCheck.inspectSplits(listOf(archive(data, "other" to "ignored"), archive(engine)),
            expected, progress::add)
        assertEquals(listOf(1, 2), progress)
    }

    @Test fun rejectMissingDuplicateTruncatedAndSameLengthCorruption() {
        val complete = archive(engine, data)
        for (paths in listOf(listOf(archive(engine)), listOf(complete, archive(data)),
                listOf(archive(data, engine.first to "engin")), listOf(archive(data, engine.first to "ENGINE")))) {
            assertThrows(IllegalStateException::class.java) { BotBuildCheck.inspectSplits(paths, expected) {} }
        }
    }

    @Test fun manifestIsCompleteAndHasNoDuplicatePaths() {
        val original = File("src/main/assets/game-host/installed-11.2.1.tsv").readLines()
        val checks = BotBuildCheck.installedManifest(original)
        assertEquals(49, checks.size)
        assertEquals(47, checks.keys.count { it.endsWith(".cpk") })
        assertEquals(164_621_320L, checks.getValue(engine.first).bytes)
        for (bad in listOf(original.drop(1), original + original.first(), original + "bad")) {
            assertThrows(IllegalArgumentException::class.java) { BotBuildCheck.installedManifest(bad) }
        }
    }

    @Test fun exactBuildSupportsReadOnlyChecksAcrossBuildTypes() {
        assertTrue(BotBuildCheck.supportsFiles("11.2.1", 311020101L))
        assertTrue(BotBuildCheck.showFileCheck("11.2.1", 311020101L, false) { error("Unexpected lookup") })
        assertTrue(BotBuildCheck.showFileCheck("11.2.1", 311020101L, true) { false })
        assertFalse(BotBuildCheck.showFileCheck("11.2.1", 311020101L, true) { true })
        assertTrue(BotBuildCheck.ROOM_STATUS.contains("11.2.1"))
        assertTrue(BotBuildCheck.ROOM_STATUS.contains("guest account"))
        assertTrue(BotBuildCheck.ROOM_STATUS.contains("can’t create a room"))
        assertEquals("game-host/installed-11.2.1.tsv", BotBuildCheck.MANIFEST)
    }

    @Test fun unexpectedVersionsAreRejectedBeforeReadingFiles() {
        for ((name, code) in listOf("11.2.1" to 311020100L, "11.2.0" to 311020101L,
            "11.2.2" to 311020101L, null to 311020101L)) {
            assertFalse(BotBuildCheck.showFileCheck(name, code, true) { error("Unexpected lookup") })
            val failure = assertThrows(IllegalStateException::class.java) {
                BotBuildCheck.verify(name, code, emptyList(), { error("Unexpected file read") },
                    { error("Unexpected rescan") }) { _, _ -> error("Unexpected progress") }
            }
            assertTrue(failure.message.orEmpty().contains("requires 11.2.1 (build 311020101)"))
        }
    }

    @Test fun updateDuringScanIsReportedEvenWhenOldApkDisappears() {
        val manifest = File("src/main/assets/${BotBuildCheck.MANIFEST}").readLines()
        val failure = assertThrows(IllegalStateException::class.java) {
            BotBuildCheck.verify("11.2.1", 311020101L, listOf(File(work.root, "removed.apk").path),
                { manifest }, { false }) { _, _ -> error("Unexpected progress") }
        }
        assertTrue(failure.message.orEmpty().contains("changed during the check"))
    }

    @Test fun reportsMissingFileWithoutRevealingLocalPaths() {
        val failure = assertThrows(IllegalStateException::class.java) {
            BotBuildCheck.inspectSplits(listOf(archive(engine)), expected) {}
        }
        assertTrue(failure.message.orEmpty().contains(data.first))
        assertFalse(failure.message.orEmpty().contains(work.root.path))
    }
}
