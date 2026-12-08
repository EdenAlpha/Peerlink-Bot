package com.peerlink.app.godmode

import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import android.system.Os
import androidx.annotation.Keep
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.lang.reflect.Array as ReflectArray
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/** Temporarily require a secure VPN for the other app UIDs in the match user. */
@Keep
internal object PrimeMatchNetwork {
    const val COMMAND = "__match_network__ "
    private val directory = File("/data/local/tmp/peerlink-match-network-v1")
    private val state = File(directory, "hold")
    private val validId = Regex("[0-9]{13}-[a-f0-9]{12}")
    private val uidRange = Regex("\\buidrange (\\d+)-(\\d+)\\b")
    private data class SavedHold(val hold: Hold, val bootCount: Int)

    private data class Hold(val id: String, val gameUid: Int, val peerUid: Int) {
        init {
            require(validId.matches(id) && gameUid != peerUid)
            require(gameUid >= 10_000 && gameUid / 100_000 == peerUid / 100_000)
            require(gameUid % 100_000 in 10_000..19_999 && peerUid % 100_000 in 10_000..19_999)
        }

        val ranges: List<IntRange>
            get() {
                val base = gameUid / 100_000 * 100_000
                val smaller = minOf(gameUid, peerUid)
                val larger = maxOf(gameUid, peerUid)
                return listOf((base + 10_000) until smaller, (smaller + 1) until larger,
                    (larger + 1)..(base + 99_999)).filterNot { it.isEmpty() }
            }

        fun active(): Boolean {
            val room = File("/data/local/tmp/peerlink-room-quiet-$id")
            if (!File(room, "pre-kickoff").isFile || File(room, "stop").exists()) return false
            val expiry = runCatching { File(room, "until").readText().trim().toLong() }.getOrNull()
            return expiry != null && expiry > SystemClock.elapsedRealtime() / 1000
        }
    }

    fun command(command: String): String = try {
        val args = command.trim().split(' ')
        when {
            args.size == 4 && args[0] == "start" -> start(Hold(args[1], args[2].toInt(), args[3].toInt()))
            args.size == 2 && args[0] == "stop" && validId.matches(args[1]) -> stop(args[1])
            args == listOf("recover") -> stop(null)
            else -> "Match internet unavailable: invalid request"
        }
    } catch (error: Exception) {
        val cause = error.cause ?: error
        "Match internet unavailable: ${cause.message ?: cause.javaClass.simpleName}"
    }

    @JvmStatic fun main(args: Array<String>) {
        if (args.size == 2 && args[0] == "stop" && validId.matches(args[1])) println(command(args.joinToString(" ")))
    }

    fun onServerStart() {
        if (!state.isFile) return
        val saved = runCatching { readHold() }.getOrNull() ?: return
        if (!command("recover").startsWith("Match internet restored")) watch(saved.hold)
    }

    private fun start(hold: Hold): String = locked {
        check(hold.active()) { "match lease expired" }
        check(!File("/data/local/tmp/peerlink-room-quiet-${hold.id}/playing").exists()) { "kickoff already began" }
        check(readHold() == null) { "an earlier network hold is still pending" }
        check((rules("-4") + rules("-6")).none { rule -> hold.ranges.any { overlaps(it, rule) } }) {
            "Android already has a VPN block for these app IDs"
        }
        val api = Router()
        val bootCount = bootCount()
        val pending = File(directory, "hold.new")
        FileOutputStream(pending).use {
            it.write("${hold.id} ${hold.gameUid} ${hold.peerUid} $bootCount\n".toByteArray())
            it.fd.sync()
        }
        check(pending.renameTo(state)) { "could not save network recovery" }
        watch(hold)
        try {
            api.requireVpn(true, hold.ranges)
            check(awaitRules { family -> family.containsAll(hold.ranges) }) {
                "Android did not confirm both IPv4 and IPv6 restrictions"
            }
            check(hold.active()) { "match ended during network setup" }
            "Match internet held for other app IDs on IPv4 and IPv6"
        } catch (failure: Exception) {
            runCatching { restore(hold, api) }
            throw failure
        }
    }

    private fun watch(hold: Hold) {
        Thread({
            while (state.isFile) {
                Thread.sleep(2_000)
                val current = runCatching { readHold()?.hold }.getOrNull()
                if (current != hold) break
                if (!hold.active()) command("stop ${hold.id}")
            }
        }, "prime-match-internet").apply { isDaemon = true; start() }
    }

    private fun stop(id: String?): String {
        if (!state.isFile) return "Match internet already restored"
        return locked {
            val saved = readHold() ?: return@locked "Match internet already restored"
            if (saved.bootCount != bootCount()) {
                check(state.delete()) { "could not clear network recovery from an earlier boot" }
                return@locked "Match internet restored by Android restart"
            }
            val hold = saved.hold
            if (id != null && hold.id != id || id == null && hold.active()) {
                return@locked "Another match owns the internet hold"
            }
            restore(hold, Router())
        }
    }

    private fun restore(hold: Hold, api: Router): String {
        // Separate the requests so a missing range cannot prevent removal of
        // the others if Android applied only part of the original request.
        for (range in hold.ranges) api.requireVpn(false, listOf(range))
        check(awaitRules { family -> hold.ranges.none(family::contains) }) { "network restoration pending" }
        check(state.delete()) { "could not clear network recovery" }
        return "Match internet restored"
    }

    private fun readHold(): SavedHold? {
        if (!state.exists()) return null
        val fields = state.readText().trim().split(' ')
        check(fields.size == 4) { "invalid network recovery record" }
        return SavedHold(Hold(fields[0], fields[1].toInt(), fields[2].toInt()), fields[3].toInt())
    }

    @Synchronized private fun <T> locked(action: () -> T): T {
        check(Process.myUid() == 2000 && android.os.Build.VERSION.SDK_INT >= 33) { "Android shell network control unavailable" }
        if (!directory.exists()) check(directory.mkdir()) { "could not create network recovery directory" }
        check(!Files.isSymbolicLink(directory.toPath()) && Os.stat(directory.path).st_uid == Process.myUid())
        Os.chmod(directory.path, 448)
        RandomAccessFile(File(directory, "lock"), "rw").use { file ->
            val lock = file.channel.tryLock() ?: error("network hold is busy")
            lock.use { return action() }
        }
    }

    private fun overlaps(a: IntRange, b: IntRange) = a.first <= b.last && b.first <= a.last

    private fun awaitRules(check: (Set<IntRange>) -> Boolean): Boolean {
        repeat(5) {
            if (check(rules("-4")) && check(rules("-6"))) return true
            Thread.sleep(80)
        }
        return false
    }

    private fun bootCount(): Int = readAndroid("/system/bin/settings", "get", "global", "boot_count").trim().toInt()

    private fun rules(family: String): Set<IntRange> =
        readAndroid("/system/bin/ip", family, "rule", "show").lineSequence().filter { " prohibit" in it }.map { line ->
            val fields = uidRange.find(line)?.groupValues ?: error("Android already has a system network block")
            fields[1].toInt()..fields[2].toInt()
        }.toSet()

    private fun readAndroid(vararg args: String): String {
        val child = ProcessBuilder(*args).redirectErrorStream(true).start()
        if (!child.waitFor(1, TimeUnit.SECONDS)) {
            child.destroyForcibly()
            error("Android network check timed out")
        }
        check(child.exitValue() == 0) { "Android would not return network state" }
        return child.inputStream.bufferedReader().use { it.readText() }
    }

    private class Router {
        private val rangeClass = Class.forName("android.net.UidRange")
        private val rangeConstructor = rangeClass.getConstructor(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        private val manager = Class.forName("android.os.ServiceManager")
        private val binder = manager.getMethod("getService", String::class.java).invoke(null, "connectivity") as IBinder
        private val service = Class.forName("android.net.IConnectivityManager\$Stub")
            .getMethod("asInterface", IBinder::class.java).invoke(null, binder)
        private val update = Class.forName("android.net.IConnectivityManager").getMethod(
            "setRequireVpnForUids", Boolean::class.javaPrimitiveType, ReflectArray.newInstance(rangeClass, 0).javaClass,
        )

        fun requireVpn(block: Boolean, ranges: List<IntRange>) {
            val array = ReflectArray.newInstance(rangeClass, ranges.size)
            for ((index, range) in ranges.withIndex()) {
                ReflectArray.set(array, index, rangeConstructor.newInstance(range.first, range.last))
            }
            update.invoke(service, block, array)
        }
    }
}
