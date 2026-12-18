package com.peerlink.app.bot

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class GameResourcePacksTest {
    private val contents = "verified original resource".toByteArray()
    private val fingerprint = contents.inputStream().use(GameFileIntegrity::fingerprint)
    private val packs = listOf("pak", "utoc", "ucas").map {
        GameResourcePacks.Pack("pc1000_mobile_and.$it", fingerprint.bytes, fingerprint.sha256)
    }

    @Test fun missingAndSameSizeDamagedPacksAreReplacedButValidPacksAreReused() {
        val root = kotlin.io.path.createTempDirectory("resource-integrity").toFile()
        try {
            File(root, packs[0].name).writeBytes(contents)
            File(root, packs[1].name).writeBytes(ByteArray(contents.size))
            val downloaded = mutableListOf<String>()
            GameResourcePacks.ensure(root, packs, {}, { _, _ -> }) {
                downloaded.add(it.name); contents.inputStream()
            }
            assertEquals(listOf(packs[1].name, packs[2].name), downloaded)
            for (pack in packs) assertArrayEquals(contents, File(root, pack.name).readBytes())
            GameResourcePacks.ensure(root, packs, {}, { _, _ -> }) { error("Verified pack downloaded twice") }
        } finally { root.deleteRecursively() }
    }

    @Test fun truncatedOrWrongDownloadsCannotReplaceAnExistingPack() {
        for (wrong in listOf(contents.copyOf(contents.size - 1), ByteArray(contents.size), contents + 1)) {
            val root = kotlin.io.path.createTempDirectory("resource-download").toFile()
            try {
                val previous = byteArrayOf(1, 2, 3)
                val target = File(root, packs[0].name).apply { writeBytes(previous) }
                assertThrows(IllegalStateException::class.java) {
                    GameResourcePacks.ensure(root, packs.take(1), {}, { _, _ -> }) { wrong.inputStream() }
                }
                assertArrayEquals(previous, target.readBytes())
                assertEquals(listOf(target.name), root.listFiles()!!.map { it.name })
            } finally { root.deleteRecursively() }
        }
    }

    @Test fun manifestRejectsTraversalDuplicateAndIncompleteTriplets() {
        val valid = packs.joinToString("\n") { "${it.name}\t${it.bytes}\t${it.sha256}" }
        assertEquals(packs, GameResourcePacks.parse(valid))
        for (wrong in listOf(valid.replace("pc1000", "../pc1000"), "$valid\n$valid", valid.lineSequence().first()))
            assertThrows(IllegalArgumentException::class.java) { GameResourcePacks.parse(wrong) }
    }

    @Test fun matchingCacheAndLocalCopiesNeedNoNetworkOrHelperForCachedFiles() {
        val root = kotlin.io.path.createTempDirectory("resource-local").toFile()
        try {
            File(root, packs[0].name).writeBytes(contents)
            val localReads = mutableListOf<String>()
            GameResourcePacks.prepareSet(root, packs, false, {}, { _, _ -> }, { pack ->
                localReads.add(pack.name)
                sequenceOf(contents.inputStream())
            }, { error("Local copies must not trigger a download") })
            assertEquals(packs.drop(1).map { it.name }, localReads)
            for (pack in packs) assertArrayEquals(contents, File(root, pack.name).readBytes())
        } finally { root.deleteRecursively() }
    }

    @Test fun missingFilesReportExactRemainingDownloadWithoutStartingIt() {
        val root = kotlin.io.path.createTempDirectory("resource-no-download").toFile()
        try {
            File(root, packs[0].name).writeBytes(contents)
            val error = assertThrows(GameResourcePacks.MissingResources::class.java) {
                GameResourcePacks.prepareSet(root, packs, false, {}, { _, _ -> }, { emptySequence() }, {
                    error("A download must require the separate user action")
                })
            }
            assertEquals(2, error.missingFiles)
            assertEquals(2 * fingerprint.bytes, error.missingBytes)
            assertEquals(3, error.totalFiles)
            assertEquals(listOf(packs[0].name), root.listFiles()!!.map { it.name })
        } finally { root.deleteRecursively() }
    }

    @Test fun localOnlyPreparationKeepsAvailableFilesAndReportsEveryMissingName() {
        val root = kotlin.io.path.createTempDirectory("resource-local-only").toFile()
        try {
            val missing = assertThrows(GameResourcePacks.MissingResources::class.java) {
                GameResourcePacks.prepareLocalSet(root, packs, {}, { _, _ -> }, { pack ->
                    if (pack == packs[0]) sequenceOf(contents.inputStream()) else emptySequence()
                })
            }
            assertEquals(packs.drop(1).map { it.name }, missing.missingNames)
            assertArrayEquals(contents, File(root, packs[0].name).readBytes())
            assertEquals(listOf(packs[0].name), root.listFiles()!!.map { it.name })
            assertTrue(missing.message!!.contains("No resource download started"))
        } finally { root.deleteRecursively() }
    }

    @Test fun headlessModeKeepsOnlyVerifiedExistingAliasesWithoutCreatingMissingFiles() {
        val root = kotlin.io.path.createTempDirectory("resource-headless-alias").toFile()
        try {
            val source = File(root, "source").apply { mkdirs() }
            val native = File(root, "native").apply { mkdirs() }
            File(source, packs[0].name).writeBytes(contents)
            File(native, packs[1].name).writeBytes(contents)
            File(native, packs[2].name).writeBytes(ByteArray(contents.size))
            assertEquals(1, GameResourcePacks.verifyAndLinkSet(source, native, packs, {}, true))
            assertArrayEquals(contents, File(native, packs[0].name).readBytes())
            assertArrayEquals(contents, File(native, packs[1].name).readBytes())
            assertFalse(File(native, packs[2].name).exists())
            assertFalse(File(source, packs[2].name).exists())
            File(source, packs[2].name).writeBytes(contents)
            assertEquals(0, GameResourcePacks.verifyAndLinkSet(source, native, packs, {}, true))
            assertThrows(IllegalStateException::class.java) {
                GameResourcePacks.verifyAndLinkSet(source, native, packs, {}, false)
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun changedLocalDataIsRejectedAndAnotherMatchingLocalCopyCanBeUsed() {
        val root = kotlin.io.path.createTempDirectory("resource-local-hash").toFile()
        try {
            GameResourcePacks.prepareSet(root, packs, false, {}, { _, _ -> }, {
                sequenceOf(ByteArray(contents.size).inputStream(), contents.inputStream())
            }, { error("Matching second local source should be used") })
            for (pack in packs) assertArrayEquals(contents, File(root, pack.name).readBytes())
        } finally { root.deleteRecursively() }
    }

    @Test fun selectedDownloadFetchesOnlyFilesNotFoundLocally() {
        val root = kotlin.io.path.createTempDirectory("resource-download-selected").toFile()
        try {
            val network = mutableListOf<String>()
            GameResourcePacks.prepareSet(root, packs, true, {}, { _, _ -> }, { pack ->
                if (pack == packs[0]) sequenceOf(contents.inputStream()) else emptySequence()
            }, { pack -> network.add(pack.name); contents.inputStream() })
            assertEquals(packs.drop(1).map { it.name }, network)
        } finally { root.deleteRecursively() }
    }

    @Test fun updatedLabUsesOnlyTheCompleteTenTestedTriplets() {
        val stems = listOf("pc0101", "pc0102", "pc0103", "pc1000", "pc1001",
            "pc3001", "pc3611", "pc3700", "pc4000", "pc7000")
        val wanted = stems.flatMap { stem -> listOf("pak", "utoc", "ucas").map {
            GameResourcePacks.Pack("${stem}_mobile_and.$it", fingerprint.bytes, fingerprint.sha256)
        } }
        val extra = packs.map { it.copy(name = it.name.replace("pc1000", "pc9257")) }
        assertEquals(wanted, GameResourcePacks.testedUpdatedLabPacks(wanted + extra))
        assertThrows(IllegalArgumentException::class.java) {
            GameResourcePacks.testedUpdatedLabPacks(wanted.dropLast(1) + extra)
        }
    }

    @Test fun updatedLabReusesVerifiedCopiesWithoutReplacingDifferentFiles() {
        val root = kotlin.io.path.createTempDirectory("updated-resource-reuse").toFile()
        try {
            val source = File(root, "legacy").apply { mkdirs() }
            val project = File(root, "project").apply { mkdirs() }
            val native = File(root, "native").apply { mkdirs() }
            File(source, packs[0].name).writeBytes(contents)
            File(source, packs[1].name).writeBytes(contents)
            val changed = byteArrayOf(1, 2, 3)
            File(project, packs[1].name).writeBytes(changed)
            File(native, packs[2].name).writeBytes(contents)
            val result = GameResourcePacks.linkAvailableUpdatedLabSet(source, project, native, packs, {},
                { error("A readable source should only be opened for a missing copy") }, GameFileIntegrity({}), ::matches)
            assertEquals(1, result)
            assertArrayEquals(contents, File(project, packs[0].name).readBytes())
            assertArrayEquals(contents, File(native, packs[0].name).readBytes())
            assertArrayEquals(changed, File(project, packs[1].name).readBytes())
            assertFalse(File(native, packs[1].name).exists())
            assertArrayEquals(contents, File(project, packs[2].name).readBytes())
        } finally { root.deleteRecursively() }
    }

    @Test fun updatedLabAcceptsMatchingReadableFilesAndPreservesNewerCopies() {
        val root = kotlin.io.path.createTempDirectory("updated-resource-local").toFile()
        try {
            val source = File(root, "legacy")
            val project = File(root, "project")
            val native = File(root, "native")
            val different = ByteArray(contents.size)
            val report: (String) -> Unit = {}
            val integrity = GameFileIntegrity(report)
            val result = GameResourcePacks.linkAvailableUpdatedLabSet(source, project, native, packs, report,
                { pack ->
                    when (pack) {
                        packs[0] -> sequenceOf(contents.inputStream())
                        packs[1] -> sequenceOf(different.inputStream())
                        else -> {
                            // A newer copy appeared after discovery, before importing this file.
                            File(project, pack.name).writeBytes(different)
                            sequenceOf(contents.inputStream())
                        }
                    }
                }, integrity, ::matches)

            assertEquals(2, result)
            assertArrayEquals(contents, File(project, packs[0].name).readBytes())
            assertArrayEquals(contents, File(native, packs[0].name).readBytes())
            assertFalse(File(project, packs[1].name).exists())
            assertFalse(File(native, packs[1].name).exists())
            assertArrayEquals(different, File(project, packs[2].name).readBytes())
            assertFalse(File(native, packs[2].name).exists())
            assertFalse(source.exists())
        } finally { root.deleteRecursively() }
    }

    @Test fun currentLabReplacesStaleAliasesOnlyAfterAValidCopyIsAvailable() {
        val root = kotlin.io.path.createTempDirectory("current-resource-update").toFile()
        try {
            val cache = File(root, "cache")
            val project = File(root, "project").apply { mkdirs() }
            val native = File(root, "native").apply { mkdirs() }
            val stale = byteArrayOf(1, 2, 3)
            File(project, packs[0].name).writeBytes(stale)
            File(native, packs[0].name).writeBytes(stale)
            File(project, packs[1].name).writeBytes(stale)
            File(native, packs[1].name).writeBytes(contents)
            File(project, packs[2].name).writeBytes(stale)
            File(native, packs[2].name).writeBytes(stale)
            val requested = mutableListOf<String>()
            val result = GameResourcePacks.linkCurrentLabSet(cache, project, native, packs, {}, { pack ->
                requested += pack.name
                if (pack == packs[0]) sequenceOf(contents.inputStream())
                else sequenceOf(ByteArray(contents.size).inputStream())
            }, GameFileIntegrity({}), ::matches)

            assertEquals(1, result)
            assertEquals(listOf(packs[0].name, packs[2].name), requested)
            for (pack in packs.take(2)) {
                assertArrayEquals(contents, File(project, pack.name).readBytes())
                assertArrayEquals(contents, File(native, pack.name).readBytes())
            }
            assertArrayEquals(stale, File(project, packs[2].name).readBytes())
            assertArrayEquals(stale, File(native, packs[2].name).readBytes())
            assertFalse(File(cache, packs[2].name).exists())
        } finally { root.deleteRecursively() }
    }

    @Test fun currentLabReusesVerifiedFilesWithoutReopeningSources() {
        val root = kotlin.io.path.createTempDirectory("current-resource-reuse").toFile()
        try {
            val project = File(root, "project").apply { mkdirs() }
            val native = File(root, "native")
            for (pack in packs) File(project, pack.name).writeBytes(contents)
            val args: (GameResourcePacks.Pack) -> Sequence<java.io.InputStream> = { error("Unexpected source read") }
            repeat(2) {
                assertEquals(0, GameResourcePacks.linkCurrentLabSet(File(root, "cache"), project, native,
                    packs, {}, args, GameFileIntegrity({}), ::matches))
            }
            for (pack in packs) assertTrue(java.nio.file.Files.isSameFile(
                File(project, pack.name).toPath(), File(native, pack.name).toPath()))
        } finally { root.deleteRecursively() }
    }

    @Test fun importedSetReusesOneVerifiedFileAtBothPathsAndReportsProgress() {
        val root = kotlin.io.path.createTempDirectory("imported-match-files").toFile()
        try {
            val cache = File(root, "saved").apply { mkdirs() }
            val project = File(root, "project").apply { mkdirs() }
            val native = File(root, "native").apply { mkdirs() }
            assertFalse(GameResourcePacks.hasSavedArchive(cache, packs))
            for (pack in packs) {
                File(cache, pack.name).writeBytes(contents)
                File(project, pack.name).writeBytes(contents) // A previous version copied the bytes.
            }
            assertTrue(GameResourcePacks.hasSavedArchive(cache, packs))
            val outside = File(root, "unrelated").apply { writeText("keep") }
            java.nio.file.Files.createSymbolicLink(File(native, packs.first().name).toPath(), outside.toPath())
            repeat(2) {
                val steps = mutableListOf<Pair<Int, Int>>()
                assertEquals(0, GameResourcePacks.linkCurrentLabSet(cache, project, native, packs, {},
                    { error("Unexpected extra source") }, GameFileIntegrity({}), ::matches) { index, count ->
                    steps.add(index to count)
                })
                assertEquals(listOf(1 to 3, 2 to 3, 3 to 3), steps)
                for (pack in packs) for (dir in listOf(project, native)) {
                    val alias = File(dir, pack.name)
                    assertTrue(java.nio.file.Files.isSameFile(File(cache, pack.name).toPath(), alias.toPath()))
                    assertArrayEquals(contents, alias.readBytes())
                }
                assertEquals("keep", outside.readText())
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun importedSetCanShareWhenTheFilesystemRefusesHardLinks() {
        val ramDisk = File("/dev/shm")
        val systemTemp = File(System.getProperty("java.io.tmpdir"))
        org.junit.Assume.assumeTrue(ramDisk.isDirectory && ramDisk.canWrite() &&
            java.nio.file.Files.getFileStore(ramDisk.toPath()) != java.nio.file.Files.getFileStore(systemTemp.toPath()))
        val cache = java.nio.file.Files.createTempDirectory(ramDisk.toPath(), "match-cache").toFile()
        val root = kotlin.io.path.createTempDirectory("match-targets").toFile()
        try {
            val pack = packs.first()
            File(cache, pack.name).writeBytes(contents)
            val project = File(root, "project")
            val native = File(root, "native")
            val lines = mutableListOf<String>()
            repeat(2) {
                assertEquals(0, GameResourcePacks.linkCurrentLabSet(cache, project, native, listOf(pack), lines::add,
                    { error("Unexpected extra source") }, GameFileIntegrity({}), ::matches))
                for (directory in listOf(project, native)) {
                    val alias = File(directory, pack.name)
                    assertTrue(java.nio.file.Files.isSymbolicLink(alias.toPath()))
                    assertArrayEquals(contents, alias.readBytes())
                }
            }
            assertEquals(2, lines.count { "via=symbolic_link" in it })
        } finally {
            root.deleteRecursively()
            cache.deleteRecursively()
        }
    }

    private fun matches(file: File, pack: GameResourcePacks.Pack): Boolean =
        file.isFile && !java.nio.file.Files.isSymbolicLink(file.toPath()) &&
            GameFileIntegrity.fingerprintFile(file) == pack.fingerprint
}
