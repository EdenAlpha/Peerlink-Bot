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
    @Volatile private var requestId = 0L
    private var selectedTid = 0
    @Volatile private var efficient = false
    fun allowEfficiency(enabled: Boolean) { efficient = enabled }
    private var closed = false

    @Synchronized
    fun update(tid: Int) {
        if (closed || selectedTid == tid) return
        val request = ++requestId
        if (selectedTid > 0) nativeSelectThread(0)
        selectedTid = tid
        if (tid > 0) reporter.execute { reportFrames(tid, request) }
    }

    @Synchronized
    fun close() {
        if (closed) return
        update(0)
        closed = true
        reporter.shutdown()
    }

    @Synchronized
    private fun startSampling(tid: Int, request: Long): Long =
        if (requestId == request) nativeSelectThread(tid) else 0L

    @Synchronized
    private fun cancelSampling(request: Long) {
        if (requestId == request) nativeSelectThread(0)
    }

    private fun reportFrames(tid: Int, request: Long) {
        if (requestId != request) return
        var token = 0L
        var session: PerformanceHintManager.Session? = null
        var target = 0L
        var targetUpdatedAt = 0L
        var samplesSent = 0L
        var loggedIdle = false
        var tryEfficiency = efficient && Build.VERSION.SDK_INT >= 35
        var policy: PowerPreference? = null
        try {
            val manager = context.getSystemService(PerformanceHintManager::class.java)
            val preferredRate = manager?.preferredUpdateRateNanos ?: -1L
            if (manager == null) {
                EngineRuntime.journal("BOT_CPU_HINT status=unavailable tid=$tid reason=no_manager")
                return
            }
            var timedReport = if (Build.VERSION.SDK_INT >= 35) {
                try {
                    TimedReport()
                } catch (_: LinkageError) {
                    null
                }
            } else null
            val work = LongArray(3)
            val tids = intArrayOf(tid)
            token = startSampling(tid, request)
            if (token == 0L) return
            while (requestId == request) {
                val result = nativeWaitForWork(token, work)
                if (result == STOPPED || requestId != request) break
                if (result == IDLE) {
                    if (session != null) {
                        session.close()
                        session = null
                        policy = null
                        EngineRuntime.journal("BOT_CPU_HINT status=idle tid=$tid samplesSent=$samplesSent")
                    } else if (!loggedIdle) {
                        loggedIdle = true
                        EngineRuntime.journal("BOT_CPU_HINT status=waiting_for_engine_timing tid=$tid")
                    }
                    continue
                }
                val (start, elapsed, budget) = work
                val now = System.nanoTime()
                val expiry = start + elapsed + maxOf(budget * 4, 250_000_000L)
                if (now > expiry) continue
                if (session == null) {
                    session = manager.createHintSession(tids, budget)
                    if (session == null) {
                        EngineRuntime.journal("BOT_CPU_HINT status=unavailable tid=$tid reason=session_rejected preferredUpdateNs=$preferredRate")
                        break
                    }
                    if (tryEfficiency) policy = PowerPreference()
                    target = budget
                    targetUpdatedAt = now
                    EngineRuntime.journal("BOT_CPU_HINT status=session_open tid=$tid targetNs=$target " +
                        "preferredUpdateNs=$preferredRate")
                }
                if (requestId != request) break
                // UE can smooth its frame cap every tick. Small fluctuations
                // should not keep resetting Android's reporting batches.
                if (abs(target - budget) >= target / 20 && now - targetUpdatedAt >= 250_000_000L) {
                    session.updateTargetWorkDuration(budget)
                    target = budget
                    targetUpdatedAt = now
                }
                if (requestId != request) break
                // Session creation and target changes can take long enough for
                // a previously fresh measurement to expire.
                if (System.nanoTime() > expiry) continue
                if (timedReport != null) {
                    try {
                        timedReport.send(session, start, elapsed)
                    } catch (_: LinkageError) {
                        // API 35's WorkDuration overload is feature-flagged.
                        // The scalar API has been public since Android 12.
                        timedReport = null
                        EngineRuntime.journal("BOT_CPU_HINT status=scalar_fallback tid=$tid")
                        if (requestId != request) break
                        if (System.nanoTime() > expiry) continue
                        session.reportActualWorkDuration(elapsed)
                    }
                } else {
                    session.reportActualWorkDuration(elapsed)
                }
                // Always deliver the real measurement first. A failed preference call
                // must not disable performance reporting on a vendor implementation.
                if (Build.VERSION.SDK_INT >= 35 && policy != null && requestId == request) {
                    val change = policy.sample(start, elapsed, budget)
                    if (change != null) {
                        val accepted = try {
                            session.setPreferPowerEfficiency(change)
                            true
                        } catch (_: RuntimeException) {
                            false
                        } catch (_: LinkageError) {
                            false
                        }
                        EngineRuntime.journal("BOT_CPU_HINT efficiency=$change callSucceeded=$accepted")
                        if (!accepted || !change) {
                            policy = null
                            tryEfficiency = false
                            // On failure restoring normal scheduling, close the old
                            // session and resume regular reporting on the next sample.
                            if (!accepted) {
                                session.close()
                                session = null
                            }
                        }
                    }
                }
                if (++samplesSent == 1L) {
                    EngineRuntime.journal("BOT_CPU_HINT status=sample_sent tid=$tid targetNs=$target actualNs=$elapsed")
                }
            }
        } catch (error: RuntimeException) {
            EngineRuntime.journal("BOT_CPU_HINT status=failed tid=$tid error=${error.javaClass.simpleName}")
        } catch (error: LinkageError) {
            EngineRuntime.journal("BOT_CPU_HINT status=unavailable tid=$tid error=${error.javaClass.simpleName}")
        } finally {
            if (token != 0L) cancelSampling(request)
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
