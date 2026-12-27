package com.peerlink.app.bot

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

class GameDatabaseUpdateTest {
    @get:Rule val temporary = org.junit.rules.TemporaryFolder()
    private val original = "expected pack".toByteArray()
    private val replacement = "newer expected pack".toByteArray()
    private val previous = GameDatabaseUpdate.Pack("Previous", original.inputStream().use(GameFileIntegrity::fingerprint), 1)
    private val current = GameDatabaseUpdate.Pack("Current", replacement.inputStream().use(GameFileIntegrity::fingerprint), 2)
    private val supported = listOf(previous, current)
    private val updatedBytes = "a different update for the newer engine".toByteArray()
    private val updated = GameDatabaseUpdate.Pack("Updated", updatedBytes.inputStream().use(GameFileIntegrity::fingerprint),
        3, GameDatabaseSchema.CURRENT_VERSION)

    @Test fun invalidImportPreservesThePreviousCopy() {
        val source = File(temporary.root, "imported.cpk")
        original.inputStream().use { GameDatabaseUpdate.save(it, source, supported) }
        for (invalid in listOf(replacement.copyOf(replacement.size - 1),
            replacement.copyOf().also { it[0] = 0 },
            replacement.copyOf(replacement.size + 1))) {
            assertThrows(GameDatabaseUpdate.UnsupportedArchive::class.java) {
                invalid.inputStream().use { GameDatabaseUpdate.save(it, source, supported) }
            }
            assertArrayEquals(original, source.readBytes())
        }
        assertEquals(listOf("imported.cpk"), temporary.root.list()?.toList())
    }

    @Test fun replacingAnImportUpdatesTheIdentityAndEngineFile() {
        val source = File(temporary.root, "imported.cpk")
        val root = temporary.newFolder("bot")
        val target = File(root, "internal/Download/dt870_mobile_and.cpk")
        assertEquals(previous, original.inputStream().use { GameDatabaseUpdate.save(it, source, supported) })
        val audit = mutableListOf<String>()
        assertEquals(previous, GameDatabaseUpdate.stage(source, root, supported, audit::add))
        assertArrayEquals(original, target.readBytes())
        assertTrue(audit.any { it.contains("status=staged") })
        assertEquals(current, replacement.inputStream().use { GameDatabaseUpdate.save(it, source, supported) })
        assertEquals(current, GameDatabaseUpdate.selectedPack(source, supported, GameDatabaseSchema.LEGACY_VERSION))
        assertEquals(current, GameDatabaseUpdate.stage(source, root, supported, audit::add))
        assertArrayEquals(replacement, target.readBytes())
    }

    @Test fun newerEngineIgnoresTheSavedLegacyPackWithoutChangingIt() {
        val source = File(temporary.root, "imported.cpk")
        replacement.inputStream().use { GameDatabaseUpdate.save(it, source, supported) }

        assertNull(GameDatabaseUpdate.selectedPack(source, supported, GameDatabaseSchema.CURRENT_VERSION))
        assertArrayEquals(replacement, source.readBytes())
        assertEquals(current, GameDatabaseUpdate.selectedPack(source, supported, GameDatabaseSchema.LEGACY_VERSION))
    }

    @Test fun unsupportedEngineVersionsCannotSelectSavedData() {
        val source = File(temporary.root, "imported.cpk").apply { writeBytes(original.reversedArray()) }

        assertNull(GameDatabaseUpdate.selectedPack(source, supported, GameDatabaseSchema.CURRENT_VERSION))
        for (version in listOf(null, "11.3.0")) {
            assertThrows(IllegalArgumentException::class.java) {
                GameDatabaseUpdate.selectedPack(source, supported, version)
            }
        }
    }

    @Test fun newerPackDoesNotOverwriteOrSelectTheLegacyPack() {
        val files = temporary.newFolder("files")
        val legacySource = GameDatabaseUpdate.source(files, GameDatabaseSchema.LEGACY_VERSION)
        val updatedSource = GameDatabaseUpdate.source(files, GameDatabaseSchema.CURRENT_VERSION)
        val all = supported + updated
        original.inputStream().use { GameDatabaseUpdate.save(it, legacySource, supported) }
        assertNull(GameDatabaseUpdate.selectedPack(updatedSource, all, GameDatabaseSchema.CURRENT_VERSION))

        updatedBytes.inputStream().use { GameDatabaseUpdate.save(it, updatedSource, listOf(updated)) }
        assertEquals(previous, GameDatabaseUpdate.selectedPack(legacySource, all, GameDatabaseSchema.LEGACY_VERSION))
        assertEquals(updated, GameDatabaseUpdate.selectedPack(updatedSource, all, GameDatabaseSchema.CURRENT_VERSION))
        assertThrows(GameDatabaseUpdate.UnsupportedArchive::class.java) {
            original.inputStream().use { GameDatabaseUpdate.save(it, updatedSource, listOf(updated)) }
        }
        assertArrayEquals(original, legacySource.readBytes())
        assertArrayEquals(updatedBytes, updatedSource.readBytes())

        val engineRoot = temporary.newFolder("updated-engine")
        assertEquals(updated, GameDatabaseUpdate.stage(updatedSource, engineRoot, all,
            GameDatabaseSchema.CURRENT_VERSION) {})
        assertArrayEquals(updatedBytes, File(engineRoot, "internal/Download/dt870_mobile_and.cpk").readBytes())
        assertArrayEquals(original, legacySource.readBytes())
        assertThrows(IllegalArgumentException::class.java) { GameDatabaseUpdate.source(files, "11.3.0") }
    }

    @Test fun missingOrInvalidInputCannotActivateTheUpdate() {
        val source = File(temporary.root, "imported.cpk")
        val root = temporary.newFolder("bot")
        val download = File(root, "internal/Download").apply { mkdirs() }
        val update = File(download, "dt870_mobile_and.cpk").apply { writeBytes(original) }
        val other = File(download, "original-resource.cpk").apply { writeText("existing") }
        assertNull(GameDatabaseUpdate.stage(source, root, supported) {})
        assertFalse(update.exists())
        assertEquals("existing", other.readText())
        source.writeBytes(original.reversedArray())
        assertThrows(GameDatabaseUpdate.UnsupportedArchive::class.java) {
            GameDatabaseUpdate.stage(source, root, supported) {}
        }
        assertFalse(update.exists())
    }

    @Test fun dataSelectionChecksTheExactBuildAndNeverDefaultsToTheLegacyDirectory() {
        assertEquals("11.2.1", GameDatabaseUpdate.versionForData("11.2.1", 311020101L))
        assertEquals("11.1.1", GameDatabaseUpdate.versionForData("11.1.1", 0))
        for ((name, code) in listOf(null to 0L, "11.2.0" to 311020001L,
            "11.2.1" to 311020001L, "11.2.2" to 311020101L)) {
            assertThrows(EngineBridge.InstallationUnavailable::class.java) {
                GameDatabaseUpdate.versionForData(name, code)
            }
        }
    }

    @Test fun previousOptionalDatabaseCannotBeSelectedForTheNewPatch() {
        val previousPack = GameDatabaseUpdate.updated
        assertEquals(GameDatabaseSchema.PREVIOUS_VERSION, previousPack.engineVersion)
        val saved = temporary.newFile().apply { writeText("unrelated") }
        assertNull(GameDatabaseUpdate.selectedPack(saved, listOf(previousPack), "11.2.1"))
        assertTrue(saved.isFile)
    }
}
