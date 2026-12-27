package com.peerlink.app.bot

import android.content.Context
import com.peerlink.app.core.AppState
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** The private import belongs to the previous release and has its own result. */
internal object BotLocalFiles {
    fun check(context: Context, status: (String) -> Unit): String {
        val installed = checkNotNull(EngineBridge.installedGame(context)) { "Install eFootball to check its files." }
        val count = BotBuildCheck.verify(installed.versionName, installed.versionCode, installed.archivePaths,
            readManifest = { context.assets.open(BotBuildCheck.MANIFEST).bufferedReader().use { it.readLines() } },
            unchanged = { EngineBridge.installedGame(context) == installed }
        ) { done, total -> status("Checking installed game · $done/$total") }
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
            "installed=$count previousImport=$matched/${packs.size} online=not_tested")
        return "All $count installed files match eFootball ${BotBuildCheck.VERSION}. " +
            "$matched of ${packs.size} files match the previous import. Online bot rooms are unavailable."
    }
}
