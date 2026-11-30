package com.peerlink.app.bot

import android.app.Application
import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class PrimeRoomCleanupTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun command(dir: File, name: String, script: String) {
        File(dir, name).apply {
            writeText("#!/bin/sh\n$script\n")
            setExecutable(true)
        }
    }

    private fun runCleanup(failingPackage: String = "", remainingProcess: String = "",
                           mode: String = "prepare"): Triple<Int, Set<String>, String> {
        val context: Context = RuntimeEnvironment.getApplication()
        val root = temporary.newFolder()
        val bin = File(root, "bin").apply { mkdirs() }
        val stopped = File(root, "stopped.txt")
        val script = File(root, "cleanup.sh")
        context.assets.open("prime-room-cleanup.sh").use { input ->
            script.outputStream().use { input.copyTo(it) }
        }
        context.assets.open("prime-room-packages.sh").use { input ->
            File(root, "prime-room-packages.sh").outputStream().use { input.copyTo(it) }
        }
        command(bin, "am", """
            case "${'$'}1" in
              get-current-user) echo 0 ;;
              force-stop)
                [ "${'$'}4" != "${'$'}FAIL_PACKAGE" ] || exit 1
                printf '%s\n' "${'$'}4" >> "${'$'}STOP_LOG"
                ;;
              kill-all) printf '%s\n' 'cached-sweep' >> "${'$'}STOP_LOG" ;;
              *) exit 1 ;;
            esac
        """.trimIndent())
        command(bin, "pm", """
            case " ${'$'}* " in
              *" -3 "*)
                printf '%s\n' package:com.peerlink.app package:jp.konami.pesam \
                  package:com.example.sleeping package:com.zhiliaoapp.musically.go \
                  package:com.example.shared package:com.keyboard package:com.vpn
                ;;
              *" -U "*)
                printf '%s\n' 'package:com.peerlink.app uid:10319' \
                  'package:jp.konami.pesam uid:10569' 'package:com.example.sleeping uid:10020' \
                  'package:com.zhiliaoapp.musically.go uid:10253' 'package:com.example.shared uid:10111' \
                  'package:com.google.android.gms uid:10111' 'package:com.android.vending uid:10110' \
                  'package:com.keyboard uid:10021' 'package:com.vpn uid:10022' \
                  'package:com.transsnet.store uid:10023' 'package:com.google.android.youtube uid:10024'
                ;;
              *) exit 1 ;;
            esac
        """.trimIndent())
        command(bin, "cmd", """
            case " ${'$'}* " in
              *android.intent.category.HOME*) echo com.launcher/.Home ;;
              *android.intent.action.DIAL*) echo com.dialer/.Dial ;;
              *android.intent.action.SENDTO*) echo com.sms/.Sms ;;
              *query-services*) echo com.vpn/.Service ;;
              *query-receivers*) echo 'No receivers found' ;;
              *) exit 1 ;;
            esac
        """.trimIndent())
        command(bin, "settings", """
            case " ${'$'}* " in
              *default_input_method*) echo com.keyboard/.Keyboard ;;
              *enabled_accessibility_services*) echo none ;;
              *always_on_vpn_app*) echo com.vpn ;;
              *) exit 1 ;;
            esac
        """.trimIndent())
        command(bin, "ps", """
            printf 'UID PID RSS NAME\n'
            [ -z "${'$'}REMAINING_PROCESS" ] || printf '10020 123 1024 %s\n' "${'$'}REMAINING_PROCESS"
        """.trimIndent())
        command(bin, "sleep", "exit 0")
        command(bin, "dumpsys", "printf 'Packages:\\n  User 0: stopped=true\\n'")

        val process = ProcessBuilder("sh", script.absolutePath, mode).redirectErrorStream(true).apply {
            environment()["PATH"] = "${bin.absolutePath}:${System.getenv("PATH")}"
            environment()["STOP_LOG"] = stopped.absolutePath
            environment()["FAIL_PACKAGE"] = failingPackage
            environment()["REMAINING_PROCESS"] = remainingProcess
        }.start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        assertTrue("Cleanup timed out", process.waitFor(10, TimeUnit.SECONDS))
        val stoppedApps = if (stopped.exists()) stopped.readLines().toSet() else emptySet()
        if (mode == "prepare") assertTrue(output, output.contains("Final "))
        return Triple(process.exitValue(), stoppedApps, output)
    }

    @Test fun stopsSleepingDownloadedAppsAndOptionalSystemAppsWithoutStoppingProtectedUids() {
        val (exit, stopped) = runCleanup()
        assertEquals(0, exit)
        assertTrue(stopped.containsAll(setOf("com.example.sleeping", "com.zhiliaoapp.musically.go",
            "com.transsnet.store", "com.google.android.youtube", "cached-sweep")))
        assertTrue(stopped.none { it in setOf("com.peerlink.app", "jp.konami.pesam", "com.example.shared",
            "com.google.android.gms", "com.android.vending", "com.keyboard", "com.vpn") })
    }

    @Test fun aFailedForceStopMakesTheCleanupIncompleteAndStillWaitsForOtherApps() {
        val (exit, stopped) = runCleanup("com.example.sleeping")
        assertEquals(1, exit)
        assertFalse(stopped.contains("com.example.sleeping"))
        assertTrue(stopped.contains("com.zhiliaoapp.musically.go"))
        assertTrue(stopped.contains("cached-sweep"))
    }

    @Test fun reportsAnAppThatRemainsRunningAfterAForceStop() {
        val (exit, _, output) = runCleanup(remainingProcess = "com.example.sleeping:worker")
        assertEquals(1, exit)
        assertTrue(output, output.contains("Selected app processes still running:"))
        assertTrue(output, output.contains("com.example.sleeping:worker pid 123 uid 10020"))
    }

    @Test fun selectsGoogleOnlyForTheMatchHoldAndKeepsOtherProtectedUidsOut() {
        val (exit, stopped, plan) = runCleanup(mode = "quiet-plan")
        assertEquals(0, exit)
        assertTrue(stopped.isEmpty())
        assertEquals(setOf("10253 com.zhiliaoapp.musically.go app", "10020 com.example.sleeping app",
            "10023 com.transsnet.store app", "10024 com.google.android.youtube app",
            "10111 com.google.android.gms google-shared"), plan.trim().lineSequence().toSet())
    }
}
