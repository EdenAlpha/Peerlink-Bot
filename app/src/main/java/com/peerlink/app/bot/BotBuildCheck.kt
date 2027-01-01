package com.peerlink.app.bot

import java.util.zip.ZipFile

/** Read-only preflight. Never starts a service, opens a room, or downloads assets. */
internal object BotBuildCheck {
    const val VERSION = GameDatabaseSchema.CURRENT_VERSION
    const val CODE = GameDatabaseSchema.CURRENT_CODE
    const val MANIFEST = "game-host/installed-$VERSION.tsv"
    const val ROOM_STATUS = "eFootball $VERSION · patch ${BotLoginConfiguration.PATCH}. " +
        "PeerLink has no guest account sign-in for this patch, so it can’t create a room."
    const val ENGINE_SHA256 = "459e964cdb4844f3817958409e942837a15f817d251295aa06aed398566c93a3"

    fun supportsFiles(versionName: String?, versionCode: Long) =
        BotLoginConfiguration.release(versionName, versionCode) == BotLoginConfiguration.current

    /** Returns only a UI choice. A successful file check never enables an online room. */
    fun showFileCheck(versionName: String?, versionCode: Long, lab: Boolean,
                      roomSupported: () -> Boolean): Boolean =
        supportsFiles(versionName, versionCode) && (!lab || !roomSupported())

    fun mismatch(versionName: String?, versionCode: Long) =
        "Installed eFootball ${versionName ?: "unknown"} (build $versionCode). " +
            "This file check requires $VERSION (build $CODE)."

    private const val ENGINE = "lib/arm64-v8a/libUE4.so"
    private val engine = GameFileIntegrity.Fingerprint(164_621_320L, ENGINE_SHA256)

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
            for (entry in zip.entries()) {
                val name = entry.name
                val wanted = expected[name] ?: continue
                check(seen.add(name)) { "Duplicate file in the installed game: $name" }
                check(entry.size == wanted.bytes && zip.getInputStream(entry).use {
                    GameFileIntegrity.fingerprint(it)
                } == wanted) { "Unexpected game file: $name" }
                progress(seen.size)
            }
        }
        check(seen.size == expected.size) {
            "Found ${seen.size} of ${expected.size} required game files. Missing ${expected.keys.first { it !in seen }}."
        }
    }

    /** Reject a replacement during a long read, even if an old APK disappeared mid-scan. */
    fun verify(versionName: String?, versionCode: Long, archives: List<String>,
               readManifest: () -> List<String>, unchanged: () -> Boolean,
               progress: (Int, Int) -> Unit): Int {
        check(supportsFiles(versionName, versionCode)) { mismatch(versionName, versionCode) }
        val expected = installedManifest(readManifest())
        try {
            inspectSplits(archives, expected) { progress(it, expected.size) }
        } finally {
            check(unchanged()) { "eFootball changed during the check. Check the new installation again." }
        }
        return expected.size
    }
}
