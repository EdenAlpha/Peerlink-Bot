package com.peerlink.app.bot

/** The backend can only adjust the matched worker group in its own process. */
internal interface BotWorkers {
    fun counters(game: Int, discover: Boolean, active: Boolean): LongArray?
    fun equalize(game: Int): Boolean
    fun restore(): Boolean
}

internal object LocalBotWorkers : BotWorkers {
    external override fun counters(game: Int, discover: Boolean, active: Boolean): LongArray?
    external override fun equalize(game: Int): Boolean
    external override fun restore(): Boolean
}

/** A bounded scheduling experiment. No polling, clock changes or skipped work
 * on the simulation thread. All counters come from the existing service sampler. */
internal class MatchWorkerBalance(
    private val workers: BotWorkers,
    private val clock: () -> Long,
    private val schedule: (Long, () -> Unit) -> Unit,
    private val journal: (String) -> Unit,
) {
    private data class Point(val at: Long, val frame: Long, val wait: Long, val process: Long)
    private data class Window(val ms: Long, val frames: Long, val waitMs: Long,
                              val processMs: Long, val ticks: Int, val late: Int) {
        val rate get() = frames * 1000.0 / ms
        val stepRate get() = ticks * 1000.0 / ms
        val miss get() = late.toDouble() / ticks
        val queued get() = waitMs.toDouble() / ms
        val cpuPerFrame get() = processMs.toDouble() / frames
        operator fun plus(b: Window) = Window(ms + b.ms, frames + b.frames, waitMs + b.waitMs,
            processMs + b.processMs, ticks + b.ticks, late + b.late)
        fun info() = "ms=$ms frames=$frames waitMs=$waitMs processMs=$processMs ticks=$ticks late=$late"
    }

    @Volatile private var game = 0
    @Volatile private var generation = 0L
    private var previous: Point? = null
    private var firstSlow: Window? = null
    private var baseline: Window? = null
    private var trial: Window? = null
    private var workersBefore: LongArray? = null
    private var knownGame = 0
    private var closed = false
    private var active = false
    private var disabled = false
    private var trials = 0
    private var trialStarted = 0L
    private var expires = 0L
    private var cooldown = 0L
    private var timer = 0L

    /** A delayed reading must never arm the next period of play. */
    fun playing(tid: Int): Long {
        if (tid != game) synchronized(this) {
            if (tid != game && !closed) {
                ++generation
                game = tid
                reset("play_changed")
            }
        }
        return generation
    }

    @Synchronized fun close() {
        closed = true
        ++generation
        game = 0
        reset("room_ended")
    }

    private fun log(text: String) = journal("BOT_WORKERS $text")
    private fun reset(reason: String, abandon: Boolean = false) {
        previous = null
        firstSlow = null
        workersBefore = null
        baseline = null
        trial = null
        if (abandon) disabled = true
        if (!active) return
        ++timer
        active = !runCatching { workers.restore() }.getOrDefault(false)
        cooldown = clock() + 10_000
        log("status=restore reason=$reason verified=${!active} disabled=$disabled")
        if (active) {
            disabled = true
            watchdog(++timer, 1_000, 2)
        }
    }

    // Independent of the sampler. A delayed or missing sample cannot keep a trial running.
    private fun watchdog(token: Long, delay: Long, retries: Int = 0) {
        schedule(delay) {
            synchronized(this) {
                if (timer != token || !active) return@synchronized
                if (retries > 0) {
                    active = !runCatching { workers.restore() }.getOrDefault(false)
                    log("status=restore_retry verified=${!active}")
                    if (active && retries > 1) watchdog(token, 1_000, retries - 1)
                } else {
                    val left = expires - clock()
                    if (left > 0) watchdog(token, left) else reset("expired", true)
                }
            }
        }
    }

    @Synchronized fun sample(token: Long, tid: Int, now: Long, frame: Long, waitNs: Long?,
                             processMs: Long, timing: String?, live: Boolean) {
        if (closed || disabled || token != generation || tid != game || game <= 0) return
        if (!live || clock() - now !in 0..400L || waitNs == null || waitNs < 0 || timing == null) {
            reset("no_live_sample")
            return
        }
        val prior = previous
        previous = Point(now, frame, waitNs, processMs)
        if (prior == null) return
        val elapsed = now - prior.at
        val ticks = timing.substringBefore(' ').removePrefix("ticks=").toIntOrNull()
        val late = timing.substringAfter(" overBudget=", "").substringBefore(' ').toIntOrNull()
        if (elapsed !in 500L..2_000L || frame <= prior.frame || processMs <= prior.process ||
            waitNs < prior.wait || waitNs - prior.wait > elapsed * 1_000_000 ||
            ticks == null || ticks !in 10..500 || late == null || late !in 0..ticks) {
            reset("invalid_sample")
            return
        }
        val w = Window(elapsed, frame - prior.frame, (waitNs - prior.wait) / 1_000_000,
            processMs - prior.process, ticks, late)
        try {
            if (active) review(now, w) else if (now >= cooldown && trials < 3) consider(now, w)
        } catch (_: LinkageError) {
            reset("unsupported", true)
            log("status=unavailable")
        } catch (e: RuntimeException) {
            reset("error", true)
            log("status=unavailable error=${e.javaClass.simpleName}")
        }
    }

    private fun consider(now: Long, w: Window) {
        // Ignore menu/loading, one-off spikes, and high waits with on-time work.
        if (w.queued < 0.18 || w.miss < 0.20 || w.rate < 20.0) {
            workersBefore = null
            firstSlow = null
            return
        }
        val counters = workers.counters(game, knownGame != game, false)
        if (counters == null || counters.size != 9 || counters[0] !in 1..100_000L) {
            disabled = true
            log("status=unchanged reason=no_verified_group tid=$game")
            return
        }
        knownGame = game
        val last = workersBefore
        val first = firstSlow
        workersBefore = counters
        firstSlow = w
        if (first == null || last == null || counters[0] != last[0]) return
        val costs = (1..8).map { counters[it] - last[it] }
        val workerMs = costs.sum() * 1000 / counters[0]
        // A whole group doing similar amounts of work on a busy phone.
        if (costs.min() <= 0 || costs.max() > costs.min() * 3 || workerMs < w.ms / 2 ||
            workerMs > w.processMs + 100 || clock() - now !in 0..400L) return
        baseline = first + w
        active = true // Even a partially applied change must go through restoration.
        if (!workers.equalize(game)) {
            reset("rejected", true)
            return
        }
        ++trials
        trialStarted = now
        expires = now + 3_000
        watchdog(++timer, 3_000)
        log("status=trial tid=$game workers=8 fromNice=-20 toNice=-16 groupLastMs=$workerMs " +
            "attempt=$trials ${baseline?.info()}")
    }

    private fun review(now: Long, w: Window) {
        val before = baseline ?: return reset("no_baseline", true)
        if (now >= expires || workers.counters(game, false, true) == null)
            return reset("verification_failed", true)
        // Fewer missed deadlines do not count as a win if the game advances
        // more slowly, or the process burns substantially more CPU per command.
        if (w.rate < before.rate * 0.90 || w.stepRate < before.stepRate * 0.90 ||
            w.miss > before.miss + 0.10 ||
            w.queued > before.queued + 0.10 || w.cpuPerFrame > before.cpuPerFrame * 1.15) {
            log("status=regression ${w.info()}")
            return reset("regression", true)
        }
        val first = trial
        if (first != null) {
            val pair = first + w
            trial = null
            val better = pair.miss <= before.miss * 0.85 && pair.queued < before.queued &&
                pair.rate >= before.rate * 0.95 && pair.stepRate >= before.stepRate * 0.95 &&
                pair.cpuPerFrame <= before.cpuPerFrame * 1.05
            log("status=review improved=$better ${pair.info()}")
            if (!better) return reset("no_gain", true)
        } else trial = w
        if (now - trialStarted >= 12_000L) return reset("trial_limit")
        expires = minOf(now + 3_000, trialStarted + 12_500)
    }
}
