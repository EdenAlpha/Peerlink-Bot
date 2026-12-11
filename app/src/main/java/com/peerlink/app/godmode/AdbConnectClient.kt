package com.peerlink.app.godmode

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/** A single authenticated ADB connection, with bounded, cancellable operations. */
class AdbConnectClient(context: Context) {
    private val manager = PeerLinkAdbManager(context)

    suspend fun connect(host: String, port: Int) {
        withTimeoutOrNull(8_000L) {
            runInterruptible(Dispatchers.IO) {
                if (!manager.connect(host, port) || !manager.isConnected) {
                    throw java.io.IOException("ADB handshake was not accepted on $host:$port")
                }
            }
        } ?: throw SocketTimeoutException("Wireless debugging did not complete the connection in 8 seconds")
    }

    suspend fun shell(command: String): String? = withTimeoutOrNull(8_000L) {
        runInterruptible(Dispatchers.IO) {
            val marker = "__PL_ADB_${UUID.randomUUID().toString().replace("-", "")}__"
            val wrapped = "( $command ); __pl_rc=\$?; printf '\\n${marker}%s\\n' \"${'$'}__pl_rc\""
            manager.openStream("shell:$wrapped").use { stream ->
                PrimeAdbShellReader.read(stream.openInputStream().reader(), marker)
            }
        }
    }

    suspend fun runStarter(command: String): PrimeAdbShellReader.Outcome {
        val marker = "__PL_ADB_${UUID.randomUUID().toString().replace("-", "")}__"
        val wrapped = "( $command ); __pl_rc=\$?; printf '\\n${marker}%s\\n' \"${'$'}__pl_rc\""
        val sink = StringBuilder()
        val outcome = AtomicReference<PrimeAdbShellReader.Outcome?>(null)
        return try {
            withTimeoutOrNull(15_000L) {
                runInterruptible(Dispatchers.IO) {
                    manager.openStream("shell:$wrapped").use { stream ->
                        PrimeAdbShellReader.readOutcome(stream.openInputStream().reader(), marker, sink = sink)
                            .also { outcome.set(it) }
                    }
                }
            } ?: (outcome.get() ?: PrimeAdbShellReader.Outcome(sink.toString().trim(), null, complete = false))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            outcome.get() ?: PrimeAdbShellReader.Outcome(sink.toString().trim(), null, complete = false)
        }
    }

    fun disconnect() {
        try { manager.disconnect() } catch (_: Exception) {
            Log.w("AdbConnectClient", "ADB connection cleanup failed")
        }
    }
}
