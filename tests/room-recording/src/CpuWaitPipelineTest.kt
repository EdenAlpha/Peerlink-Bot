package com.peerlink.app.bot

import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.HandlerThread
import android.os.Message
import android.os.Messenger
import android.os.Process
import com.peerlink.app.core.AppState
import com.peerlink.app.godmode.PrimeAuth
import com.peerlink.app.godmode.PrimeClient
import com.peerlink.app.godmode.PrimeServer
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.Collections
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.shadows.ShadowProcess
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class CpuWaitPipelineTest {
    @Test fun gameplayHoldWaitsForTheCurrentEngineToReportPlayable() = runBlocking {
        val pid = 7301
        val host = EngineHost::class.java
        ReflectionHelpers.setStaticField(host, "enginePid", pid)
        val recipient = ReflectionHelpers.getStaticField<Messenger>(host, "replies")
        val thread = ReflectionHelpers.getStaticField<HandlerThread>(host, "replyThread")
        fun sendState(from: Int, playing: Boolean, ended: Boolean = false) {
            recipient.send(Message.obtain(null, EngineProtocol.NATIVE_STATE).apply {
                data = Bundle().apply {
                    putInt("pid", from)
                    putBoolean("playing", playing)
                    putLongArray("state", LongArray(35).apply { if (ended) this[34] = 1 })
                }
            })
            shadowOf(thread.looper).idle()
        }
        val awaiting = launch(start = CoroutineStart.UNDISPATCHED) { EngineHost.awaitGameplay(pid) }
        try {
            sendState(pid, false)
            sendState(pid + 1, true)
            sendState(pid, true, ended = true)
            yield()
            assertFalse(awaiting.isCompleted)
            sendState(pid, true)
            yield()
            assertTrue(awaiting.isCompleted)
        } finally {
            awaiting.cancel()
            ReflectionHelpers.setStaticField(host, "enginePid", 0)
        }
    }

    @Test fun botSignalReachesExportWhenPrimeIsConnectedWithoutTheModeSwitch() = verifySignal(detailed = true)

    @Test fun ordinaryRoomCollectsOnlyOneLightweightSample() = verifySignal(detailed = false)

    private fun verifySignal(detailed: Boolean) {
        val context: Context = RuntimeEnvironment.getApplication()
        BotHeapRecording.setEnabledForRooms(context, detailed)
        val windows = if (detailed) 2 else 1
        val marker = if (detailed) "CPU_TOP_SAMPLES=3" else "CPU_COUNTER_SAMPLES=2"
        val mode = if (detailed) "detailed" else "counters"
        ShadowProcess.setPid(1171)
        val pid = Process.myPid()
        val started = 1700000002000L
        val report = File(context.filesDir, "bot-scheduler/cpu-$started-$pid.txt")
        report.delete()
        PrimeClient.init(context)
        val expectedToken = PrimeAuth.token(context)
        val requests = Collections.synchronizedList(mutableListOf<JSONObject>())
        val server = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(PrimeServer.HOST, PrimeServer.PORT))
        }
        val serverThread = Thread {
            try {
                repeat(windows) {
                    server.accept().use { client ->
                        val input = client.getInputStream().bufferedReader().readLine()
                        requests.add(JSONObject(input))
                        val reply = JSONObject().put("ok", true).put("output",
                            "CPU_SAMPLE phase=interval bootSeconds=500.90\n$marker\n__PEERLINK_EXIT__=0")
                        client.getOutputStream().write((reply.toString() + "\n").toByteArray())
                        client.getOutputStream().flush()
                    }
                }
            } catch (_: java.io.IOException) { }
        }.apply {
            isDaemon = true
            start()
        }
        AppState.isGodModeActive.set(false)
        ReflectionHelpers.setStaticField(EngineHost::class.java, "context", context)
        ReflectionHelpers.setStaticField(EngineHost::class.java, "enginePid", pid)
        ReflectionHelpers.setStaticField(EngineHost::class.java, "engineStartedAt", started)
        ReflectionHelpers.setStaticField(EngineHost::class.java, "stopRequestedAt", 0L)
        ReflectionHelpers.setStaticField(EngineHost::class.java, "lastRoundEnd", null)
        ReflectionHelpers.setStaticField(EngineHost::class.java, "isReady", true)
        val recipient = ReflectionHelpers.getStaticField<Messenger>(EngineHost::class.java, "replies")
        val replyThread = ReflectionHelpers.getStaticField<HandlerThread>(EngineHost::class.java, "replyThread")
        val service = BotEngineService()
        ReflectionHelpers.setField(service, "observer", recipient)

        try {
            service.publishCpuWait(3577, "sampledBootMs=496001 waitedMs=648")
            shadowOf(replyThread.looper).idle()
            val deadline = System.nanoTime() + 5_000_000_000L
            while (System.nanoTime() < deadline) {
                if (report.isFile && Regex(marker).findAll(report.readText()).count() == windows) break
                Thread.sleep(20)
            }

            val exported = BotMatchDiagnostics.export(context).files
            assertTrue("CPU recording missing. pid=$pid files=$exported requests=${requests.size}",
                exported.any { it.name == report.name })
            val text = exported.single { it.name == report.name }.readText()
            assertTrue(text, text.contains("sampledBootMs=496001 waitedMs=648"))
            assertEquals(text, windows, Regex(marker).findAll(text).count())
            assertEquals(windows, requests.size)
            assertTrue(requests.all { it.getString("token") == expectedToken })
            fun arguments(request: JSONObject) = request.getString("cmd").substringBefore('\n').removePrefix("( ")
            assertEquals("set -- $pid 3577 topology $mode", arguments(requests.first()))
            if (detailed) assertEquals("set -- $pid 3577 detailed", arguments(requests.last()))
        } finally {
            BotHeapRecording.setEnabledForRooms(context, false)
            server.close()
            serverThread.join(1000)
            ReflectionHelpers.setStaticField(EngineHost::class.java, "isReady", false)
            ReflectionHelpers.setStaticField(EngineHost::class.java, "enginePid", 0)
            ReflectionHelpers.setStaticField(EngineHost::class.java, "context", null)
        }
    }
}
