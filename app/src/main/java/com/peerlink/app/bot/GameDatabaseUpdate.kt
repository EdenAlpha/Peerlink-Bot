package com.peerlink.app.bot

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Locally supplied, build-specific eFootball data packs with verified record counts. */
internal object GameDatabaseUpdate {
    const val FILE_NAME = "dt870_mobile_and.cpk"

    data class Pack(
        val date: String,
        val fingerprint: GameFileIntegrity.Fingerprint,
        val playerCount: Int,
        val engineVersion: String = GameDatabaseSchema.LEGACY_VERSION,
    )

    private val previous = Pack(
        "25 Nov 2026",
        GameFileIntegrity.Fingerprint(15_816_879, "bb9903666bb3e51d0491bebc762e03d6841d98ee12ec119f1b809ae709ca317f"),
        47_370,
    )
    val current = Pack(
        "26 Nov 2026",
        GameFileIntegrity.Fingerprint(15_892_655, "e6f52d331dce7319d21887b3afbf2162dea678e60dd3260e377a4b70ebc645c3"),
        47_512,
    )
    val updated = Pack(
        "3 Dec 2026",
        GameFileIntegrity.Fingerprint(6_902_974, "d70df022cf6667be805d45cb67fcdf772a5ff270b4ae592afac4d7c78eb9fdde"),
        42_557,
        // This optional database was only validated on 11.2.0.
        GameDatabaseSchema.PREVIOUS_VERSION,
    )
    private val supported = listOf(previous, current, updated)

    class UnsupportedArchive : IllegalStateException("Choose a supported eFootball data file or use installed data.")

    internal fun source(filesDir: File, engineVersion: String?): File = when (engineVersion) {
        GameDatabaseSchema.LEGACY_VERSION -> File(filesDir, "bot-inputs/$FILE_NAME")
        GameDatabaseSchema.CURRENT_VERSION -> File(filesDir, "bot-inputs/${GameDatabaseSchema.CURRENT_VERSION}/$FILE_NAME")
        else -> throw IllegalArgumentException("Unsupported eFootball database version $engineVersion")
    }

    // The game can be replaced or removed while Android's file picker is open.
    // Never fall back to the legacy database directory when the package is absent.
    internal fun versionForData(name: String?, code: Long): String = when {
        name == GameDatabaseSchema.LEGACY_VERSION -> name
        BotBuildCheck.supportsFiles(name, code) -> GameDatabaseSchema.CURRENT_VERSION
        else -> throw EngineBridge.InstallationUnavailable("The game version changed. Check eFootball again before editing saved data.")
    }

    fun installedVersion(context: Context): String {
        val game = EngineBridge.installedGame(context)
            ?: throw EngineBridge.InstallationUnavailable("Install eFootball before editing saved data.")
        return versionForData(game.versionName, game.versionCode)
    }

    fun selectedPack(context: Context, engineVersion: String?): Pack? =
        selectedPack(source(context.filesDir, engineVersion), supported, engineVersion)

    fun import(context: Context, uri: Uri): Pack {
        val version = installedVersion(context)
        val candidates = supported.filter { it.engineVersion == version }
        if (candidates.isEmpty()) throw UnsupportedArchive()
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IOException("Android could not open the selected file.")
        return input.use { save(it, source(context.filesDir, version), candidates) }
    }

    fun remove(context: Context) {
        val file = source(context.filesDir, installedVersion(context))
        check(!file.exists() || file.delete()) { "Could not remove the saved eFootball update." }
    }

    fun stage(context: Context, engineRoot: File, engineVersion: String, audit: (String) -> Unit): Pack? =
        stage(source(context.filesDir, engineVersion), engineRoot, supported, engineVersion, audit)

    internal fun save(input: InputStream, destination: File, supported: List<Pack>): Pack {
        val limit = supported.maxOf { it.fingerprint.bytes }
        val bounded = GameResourcePacks.bounded(input, limit) { throw UnsupportedArchive() }
        val actual = GameFileIntegrity({}).replace(bounded, destination, "saved eFootball update", readOnly = true) {
            match(it, supported)
        }
        return match(actual, supported)
    }

    private fun match(fingerprint: GameFileIntegrity.Fingerprint, supported: List<Pack>): Pack =
        supported.firstOrNull { it.fingerprint == fingerprint } ?: throw UnsupportedArchive()

    internal fun selectedPack(source: File, supported: List<Pack>, engineVersion: String?): Pack? {
        when (engineVersion) {
            GameDatabaseSchema.CURRENT_VERSION, GameDatabaseSchema.LEGACY_VERSION -> Unit
            else -> throw IllegalArgumentException("Unsupported eFootball database version $engineVersion")
        }
        val candidates = supported.filter { it.engineVersion == engineVersion }
        if (candidates.isEmpty()) return null
        if (!source.exists()) return null
        if (!source.isFile || candidates.none { it.fingerprint.bytes == source.length() }) throw UnsupportedArchive()
        return match(GameFileIntegrity.fingerprintFile(source), candidates)
    }

    internal fun stage(source: File, engineRoot: File, supported: List<Pack>, audit: (String) -> Unit): Pack? =
        stage(source, engineRoot, supported, GameDatabaseSchema.LEGACY_VERSION, audit)

    internal fun stage(source: File, engineRoot: File, supported: List<Pack>, engineVersion: String,
                       audit: (String) -> Unit): Pack? {
        val target = File(engineRoot, "internal/Download/$FILE_NAME")
        val pack = selectedPack(source, supported, engineVersion)
        if (pack == null) {
            check(!target.exists() || target.delete()) { "Could not clear the bot's previous data pack." }
            audit("[BOT-FILES] SAVED_DATABASE_UPDATE status=not_selected")
            return null
        }
        val expected = pack.fingerprint
        GameResourcePacks.link(source, target, expected, audit)
        check(target.isFile && target.length() == expected.bytes &&
            GameFileIntegrity.fingerprintFile(target) == expected) { "Could not stage the verified eFootball update." }
        audit("[BOT-FILES] SAVED_DATABASE_UPDATE status=staged bytes=${expected.bytes} SHA256=${expected.sha256}")
        return pack
    }
}
