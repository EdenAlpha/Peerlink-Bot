package com.peerlink.app.bot

import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MatchFileScanTest {
    @get:Rule val work = TemporaryFolder()
    private val stem = "pc0101_mobile_and"
    private val files = listOf("pak", "ucas", "utoc").map { ext ->
        val content = "match-$ext"
        val value = GameFileIntegrity.fingerprint(content.byteInputStream())
        GameResourcePacks.Pack("$stem.$ext", value.bytes, value.sha256)
    }

    private fun archive(vararg pairs: Pair<String, String>): String {
        val file = work.newFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((path, value) in pairs) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(value.toByteArray())
                zip.closeEntry()
            }
        }
        return file.path
    }

    private fun inspect(folder: File?, vararg apks: String) =
        MatchFileScan.inspect(apks.toList(), folder, files, MatchFileScan.Origin.PLAY)

    @Test fun originDoesNotProveDeliveryOrExposeTheInstaller() {
        assertEquals(MatchFileScan.Origin.PLAY, MatchFileScan.installer("com.android.vending"))
        assertEquals(MatchFileScan.Origin.OTHER, MatchFileScan.installer("test.alternate.installer"))
        assertEquals(MatchFileScan.Origin.UNKNOWN, MatchFileScan.installer(null))
        assertEquals(MatchFileScan.Origin.UNKNOWN, MatchFileScan.installer(""))
        val report = inspect(null)
        assertEquals(0, report.measured)
        assertTrue(report.partialAccess)
        assertTrue(report.rows.all { it.state == MatchFileScan.State.NOT_VISIBLE })
        assertTrue(report.summary().contains("Google Play"))
        assertTrue(report.summary().contains("couldn’t verify"))
        assertFalse(report.summary().contains("missing"))
        assertEquals(0L, report.bytes)
    }

    @Test fun oldAndChangedPacksAreIndependentOfTheStartupFileAndPrivateImport() {
        val dir = work.newFolder("game")
        val nested = File(dir, "packs").apply { mkdirs() }
        File(nested, "$stem.pak").writeText("match-pak")
        File(nested, "$stem.ucas").writeText("match-ucas")
        File(nested, "$stem.utoc").writeText("match-utoc")
        val apks = archive("assets/pc0000_mobile_and.pak" to "startup")
        val old = inspect(dir, apks)
        assertEquals(3, old.same)
        assertEquals(0, old.changed)
        assertEquals(3, old.measured)
        assertEquals(files.sumOf { it.bytes }, old.bytes)
        assertTrue(old.summary().contains("comparison"))
        File(nested, "$stem.ucas").writeText("DIFF!-ucas")
        File(nested, "$stem.utoc").writeText("larger-match-utoc")
        val new = inspect(dir, apks)
        assertEquals(1, new.same)
        assertEquals(2, new.changed)
        assertEquals(3, new.measured)
        assertEquals("larger-match-utoc", File(nested, "$stem.utoc").readText())
        assertEquals(3, new.rows.count { it.actual != null })
        assertTrue(new.text(49,0).contains("Previous import verified\t0/3"))
    }

    @Test fun onlyKnownAssetNamesCanAppearInCopiedReport() {
        val other = "no-personal-data-or-path"
        val split = archive(
            "assets/$stem.pak" to "match-pak", "assets/../$stem.utoc" to other,
            "assets/secrets/$stem.ucas" to other, "assets/profile.dat" to other)
        val dir = work.newFolder("account-1234")
        File(dir, "guest.dat").writeText(other)
        val report = inspect(dir, split)
        assertEquals(1, report.same)
        val text = report.text(49,1)
        assertFalse(text.contains("account-1234") || text.contains("guest") || text.contains("profile"))
        assertFalse(text.contains(other) || text.contains(work.root.path))
        assertTrue(text.contains(files.first().sha256))
        assertTrue(text.contains("11.2.1 (311020101)"))
        assertEquals(3, text.lines().count { it.startsWith("pc") })
    }

    @Test fun agreeingCopiesAreCountedOnceAndDisagreeingCopiesAreNotTrusted() {
        val dir = work.newFolder()
        val first = archive("assets/$stem.pak" to "match-pak")
        val second = archive("assets/$stem.pak" to "match-pak")
        assertEquals(1, inspect(dir, first, second).measured)
        File(dir, "$stem.pak").writeText("changed")
        val check = inspect(dir, first)
        assertEquals(1, check.conflicts)
        assertEquals(0, check.measured)
        assertEquals(0L, check.bytes)
        assertTrue(check.partialAccess)
        assertTrue(check.summary().contains("conflicting"))
        assertFalse(check.text(49,0).contains(files.first().sha256))
        assertEquals(1, inspect(dir, first, second).conflicts)
    }

    @Test fun directoryAndFileLinksAreSkipped() {
        val dir = work.newFolder("allowed")
        val outside = work.newFolder("elsewhere")
        val target = File(outside, "$stem.ucas").apply { writeText("match-ucas") }
        Files.createSymbolicLink(File(dir, "other").toPath(), outside.toPath())
        Files.createSymbolicLink(File(dir, "$stem.pak").toPath(), target.toPath())
        assertEquals(0, inspect(dir).measured)
        assertEquals(0, inspect(File(dir, "other")).measured)
    }

    @Test fun shortenedRemovedAndEmptyFilesCannotAppearVerified() {
        val dir = work.newFolder()
        val pack = File(dir, "$stem.pak").apply { writeText("match-pak") }
        val check = MatchFileScan.inspect(emptyList(), dir, files, MatchFileScan.Origin.UNKNOWN) { _, _ ->
            assertTrue(pack.delete())
        }
        assertEquals(MatchFileScan.State.UNREADABLE, check.rows.first().state)
        assertEquals(0, check.measured)
        pack.createNewFile()
        assertEquals(MatchFileScan.State.UNREADABLE, inspect(dir).rows.first().state)
    }

    @Test fun rejectsUnsafeOrDuplicateBaseline() {
        for (bad in listOf(emptyList(), files+files, listOf(files[0].copy(name="../$stem.pak")))) {
            assertThrows(IllegalArgumentException::class.java) {
                MatchFileScan.inspect(emptyList(), null, bad, MatchFileScan.Origin.PLAY)
            }
        }
    }
}
