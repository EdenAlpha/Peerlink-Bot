package com.peerlink.app.bot

import android.content.Context
import android.os.Build
import android.os.Environment
import com.peerlink.app.core.AppState
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** The private import belongs to the previous release and has its own result. */
internal object BotLocalFiles {
    data class Result(val summary: String, val report: String)

    @Suppress("DEPRECATION")
    private fun installer(context: Context): MatchFileScan.Origin {
        val name = try {
            val pm = context.packageManager
            if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo("jp.konami.pesam").installingPackageName
            else pm.getInstallerPackageName("jp.konami.pesam")
        } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
            null
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
        return MatchFileScan.installer(name)
    }

    fun check(context: Context, status: (String) -> Unit): Result {
        val installed = checkNotNull(EngineBridge.installedGame(context)) { "Install eFootball to check its files." }
        val count = BotBuildCheck.verify(installed.versionName, installed.versionCode, installed.archivePaths,
            readManifest = { context.assets.open(BotBuildCheck.MANIFEST).bufferedReader().use { it.readLines() } },
            unchanged = { EngineBridge.installedGame(context) == installed }
        ) { done, total -> status("Checking installed game · $done/$total") }
        val packs = GameResourcePacks.currentLabPacks(context)
        status("Looking for match files visible to PeerLink…")
        val folder = File(Environment.getExternalStorageDirectory(), "Android/data/jp.konami.pesam/files")
        val downloads = MatchFileScan.inspect(installed.archivePaths, folder, packs, installer(context)) { n, total ->
            status("Comparing game downloads · $n/$total")
        }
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
            "installed=$count installer=${downloads.origin} gameDownloadsRead=${downloads.measured} " +
            "differentFromPrevious=${downloads.changed} previousImport=$matched/${packs.size} online=not_tested")
        val summary = "All $count installed files match eFootball ${BotBuildCheck.VERSION}. " +
            downloads.summary() + "\n\n$matched of ${packs.size} files match the previous import."
        val report = buildString {
            append(downloads.text(count, matched))
            appendLine("Android packages\t${installed.archivePaths.size}")
            appendLine("Published game patch\t${BotLoginConfiguration.PATCH}")
            val configured = BotLoginConfiguration.protocolFor(installed) != null
            appendLine("Guest login configured\t$configured")
            appendLine("Sign-in attempted by file check\tfalse")
        }
        return Result(summary, report)
    }
}
