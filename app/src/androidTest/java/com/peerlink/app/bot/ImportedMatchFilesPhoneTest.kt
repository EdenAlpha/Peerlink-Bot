package com.peerlink.app.bot

import android.system.Os
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImportedMatchFilesPhoneTest {
    @Test fun bothEnginePathsOpenTheSameImportedBytesAcrossTwoSetups() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(app.filesDir.toPath(), "imported-files-test").toFile()
        try {
            val cache = File(root, "match-resource-cache").apply { mkdirs() }
            val project = File(root, "project/PesMobile/Content/Paks").apply { mkdirs() }
            val native = File(root, "internal/UE4Game/PesMobile/PesMobile/Content/Paks")
            val bytes = ByteArray(128 * 1024) { (it % 251).toByte() }
            val fingerprint = GameFileIntegrity.fingerprint(bytes.inputStream())
            val packs = listOf("pak", "ucas", "utoc").map { ext ->
                GameResourcePacks.Pack("pc0102_mobile_and.$ext", fingerprint.bytes, fingerprint.sha256)
            }
            for (pack in packs) File(cache, pack.name).writeBytes(bytes)
            File(project, packs.first().name).writeBytes(bytes) // A pre-update full copy.
            repeat(2) {
                val result = GameResourcePacks.linkCurrentLabSet(cache, project, native, packs,
                    { Log.i("PeerLinkFileTest", it) }, { error("Unexpected source read") }, GameFileIntegrity({}),
                    { file, pack -> file.isFile && !Files.isSymbolicLink(file.toPath()) &&
                        GameFileIntegrity.fingerprintFile(file) == pack.fingerprint })
                assertEquals(0, result)
                for (directory in listOf(project, native)) {
                    assertEquals(packs.map { it.name }.toSet(), directory.listFiles()!!.filter { it.isFile }.map { it.name }.toSet())
                    for (pack in packs) {
                        val file = File(directory, pack.name)
                        val saved = Os.stat(File(cache, pack.name).absolutePath)
                        val alias = Os.stat(file.absolutePath)
                        assertEquals(saved.st_dev, alias.st_dev)
                        assertEquals(saved.st_ino, alias.st_ino)
                        file.inputStream().channel.use { channel ->
                            val buffer = channel.map(FileChannel.MapMode.READ_ONLY, 0, pack.bytes)
                            val actual = ByteArray(bytes.size)
                            buffer.get(actual)
                            assertArrayEquals(bytes, actual)
                        }
                    }
                }
            }
        } finally { root.deleteRecursively() }
    }
}
