package com.peerlink.app.godmode

import android.content.Context
import android.os.Process
import android.util.Base64
import com.peerlink.app.core.AppState
import java.util.UUID
import kotlinx.coroutines.*

/** Optional Wi-Fi controls use a short renewable lease. Restore in the
 * service's finally block, or from the shell watchdog after process death. */
internal object WifiMatchHold {
    private val scripts = listOf(
        "prime-room-packages.sh" to "selection.sh",
        "prime-match-freeze.sh" to "package-freeze.sh",
        "prime-room-quiet.sh" to "hold.sh",
    )

    suspend fun run(ctx: Context, quiet: Boolean, internet: Boolean) {
        val gameUid = if (internet && PrimeClient.protocolVersion >= 7) runCatching {
            ctx.packageManager.getApplicationInfo("jp.konami.pesam", 0).uid
        }.getOrNull() else null
        if (internet && gameUid == null) AppState.appendLog("[WIFI] Match internet controls unavailable")
        if (!quiet && gameUid == null) return
        val id = "${System.currentTimeMillis()}-${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val work = "/data/local/tmp/peerlink-room-quiet-$id"
        fun shell(cmd: String) = GodModeManager.runRoomAppHold(cmd)
        fun command(mode: String) = shell("exec sh '$work/hold.sh' $mode $id ${Process.myPid()}")
        currentCoroutineContext().ensureActive()
        if (!shell("umask 077 && mkdir '$work'").ok) {
            AppState.appendLog("[WIFI] Unable to prepare optional match controls")
            return
        }
        var started = false
        var networkAttempted = false
        try {
            for ((asset, name) in scripts) {
                if (!quiet && name != "hold.sh") continue
                val script = ctx.assets.open(asset).use { it.readBytes() }
                for ((index, chunk) in Base64.encodeToString(script, Base64.NO_WRAP).chunked(8192).withIndex()) {
                    currentCoroutineContext().ensureActive()
                    val write = if (index == 0) ">" else ">>"
                    check(shell("umask 077; printf %s '$chunk' | base64 -d $write '$work/$name'").ok)
                }
            }
            if (gameUid != null) {
                val apk = "'" + ctx.applicationInfo.sourceDir.replace("'", "'\\''") + "'"
                check(shell("printf '%s\\n' $apk > '$work/network-apk'").ok)
            }
            currentCoroutineContext().ensureActive()
            started = true
            check(command(if (quiet) "start-wifi" else "start-wifi-network").ok)
            // Wait for the watchdog to confirm its process identity before
            // requesting a network hold. Internet-only never pauses an app.
            var ready = false
            for (attempt in 1..6) {
                delay(250)
                if (command(if (gameUid != null) "pre-kickoff" else "renew-light").ok) {
                    ready = true
                    break
                }
            }
            check(ready)
            if (gameUid != null) {
                currentCoroutineContext().ensureActive()
                networkAttempted = true
                val applied = PrimeClient.executeQuiet(
                    "${PrimeMatchNetwork.COMMAND}start $id $gameUid ${Process.myUid()}", 7000)
                AppState.appendLog("[WIFI] " + (applied ?: "Match internet restriction unconfirmed"))
            }
            if (quiet) AppState.appendLog("[WIFI] Checking eligible background apps")
            while (true) {
                delay(8000)
                check(command("renew-light").ok)
            }
        } finally {
            withContext(NonCancellable) {
                if (started) {
                    try {
                        if (networkAttempted) {
                            val result = PrimeClient.executeQuiet("${PrimeMatchNetwork.COMMAND}stop $id", 7000)
                            AppState.appendLog("[WIFI] " + (result ?: "Prime watchdog will restore internet"))
                        }
                    } finally {
                        val finish = command("stop")
                        AppState.appendLog("[WIFI] Match controls release exit=${finish.exitCode} ${finish.output.takeLast(280)}")
                    }
                } else {
                    shell("rm -f '$work/selection.sh' '$work/package-freeze.sh' '$work/hold.sh' '$work/network-apk'; rmdir '$work'")
                }
            }
        }
    }
}
