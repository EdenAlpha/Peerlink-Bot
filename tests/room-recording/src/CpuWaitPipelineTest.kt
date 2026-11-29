package com.peerlink.app.bot

import android.app.Application
import android.content.Context
import android.os.HandlerThread
import android.os.Messenger
import android.os.Process
import com.peerlink.app.core.AppState
import java.io.File
import java.util.Collections
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowProcess
import org.robolectric.util.ReflectionHelpers

@Implements(className = "com.peerlink.app.godmode.PrimeClient", isInAndroidSdk = false)
class CpuWaitPrimeConnectionShadow {
    companion object {
        val requests = Collections.synchronizedList(mutableListOf<String>())
    }

    @Implementation(methodName = "executeQuiet\$app_debug")
    fun execute(command: String, timeoutMs: Int): String? {
        requests.add(command)
        return "CPU_SAMPLE phase=interval bootSeconds=500.90\nCPU_TOP_SAMPLES=3\n__PEERLINK_EXIT__=0"
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, instrumentedPackages = ["com.peerlink.app.godmode"],
    shadows = [CpuWaitPrimeConnectionShadow::class])
@ConscryptMode(ConscryptMode.Mode.OFF)
class CpuWaitPipelineTest {
    @Test fun botSignalReachesExportWhenPrimeIsConnectedWithoutTheModeSwitch() {
        val context: Context = RuntimeEnvironment.getApplication()
        ShadowProcess.setPid(1171)
        val pid = Process.myPid()
        val started = 1700000002000L
        val report = File(context.filesDir, "bot-scheduler/cpu-$started-$pid.txt")
        report.delete()
        CpuWaitPrimeConnectionShadow.requests.clear()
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

        service.publishCpuWait(3577, "sampledBootMs=496001 waitedMs=648")
        shadowOf(replyThread.looper).idle()
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline) {
            if (report.isFile && Regex("CPU_TOP_SAMPLES=3").findAll(report.readText()).count() == 2) break
            Thread.sleep(20)
        }

        val exported = BotMatchDiagnostics.export(context).files
        assertTrue("CPU recording missing. pid=$pid files=$exported commands=${CpuWaitPrimeConnectionShadow.requests.size}",
            exported.any { it.name == report.name })
        val text = exported.single { it.name == report.name }.readText()
        assertTrue(text, text.contains("sampledBootMs=496001 waitedMs=648"))
        assertEquals(text, 2, Regex("CPU_TOP_SAMPLES=3").findAll(text).count())
        assertEquals(2, CpuWaitPrimeConnectionShadow.requests.size)
        assertTrue(CpuWaitPrimeConnectionShadow.requests.all { it.contains("set -- $pid 3577") })
    }
}
