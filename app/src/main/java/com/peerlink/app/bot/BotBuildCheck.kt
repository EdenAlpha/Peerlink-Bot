package com.peerlink.app.bot

import android.content.Context
import com.peerlink.app.core.AppState
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.zip.ZipFile

/** Read-only preflight. Never starts a service, opens a room, or downloads assets. */
internal object BotBuildCheck {
    const val ROOM_STATUS = "Bot rooms for eFootball 11.2.1 are still in testing. Wi-Fi play is available."
    private const val ENGINE = "lib/arm64-v8a/libUE4.so"
    private val engine = GameFileIntegrity.Fingerprint(164_621_320L, EngineRuntime.UPDATED_ENGINE_LAB_SHA256)

    internal fun installedManifest(lines: List<String>): Map<String, GameFileIntegrity.Fingerprint> {
        val result = linkedMapOf(ENGINE to engine)
        for (line in lines) {
            val fields = line.split('\t')
            require(fields.size == 3)
            val (path, bytes, hash) = fields
            require(path.startsWith("assets/") && (path.endsWith(".cpk") || path == "assets/pc0000_mobile_and.pak"))
            require(hash.matches(Regex("[0-9a-f]{64}")) && bytes.toLong() > 0)
            require(result.put(path, GameFileIntegrity.Fingerprint(bytes.toLong(), hash)) == null)
        }
        require(result.size == 49 && "assets/pc0000_mobile_and.pak" in result)
        return result
    }

    internal fun inspectSplits(archives: List<String>, expected: Map<String, GameFileIntegrity.Fingerprint>,
                               progress: (Int) -> Unit) {
        val seen = mutableSetOf<String>()
        for (path in archives) ZipFile(path).use { zip ->
            for (name in expected.keys) {
                val entry = zip.getEntry(name) ?: continue
                check(seen.add(name)) { "Duplicate file in the installed game: $name" }
                val wanted = expected.getValue(name)
                check(entry.size == wanted.bytes && zip.getInputStream(entry).use {
                    GameFileIntegrity.fingerprint(it)
                } == wanted) { "Unexpected game file: $name" }
                progress(seen.size)
            }
        }
        check(seen.size == expected.size) { "Found ${seen.size} of ${expected.size} required game files." }
    }

    fun check(context: Context, status: (String) -> Unit): String {
        val installed = EngineBridge.requireSupportedInstallation(context)
        check(installed.versionName == GameDatabaseSchema.CURRENT_VERSION)
        val expected = context.assets.open("game-host/installed-11.2.1.tsv").bufferedReader().use {
            installedManifest(it.readLines())
        }
        inspectSplits(installed.archivePaths, expected) { status("Checking installed game · $it/${expected.size}") }
        val packs = GameResourcePacks.currentLabPacks(context)
        val cache = GameResourcePacks.currentLabCache(context)
        var matched = 0
        packs.forEachIndexed { i, pack ->
            status("Checking previous import · ${i + 1}/${packs.size}")
            val file = File(cache, pack.name)
            if (Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) && file.length() == pack.bytes &&
                GameFileIntegrity.fingerprintFile(file) == pack.fingerprint) matched++
        }
        check(EngineBridge.installedGame(context) == installed) { "The installed game changed. Check again after the update." }
        AppState.appendLog("[BOT-FILES] LOCAL_CHECK version=${installed.versionName} code=${installed.versionCode} " +
            "installed=${expected.size} previousImport=$matched/${packs.size} online=not_tested")
        return "All ${expected.size} installed files match 11.2.1. " +
            "$matched of ${packs.size} files match the previous import. Match compatibility is unconfirmed."
    }
}
