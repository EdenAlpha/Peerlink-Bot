package com.peerlink.app.godmode.shizuku

import android.Manifest.permission.WRITE_SECURE_SETTINGS
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import com.peerlink.app.core.AppState
import com.peerlink.app.godmode.AdbConnectClient
import com.peerlink.app.godmode.PrimeClient
import io.github.muntashirakon.adb.AdbPairingRequiredException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.ConnectException
import javax.net.ssl.SSLProtocolException

class PrimeShizukuBootstrapEngine(private val context: Context) {
    private companion object {
        val launchLock = Mutex()
    }

    sealed class Result {
        data class Success(val port: Int) : Result()
        data class Failure(val reason: String, val throwable: Throwable? = null,
                           val pairingRejectedPort: Int = 0) : Result()
    }

    suspend fun start(
        needBootstrap: Boolean,
        cachedPort: Int = 0,
        discoverTimeoutMs: Long = 12_000L,
        advertisedPorts: StateFlow<Int>? = null,
        configureDebugging: Boolean = true,
        onStage: (String) -> Unit = {},
    ): Result = withContext(Dispatchers.IO) {
        launchLock.withLock {
            if (PrimeClient.isAlive(timeoutMs = 350)) return@withLock Result.Success(0)
            startWithDebugging(needBootstrap, cachedPort, discoverTimeoutMs, advertisedPorts, configureDebugging, onStage)
        }
    }

    private suspend fun startWithDebugging(
        needBootstrap: Boolean, cachedPort: Int, discoverTimeoutMs: Long, advertisedPorts: StateFlow<Int>?,
        configureDebugging: Boolean, onStage: (String) -> Unit,
    ): Result {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return Result.Failure("Wireless debugging requires Android 11 or later")
        }
        var stage = "Finding this phone's Wireless debugging connection"
        fun report(value: String) { stage = value; onStage(value) }
        if (needBootstrap) AppState.appendLog("[PRIME-ADB] first-time bootstrap start")
        return try {
            withTimeoutOrNull(maxOf(45_000L, discoverTimeoutMs + 25_000L)) {
                if (configureDebugging && context.checkSelfPermission(WRITE_SECURE_SETTINGS) ==
                    PackageManager.PERMISSION_GRANTED) {
                    runCatching {
                        val cr = context.contentResolver
                        Settings.Global.putInt(cr, "adb_wifi_enabled", 1)
                        Settings.Global.putInt(cr, Settings.Global.ADB_ENABLED, 1)
                        Settings.Global.putLong(cr, "adb_allowed_connection_time", 0L)
                    }
                }
                val wifiEnabled = Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1
                val candidate = advertisedPorts?.value ?: cachedPort
                if (!wifiEnabled && candidate !in 1..65535) {
                    return@withTimeoutOrNull Result.Failure(
                        "Connect to Wi-Fi and turn on Wireless debugging in Developer options."
                    )
                }
                // Shizuku never trusts a cached port: wireless debugging hands
                // out a NEW random port after every toggle/reboot, and a stale
                // port dead-ends the whole activation. Probe the cached port
                // first; on failure fall through to a fresh mDNS discovery.
                val port = when {
                    advertisedPorts != null -> {
                        report("Waiting for this phone’s Wireless debugging connection…")
                        awaitLocalDebugPort(advertisedPorts, discoverTimeoutMs, ::probeTcpPort)
                    }
                    candidate in 1..65535 && probeTcpPort(candidate) -> candidate
                    else -> discoverTlsPort(discoverTimeoutMs)
                }
                if (port !in 1..65535) {
                    return@withTimeoutOrNull Result.Failure(
                        "Android hasn't announced its connection. Keep Wi-Fi and Wireless debugging on, then retry."
                    )
                }
                report("Starting with wireless adb in port $port")
                startOnPort(port)
            } ?: if (engineAlive()) Result.Success(advertisedPorts?.value ?: cachedPort) else Result.Failure("Prime timed out: $stage. Check Wireless debugging and retry.")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            AppState.appendLog("[PRIME-ADB] ${error.javaClass.simpleName}: ${error.message}")
            if (engineAlive()) Result.Success(cachedPort)
            else Result.Failure(describeAdbError(error, stage), error)
        }
    }

    /** Cheap liveness probe: can we open a TCP socket to this local port right now? */
    private fun probeTcpPort(port: Int): Boolean {
        return try {
            java.net.Socket().use { s ->
                s.connect(java.net.InetSocketAddress("127.0.0.1", port), 800)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun discoverTlsPort(timeoutMs: Long): Int {
        val ports = Channel<Int>(Channel.CONFLATED)
        val adbMdns = PrimeShizukuAdbMdns(context, PrimeShizukuAdbMdns.TLS_CONNECT) { port ->
            if (port in 1..65535) ports.trySend(port)
        }
        adbMdns.start()
        return try {
            withTimeoutOrNull(timeoutMs) { ports.receive() } ?: 0
        } finally {
            adbMdns.stop()
            ports.close()
        }
    }

    private suspend fun startOnPort(port: Int): Result {
        val client = AdbConnectClient(context)
        return try {
            try {
                client.connect("127.0.0.1", port)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: ConnectException) {
                return Result.Failure("Cannot connect to Wireless debugging port $port: ${error.message}", error)
            } catch (error: AdbPairingRequiredException) {
                return Result.Failure("Wireless debugging declined the saved connection. Check PeerLink in Paired devices or pair this phone again.",
                    error, pairingRejectedPort = port)
            }
            AppState.appendLog("[PRIME-ADB] connect 127.0.0.1:$port")
            val outcome = client.runStarter(PrimeShizukuStarter.internalCommand(context))
            val output = outcome.output
            if (output.isNotBlank()) {
                AppState.appendLog("[PRIME-ADB] starter output:\n${output.takeLast(1_500)}")
            }
            val fatal = output.lineSequence().firstOrNull {
                it.contains("fatal:") || it.contains("CANNOT LINK EXECUTABLE")
            }
            when {
                engineAlive(if (output.contains("info: peerlink_starter exit with 0")) 25_000L else 4_000L) -> Result.Success(port)
                fatal != null -> Result.Failure("Prime starter failed: $fatal")
                outcome.complete && outcome.exitCode != null && outcome.exitCode != 0 ->
                    Result.Failure("Prime starter exited ${outcome.exitCode}")
                else -> Result.Failure(
                    if (output.isBlank()) "Prime launcher produced no starter output"
                    else "The Prime launcher ran, but its local helper did not answer"
                )
            }
        } finally {
            client.disconnect()
        }
    }

    private fun describeAdbError(error: Throwable, stage: String): String = when (error) {
        is ConnectException -> "Cannot connect to Wireless debugging: ${error.message}"
        is SSLProtocolException -> "Wireless debugging could not complete the secure connection. Retry with Wi-Fi and Wireless debugging on."
        else -> "Wireless debugging connection failed during $stage (${error.message ?: error.javaClass.simpleName})."
    }

    private suspend fun engineAlive(waitMs: Long = 4_000L): Boolean =
        withTimeoutOrNull(waitMs) {
            while (!PrimeClient.isAlive(timeoutMs = 800)) {
                delay(250L)
            }
            true
        } ?: false
}

internal suspend fun awaitLocalDebugPort(ports: StateFlow<Int>, timeoutMs: Long, listening: (Int) -> Boolean): Int =
    withTimeoutOrNull(timeoutMs) {
        var port: Int
        do {
            port = ports.first { it in 1..65535 }
            if (listening(port) && ports.value == port) break
            delay(250L)
        } while (true)
        port
    } ?: 0
