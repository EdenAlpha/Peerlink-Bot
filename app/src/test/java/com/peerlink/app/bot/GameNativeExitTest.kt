package com.peerlink.app.bot

import java.io.File
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GameNativeExitTest {
    private val game = "jp.konami.pesam"
    private val crash = GameNativeExit(3098, LocalDateTime.parse("2026-12-11T14:43:17.608"))
    private val identity = "pid: 3098, tid: 3200, name: GameThread  >>> $game <<<"

    @Test fun matchesTheMainGamesNewestNativeExitWithItsOwnPid() {
        val history = """
            ApplicationExitInfo #0:
              timestamp=2026-12-11 14:43:17.900 pid=4398 realUid=99046
              process=com.google.android.webview:sandboxed_process0 reason=1 (EXIT_SELF)
            ApplicationExitInfo #1:
              timestamp=2026-12-11 14:43:17.608 pid=3098 realUid=10319
              process=jp.konami.pesam reason=5 (APP CRASH(NATIVE)) status=6
            ApplicationExitInfo #2:
              timestamp=2026-12-11 14:43:17.502 pid=3000 realUid=10319
              process=jp.konami.pesam reason=5 (APP CRASH(NATIVE)) status=6
            ApplicationExitInfo #3:
              timestamp=2026-12-11 14:44:17.608 pid=9000 realUid=10319
              process=jp.konami.pesam:auxiliary reason=5 (APP CRASH(NATIVE)) status=6
        """.trimIndent()
        assertEquals(crash, GameNativeExit.latest(history))
        assertNull(GameNativeExit.latest(history.replace("process=$game ", "process=another.app ")))
    }

    @Test fun crashBufferUsesTheDumpWriterAndSkipsInterleavedApps() {
        fun log(writer: Int, message: String, hour: String = "14:43:17") =
            "2026-12-11 $hour.700  $writer  $writer F DEBUG   : $message"
        val buffer = listOf(
            log(41, identity, "09:00:00"), log(41, "Abort message: 'stale'","09:00:01"),
            log(42, identity.replace(game, "some.other.app")),
            log(42, "Abort message: 'other app'"),
            log(43, identity), log(42, "Abort message: 'interleaved'"),
            log(43, "signal 6 (SIGABRT)"), log(43, "Abort message: 'engine assertion'"),
            log(43, "backtrace:"), log(43, "      #00 pc 1234 /game.so"),
            log(43, "memory near x2:"), log(43, "      #01 pc 1235 /unrelated.so"),
        ).joinToString("\n")
        val report = collect(buffer, "")
        assertTrue(report.contains("Android crash buffer"))
        assertTrue(report.contains("engine assertion"))
        assertTrue(report.contains("/game.so"))
        listOf("stale","other app","interleaved","memory near","unrelated.so").forEach {
            assertFalse(report.contains(it))
        }
    }

    @Test fun retainedTombstoneCompletesAnIncompleteBufferAndLimitsStackFrames() {
        val partial = "2026-12-11 14:43:17.700  414  414 F DEBUG   : $identity"
        val tombstone = """
            2026-12-11 14:43:22 SYSTEM_TOMBSTONE (compressed text)
            *** *** *** ***
            Timestamp: 2026-12-11 14:43:17.452+0100
            $identity
            signal 6 (SIGABRT)
            Abort message: 'saved cause'
            register private-reg-value
            backtrace:
        """.trimIndent() + "\n" + (0..36).joinToString("\n") {
            "    #${it.toString().padStart(2, '0')} pc 0abc /game.so"
        }
        val report = collect(partial, tombstone)
        assertTrue(report.contains("Android saved tombstone"))
        assertTrue(report.contains("saved cause"))
        assertTrue(report.contains("#31 pc"))
        assertFalse(report.contains("#32 pc"))
        assertFalse(report.contains("private-reg-value"))
    }

    @Test fun aReusedPidOrAnAbsentTargetProducesAnExplicitEmptyResult() {
        val old = "Timestamp: 2026-12-10 14:43:17.111+0100\n$identity\nAbort message: 'wrong date'"
        val wrong = "*** *** ***\nTimestamp: 2026-12-11 14:43:17.000\n" +
            identity.replace(game, "other.app") + "\nAbort message: 'wrong game'"
        val report = collect("", "$old\n$wrong")
        assertTrue(report.contains("no matching crash details"))
        assertFalse(report.contains("wrong"))
    }

    @Test fun checksTheAdjacentDateWhenTheCrashCrossesMidnight() {
        val late = GameNativeExit(3098, LocalDateTime.parse("2026-12-11T23:59:59"))
        val saved = "Timestamp: 2026-12-11 23:59:58.003\n$identity\nCause: midnight assertion"
        val report = collect("", saved, late, requiredDay = "2026-12-12")
        assertTrue(report.contains("midnight assertion"))
    }

    private fun collect(buffer: String, saved: String, exit: GameNativeExit = crash, requiredDay: String = ""): String {
        val path = "src/main/assets/game-crash-excerpt.sh"
        val filter = sequenceOf(File(path), File("app/$path")).first { it.isFile }.readText()
        val stubs = """
            logcat() { printf '%s\n' "${'$'}BUFFER"; }
            dumpsys() {
                [ -z "${'$'}DAY" ] || [ "${'$'}5" = "${'$'}DAY" ] || return 0
                printf '%s\n' "${'$'}SAVED"
            }
        """.trimIndent()
        val command = ProcessBuilder("sh", "-c", stubs + "\n" + exit.excerptCommand(filter))
        command.environment().putAll(mapOf("BUFFER" to buffer, "SAVED" to saved, "DAY" to requiredDay))
        val process = command.redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        assertEquals(output, 0, process.waitFor())
        return output
    }
}
