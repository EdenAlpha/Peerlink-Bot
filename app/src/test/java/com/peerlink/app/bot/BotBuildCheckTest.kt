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
}
