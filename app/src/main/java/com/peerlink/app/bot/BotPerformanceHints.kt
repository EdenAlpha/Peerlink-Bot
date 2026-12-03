package com.peerlink.app.bot

import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager
import android.os.WorkDuration
import androidx.annotation.RequiresApi
import java.util.concurrent.Executors
import kotlin.math.abs

/** Provides Android with the original bot engine's per-frame CPU work. */
@RequiresApi(31)
internal class BotPerformanceHints(private val context: Context) {
    private val reporter = Executors.newSingleThreadExecutor { Thread(it, "bot-performance-hints") }
    @Volatile private var activeToken = 0L
    private var selectedTid = 0
    private var closed = false

    @Synchronized
    fun update(tid: Int) {
        if (closed || selectedTid == tid) return
        selectedTid = tid
        activeToken = 0L
        val token = nativeSelectThread(tid)
        if (tid > 0) {
            activeToken = token
            reporter.execute { reportFrames(tid, token) }
        }
    }

    @Synchronized
    fun close() {
        if (closed) return
        update(0)
        closed = true
        reporter.shutdown()
    }

    @Synchronized
    private fun cancelSampling(token: Long) {
        if (activeToken != token) return
        activeToken = 0
        nativeSelectThread(0)
    }

    private fun reportFrames(tid: Int, token: Long) {
        if (activeToken != token) return
        var session: PerformanceHintManager.Session? = null
        var target = 0L
        var targetUpdatedAt = 0L
        var samplesSent = 0L
        var loggedIdle = false
        try {
            val manager = context.getSystemService(PerformanceHintManager::class.java)
            val preferredRate = manager?.preferredUpdateRateNanos ?: -1L
            if (manager == null || preferredRate <= 0) {
                EngineRuntime.journal("BOT_CPU_HINT status=unavailable tid=$tid reason=no_device_session")
                return
            }
            val timedReport = if (Build.VERSION.SDK_INT >= 35) TimedReport() else null
            val work = LongArray(3)
            val tids = intArrayOf(tid)
            while (activeToken == token) {
                val result = nativeWaitForWork(token, work)
                if (result == STOPPED || activeToken != token) break
                if (result == IDLE) {
                    if (session != null) {
                        session.close()
                        session = null
                        EngineRuntime.journal("BOT_CPU_HINT status=idle tid=$tid samplesSent=$samplesSent")
                    } else if (!loggedIdle) {
                        loggedIdle = true
                        EngineRuntime.journal("BOT_CPU_HINT status=waiting_for_engine_timing tid=$tid")
                    }
                    continue
                }
                val (start, elapsed, budget) = work
                val now = System.nanoTime()
                if (now - start - elapsed > maxOf(budget * 4, 250_000_000L)) continue
                if (session == null) {
                    session = manager.createHintSession(tids, budget)
                    if (session == null) {
                        EngineRuntime.journal("BOT_CPU_HINT status=unavailable tid=$tid reason=session_rejected")
                        break
                    }
                    target = budget
                    targetUpdatedAt = now
                    EngineRuntime.journal("BOT_CPU_HINT status=session_open tid=$tid targetNs=$target " +
                        "preferredUpdateNs=$preferredRate")
                }
                if (activeToken != token) break
                // UE can smooth its frame cap every tick. Small fluctuations
                // should not keep resetting Android's reporting batches.
                if (abs(target - budget) >= target / 20 && now - targetUpdatedAt >= 250_000_000L) {
                    session.updateTargetWorkDuration(budget)
                    target = budget
                    targetUpdatedAt = now
                }
                if (activeToken != token) break
                if (timedReport != null) timedReport.send(session, start, elapsed)
                else session.reportActualWorkDuration(elapsed)
                if (++samplesSent == 1L) {
                    EngineRuntime.journal("BOT_CPU_HINT status=sample_sent tid=$tid targetNs=$target actualNs=$elapsed")
                }
            }
        } catch (error: RuntimeException) {
            EngineRuntime.journal("BOT_CPU_HINT status=failed tid=$tid error=${error.javaClass.simpleName}")
        } finally {
            cancelSampling(token)
            runCatching { session?.close() }
            if (samplesSent > 0) EngineRuntime.journal("BOT_CPU_HINT status=closed tid=$tid samplesSent=$samplesSent")
        }
    }

    @RequiresApi(35)
    private class TimedReport {
        private val duration = WorkDuration()
        fun send(session: PerformanceHintManager.Session, start: Long, elapsed: Long) {
            // The bot uses NullDrv. Report the elapsed CPU-only work period,
            // including waits within the tick, as prescribed by WorkDuration.
            duration.setWorkPeriodStartTimestampNanos(start)
            duration.setActualTotalDurationNanos(elapsed)
            duration.setActualCpuDurationNanos(elapsed)
            duration.setActualGpuDurationNanos(0)
            session.reportActualWorkDuration(duration)
        }
    }

    private external fun nativeSelectThread(tid: Int): Long
    private external fun nativeWaitForWork(token: Long, sample: LongArray): Int

    private companion object {
        const val STOPPED = 0
        const val IDLE = 2
    }
}
