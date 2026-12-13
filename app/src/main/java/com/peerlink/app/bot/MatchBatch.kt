package com.peerlink.app.bot

/** A preference expresses intent. This is the outcome of the current room's trial. */
internal enum class BatchOutcome(val message: String) {
    CHECKING("Waiting for playable input and verified workers."),
    TESTING("Trying one worker. Checking CPU use and timing."),
    KEPT("One worker passed the CPU and timing checks."),
    SKIPPED("One worker never started. The startup checks did not pass."),
    BLOCKED("One worker is unavailable. Optional changes paused for safety."),
    RESTORED("The test ended. Normal worker settings were restored."),
    RELEASE_FAILED("PeerLink could not confirm the original settings were restored."),
    NO_TRIAL("The match ended before the single-worker test could start.");

    fun summary(balance: Boolean, media: Boolean, triedBalance: Boolean = false,
                triedMedia: Boolean = false): String {
        if (this != SKIPPED) return message
        return message + when {
            triedBalance && triedMedia -> " Balancing and media tests ran separately."
            triedBalance -> " The balancing test ran."
            triedMedia -> " The media test ran."
            balance && media -> " Balancing and media checks are available."
            balance -> " Balancing checks are available."
            media -> " Media checks are available."
            else -> " No backup checks are enabled."
        }
    }
}

internal interface BatchControl {
    // Physical pool size, last batch width, matching old names, clock Hz, summed ticks.
    fun read(game: Int): LongArray?
    fun readFailure(): String = "unknown"
    fun start(game: Int): Boolean
    fun release(): Boolean
}

internal object LocalBatch : BatchControl {
    external override fun read(game: Int): LongArray?
    external override fun readFailure(): String
    external override fun start(game: Int): Boolean
    external override fun release(): Boolean
}

/** Uses existing service samples. No callbacks, priority or timing changes on the game thread. */
internal class MatchBatch(
    private val control: BatchControl,
    private val clock: () -> Long,
    private val schedule: (Long, () -> Unit) -> Unit,
    private val journal: (String) -> Unit,
) {
    private data class Point(val at: Long, val frame: Long, val cpu: Long, val wait: Long)
    private data class Window(val ms: Long, val frames: Long, val cpu: Long, val wait: Long,
                              val ticks: Int, val late: Int, val gaps: Int, val longGaps: Int) {
        val rate get() = frames * 1000.0 / ms
        val speed get() = ticks * 1000.0 / ms
        val miss get() = late.toDouble() / ticks
        val uneven get() = longGaps.toDouble() / gaps
        val queue get() = wait.toDouble() / ms
        val cost get() = cpu.toDouble() / frames
        fun log() = "ms=$ms commands=$frames cpuMs=$cpu waitMs=$wait ticks=$ticks late=$late longGaps=$longGaps gaps=$gaps"
        operator fun plus(b: Window) = Window(ms+b.ms,frames+b.frames,cpu+b.cpu,wait+b.wait,
            ticks+b.ticks,late+b.late,gaps+b.gaps,longGaps+b.longGaps)
    }
    private var generation = 0L
    private var game = 0
    private var disabled = false
    private var active = false
    private var accepted = false
    private var timer = 0L
    private var expires = 0L
    private var last: Point? = null
    private var counters: LongArray? = null
    private var window: Window? = null
    private var normal: Window? = null
    private var workerCost = 0.0
    private var baselineWorkers = 0L

    // These budgets belong to the room, even across brief breaks in control at kickoff.
    // Never retry a mutation, a lost identity or a failed read after verification.
    @Volatile var outcome = BatchOutcome.CHECKING
        private set
    private var attempted = false
    private var verifiedOnce = false
    private var startupFailures = 0
    private var retryAfter = 0L
    private var slowBaselines = 0

    @Synchronized fun playing(tid: Int): Long {
        if (!disabled && game != tid) {
            ++generation
            reset("phase",false)
            game = tid
        }
        return generation
    }

    @Synchronized fun close() {
        ++generation
        game = 0
        reset("room_end",true)
    }

    private fun log(s: String) = journal("BOT_BATCH $s")
    private fun reset(reason: String, stop: Boolean, allowFallback: Boolean = false) {
        val restore = active
        active = false
        ++timer
        counters = null
        last = null
        window = null
        normal = null
        accepted = false
        if (stop) disabled = true
        if (restore) {
            val ok = runCatching { control.release() }.getOrDefault(false)
            if (!ok) disabled = true
            outcome = if (!ok) BatchOutcome.RELEASE_FAILED
                else if (reason == "rejected") BatchOutcome.BLOCKED else BatchOutcome.RESTORED
            log("status=restore reason=$reason verified=$ok")
        } else if (stop && reason != "room_end") {
            // A one-way handoff only. The disabled flag already prevents stale samples
            // from calling start, and a failed/uncertain write can never unlock it.
            outcome = if (allowFallback && !attempted) BatchOutcome.SKIPPED else BatchOutcome.BLOCKED
            log("status=skipped reason=$reason fallbackAllowed=${outcome == BatchOutcome.SKIPPED}")
        } else if (reason == "room_end" && outcome == BatchOutcome.CHECKING) {
            outcome = BatchOutcome.NO_TRIAL
        }
    }

    private fun watchdog(token: Long, delay: Long) {
        schedule(delay) {
            synchronized(this) {
                if (active && timer == token) {
                    val left = expires - clock()
                    if (left <= 0) reset("timeout",true)
                    else try { watchdog(token,left) } catch (_: RuntimeException) { reset("timer",true) }
                }
            }
        }
    }

    @Synchronized fun sample(token: Long, tid: Int, now: Long, frame: Long, cpu: Long, waitNs: Long?,
                             timing: String?, playing: Boolean, inputReady: Boolean = playing) {
        if (disabled || tid <= 1 || tid != game || token != generation) return
        // At kickoff canControlMatch can be true before the game accepts input.
        // Do not spend a verification attempt during that transition.
        if (!verifiedOnce && !inputReady) return reset("await_input",false)
        if (!playing || clock()-now !in 0L..400L || waitNs == null || waitNs < 0 ||
            frame <= 0 || cpu <= 0 || timing == null || (active && now >= expires))
            return reset("stale", active)
        try {
            if (now < retryAfter) return
            val point = Point(now,frame,cpu,waitNs)
            val prior = last
            last = point
            if (prior == null) {
                val first = read() ?: return
                counters = first
                log("status=baseline pool=${first[0]} width=${first[1]} oldNames=${first[2]}")
                return
            }
            val ticks = timing.substringBefore(' ').removePrefix("ticks=").toIntOrNull()
            val late = timing.substringAfter(" overBudget=", "").substringBefore(' ').toIntOrNull()
            val gaps = timing.substringAfter(" gapSamples=", "").substringBefore(' ').toIntOrNull()
            val longGaps = timing.substringAfter(" startGapsOver1p5Budget=", "").substringBefore(' ').toIntOrNull()
            val elapsed = now - prior.at
            if (elapsed !in 500L..2000L || frame <= prior.frame || cpu <= prior.cpu ||
                waitNs-prior.wait !in 0L..elapsed*1_000_000 || ticks == null || ticks !in 10..240 ||
                late == null || late !in 0..ticks ||
                gaps == null || gaps !in (ticks-1)..ticks || longGaps == null || longGaps !in 0..gaps)
                return reset("invalid",active)
            val w = Window(elapsed,frame-prior.frame,cpu-prior.cpu,(waitNs-prior.wait)/1_000_000,ticks,late,gaps,longGaps)
            val before = normal
            if (active && before != null) {
                if (w.rate < before.rate*.85 || w.speed < before.speed*.8 ||
                    w.miss > before.miss+.12 || w.uneven > before.uneven+.10 ||
                    w.queue > before.queue+.15 || w.cost > before.cost*1.15) {
                    log("status=regression ${w.log()}")
                    return reset("regression",true)
                }
                expires = now + 3000
            }
            val sum = window?.plus(w) ?: w
            window = sum
            if (sum.ms < 3700) return
            val prev = counters ?: return reset("missing",true)
            val current = read() ?: return
            if (prev[0] != current[0] || prev[3] != current[3] || prev[4] > current[4] ||
                current[4]-prev[4] > sum.ms * current[0] * current[3] / 1000 + current[0] ||
                clock()-now !in 0L..450L) return reset("counter_change",true)
            counters = current
            window = null
            val workerMs = (current[4]-prev[4])*1000/current[3]
            if (workerMs > sum.cpu + current[0]*1000/current[3]) return reset("inconsistent",true)
            if (!active) {
                if (current[1] == 1L || workerMs <= 0)
                    return reset("baseline_ineligible",true)
                if (sum.rate < 20 || sum.speed < 40) {
                    // Wait for a fresh complete window. Do not start on a slow baseline
                    // or include any of that interval in a later CPU comparison.
                    if (++slowBaselines >= 3) return reset("baseline_slow",true,allowFallback = true)
                    log("status=deferred reason=baseline_slow attempt=$slowBaselines ${sum.log()}")
                    return
                }
                baselineWorkers = workerMs
                workerCost = workerMs.toDouble()/sum.frames
                normal = sum
                attempted = true
                active = true // Also clean up on a failure between native start and timer setup.
                if (!control.start(game)) return reset("rejected",true)
                outcome = BatchOutcome.TESTING
                expires = now+3000
                watchdog(++timer,3000)
                log("status=start target=1 priorWidth=${current[1]} workerMs=$workerMs ${sum.log()}")
                return
            }
            if (before == null || current[1] != 1L) return reset("unconfirmed",true)
            // Compare per advancing command, so falling behind cannot look like a CPU saving.
            val fewer = workerMs.toDouble()/sum.frames <= workerCost*.90 && sum.cost <= before.cost*.97
            val stable = sum.rate >= before.rate*.96 && sum.speed >= before.speed*.95 &&
                sum.miss <= before.miss+.01 && sum.uneven <= before.uneven+.01 &&
                sum.queue <= before.queue+.025
            val maintain = sum.rate >= before.rate*.91 && sum.speed >= before.speed*.90 &&
                sum.miss <= before.miss+.04 && sum.uneven <= before.uneven+.025 &&
                sum.queue <= before.queue+.07 && sum.cost <= before.cost &&
                workerMs.toDouble()/sum.frames <= workerCost
            val keep = if (accepted) maintain else fewer && stable
            log("status=review confirmedWidth=1 keep=$keep first=${!accepted} workerMs=$workerMs " +
                "baselineWorkerMs=$baselineWorkers ${sum.log()}")
            if (!keep) return reset("no_gain",true)
            accepted = true
            outcome = BatchOutcome.KEPT
        } catch (_: LinkageError) {
            reset("unsupported",true)
        } catch (_: RuntimeException) {
            reset("error",true)
        }
    }

    private fun read(): LongArray? {
        val c = control.read(game)
        if (c == null) {
            val reason = control.readFailure()
            val pending = when (reason) {
                "owner_pending", "id_pending", "first_job_pending", "renderer_pending", "task_read" -> true
                else -> false
            }
            if (!verifiedOnce && !active && pending && ++startupFailures < 4) {
                reset("pending",false)
                retryAfter = clock() + 1500L
                log("status=deferred reason=$reason attempt=$startupFailures")
            } else {
                // The other modes have independent checks. Never hand off on a foreign
                // owner, an unsupported engine, a changed identity or an unknown error.
                val independent = pending || reason == "pool_layout" || reason == "image_check"
                reset("unverified_pool detail=$reason",true,allowFallback = independent && !verifiedOnce)
            }
            return null
        }
        if (c.size != 5 || c[0] !in 2L..16L || c[1] !in 1..c[0] ||
            c[2] !in 0..c[0] || c[3] !in 1L..100000L || c[4] < 0) {
            reset("unverified_pool",true)
            return null
        }
        verifiedOnce = true
        return c
    }
}
