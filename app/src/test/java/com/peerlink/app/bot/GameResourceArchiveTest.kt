package com.peerlink.app.bot

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

class GameResourceArchiveTest {
    private val content = "verified match file".toByteArray()
    private val fingerprint = content.inputStream().use(GameFileIntegrity::fingerprint)
    private val packs = listOf("pak", "utoc", "ucas").map {
        GameResourcePacks.Pack("pc1000_mobile_and.$it", fingerprint.bytes, fingerprint.sha256)
    }

    private fun archive(entries: List<Pair<String, ByteArray>>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip -> entries.forEach { (name, bytes) ->
            zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
        } }
        return output.toByteArray()
    }

    @Test fun importsOnlyVerifiedFilesAndReportsProgress() {
        val root = kotlin.io.path.createTempDirectory("match-archive").toFile()
        try {
            val progress = mutableListOf<Pair<Int, Int>>()
            GameResourceArchive.import(archive(packs.map { it.name to content }).inputStream(), root, packs,
                progress = { done, total -> progress.add(done to total) })
            assertEquals(listOf(1 to 3, 2 to 3, 3 to 3), progress)
            packs.forEach { assertArrayEquals(content, File(root, it.name).readBytes()) }
            GameResourceArchive.import(archive(packs.map { it.name to content }).inputStream(), root, packs)
            assertEquals(3, root.listFiles()!!.size)
        } finally { root.deleteRecursively() }
    }

    @Test fun changedOrOversizedBytesNeverReplaceExistingFile() {
        for (wrong in listOf(ByteArray(content.size), content + 1, content.copyOf(content.size - 1))) {
            val root = kotlin.io.path.createTempDirectory("bad-match-archive").toFile()
            try {
                val previous = byteArrayOf(1, 2, 3)
                val target = File(root, packs[0].name).apply { writeBytes(previous) }
                assertThrows(IllegalStateException::class.java) {
                    GameResourceArchive.import(archive(listOf(packs[0].name to wrong)).inputStream(), root, packs)
                }
                assertArrayEquals(previous, target.readBytes())
                assertEquals(listOf(target.name), root.listFiles()!!.map { it.name })
            } finally { root.deleteRecursively() }
        }
    }

    @Test fun badArchiveCannotDamageAnAlreadyVerifiedFile() {
        val root = kotlin.io.path.createTempDirectory("existing-match-archive").toFile()
        try {
            val target = File(root, packs[0].name).apply { writeBytes(content) }
            assertThrows(IllegalStateException::class.java) {
                GameResourceArchive.import(archive(listOf(packs[0].name to ByteArray(content.size))).inputStream(), root, packs)
            }
            assertArrayEquals(content, target.readBytes())
            assertEquals(listOf(target.name), root.listFiles()!!.map { it.name })
        } finally { root.deleteRecursively() }
    }

    @Test fun missingOrUnexpectedPathsAreRejected() {
        val root = kotlin.io.path.createTempDirectory("wrong-match-archive").toFile()
        try {
            for (entries in listOf(listOf(packs[0].name to content), listOf("../escape" to content))) {
                assertThrows(IllegalStateException::class.java) {
                    GameResourceArchive.import(archive(entries).inputStream(), root, packs)
                }
            }
            assertFalse(File(root.parentFile, "escape").exists())
        } finally { root.deleteRecursively() }
    }

    @Test fun duplicateEntriesAreRejected() {
        val root = kotlin.io.path.createTempDirectory("duplicate-match-archive").toFile()
        try {
            val first = packs[0].name
            val second = first.replace("pc1000", "pc1001")
            val bytes = archive(listOf(first to content, second to content))
            val from = second.toByteArray(); val to = first.toByteArray()
            for (i in 0..bytes.size - from.size) {
                if (bytes.copyOfRange(i, i + from.size).contentEquals(from))
                    System.arraycopy(to, 0, bytes, i, to.size)
            }
            assertThrows(IllegalStateException::class.java) {
                GameResourceArchive.import(bytes.inputStream(), root, packs)
            }
        } finally { root.deleteRecursively() }
    }
}
