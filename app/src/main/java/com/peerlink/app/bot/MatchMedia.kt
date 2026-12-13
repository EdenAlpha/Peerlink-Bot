package com.peerlink.app.bot

/**
 * Compare total bot process CPU for comparable periods of advancing play.
 * Reads the existing once-per-second samples. There is no work on the
 * simulation thread and no change to its tick rate or controller.
 */
internal class MatchMedia(
    private val control: (Boolean) -> Int,
    private val clock: () -> Long,
    private val later: (Long, () -> Unit) -> Unit,
    private val record: (String) -> Unit,
) {
    companion object {
        fun preflight(mask: Int, timing: Boolean, record: (String) -> Unit): Boolean {
            val audio = if (mask < 0) 0 else mask and 255
            val video = if (mask < 0) 0 else (mask ushr 8) and 255
            val reason = when {
                mask < 0 -> "room_not_bound"
                audio != 10 && video != 4 -> "missing_symbols"
                !timing -> "timing_unavailable"
                else -> "ready"
            }
            record("BOT_MEDIA status=preflight audio=$audio/10 video=$video/4 result=$reason")
            return reason == "ready"
        }
    }

    private data class Point(val ms: Long, val frame: Long, val cpu: Long)
    private data class Block(
        val ms: Long = 0, val frames: Long = 0, val cpu: Long = 0, val ticks: Long = 0, val late: Long = 0,
    ) {
        operator fun plus(b: Block) = Block(ms+b.ms, frames+b.frames, cpu+b.cpu, ticks+b.ticks, late+b.late)
        val stepsPerMs get() = ticks.toDouble()/ms
        val commandsPerMs get() = frames.toDouble()/ms
        val cpuPerMs get() = cpu.toDouble()/ms
        val cpuPerCommand get() = cpu.toDouble()/frames
        val cpuPerStep get() = cpu.toDouble()/ticks
        val misses get() = late.toDouble()/ticks
        fun describe() = "wallMs=$ms commands=$frames processCpuMs=$cpu ticks=$ticks late=$late"
        fun comparable(b: Block) = commandsPerMs >= b.commandsPerMs * .95 &&
            stepsPerMs >= b.stepsPerMs * .95 && misses <= b.misses + .03
        fun improves(b: Block) = comparable(b) && cpuPerCommand <= b.cpuPerCommand * .97 &&
            cpuPerStep <= b.cpuPerStep * .97 && cpuPerMs <= b.cpuPerMs * .97
        fun worse(b: Block) = commandsPerMs < b.commandsPerMs * .85 ||
            stepsPerMs < b.stepsPerMs * .85 || misses > b.misses + .12 ||
            cpuPerCommand > b.cpuPerCommand * 1.15
    }
    private var enabled = false
    private var pending = false
    private var closed = false
    private var finished = false

    // Only a terminal result can release the worker trial. A pause, the
    // second baseline or an unverified restore must never release it.
    @Synchronized fun releasedForWorkers() = finished && !enabled && !pending

    // The initial comparison measures unmodified play. A verified worker
    // trial can take its place before the first media change. Once trimming
    // starts, even a gap between comparisons must remain exclusive.
    @Synchronized fun allowWorkers(token: Long?, tid: Int, release: Boolean): Boolean {
        if (releasedForWorkers()) return true
        if (closed || token != generation || tid <= 0 || tid != activeTid ||
            attempts != 0 || enabled || pending) return false
        if (release) finish("worker_pressure")
        return true
    }

    private var deadline = 0L
    private var timer = 0L
    private var attempts = 0
    private var retryAfter = 0L
    private var settling: Block? = null
    private var comparisons = 0
    private var prior: Point? = null
    private var block = Block()
    private var baseline = Block()
    private var firstBaseline = Block()
    private var firstTrim = Block()
    @Volatile var tried = false
        private set
    private var usefulReadings = 0
    private var lastAudio = -1
    private var video = false
    private var activeTid = 0
    private var generation = 0L

    private fun log(s: String) = record("BOT_MEDIA $s")
    private fun call(on: Boolean) = try { control(on) }
        catch (_: LinkageError) { -1 } catch (_: RuntimeException) { -1 }

    @Synchronized fun playing(tid: Int): Long {
        if (!closed && activeTid != tid) {
            ++generation
            activeTid = tid
            interrupt("play_changed")
        }
        return generation
    }
    // Do not start or continue an optional A/B trial while missing deadlines.
    // A treatment already proven in two comparisons keeps its normal loss guard.
    @Synchronized fun onDeadlinePressure() {
        if (!closed && comparisons < 2) finish("deadline_pressure")
    }
    @Synchronized fun close() {
        ++generation
        activeTid = 0
        closed = true
        interrupt("room_end")
    }
    private fun interrupt(reason: String) {
        prior = null
        settling = null
        block = Block()
        baseline = Block()
        firstTrim = Block()
        firstBaseline = Block()
        comparisons = 0
        if (enabled || pending) restore(reason)
    }
    private fun restore(reason: String) {
        ++timer
        enabled = false
        pending = call(false) != 0
        log("status=restore reason=$reason verified=${!pending}")
        if (pending) {
            closed = true
            watch(timer, 1_000, 2)
        }
    }
    private fun finish(reason: String) {
        closed = true
        log("status=stopped reason=$reason")
        interrupt(reason)
        finished = true
    }
    private fun watch(id: Long, delay: Long, retries: Int = 0) {
        later(delay) {
            synchronized(this) {
                if (id != timer) return@synchronized
                if (pending && retries > 0) {
                    pending = call(false) != 0
                    log("status=retry verified=${!pending}")
                    if (pending && retries > 1) watch(id,1_000,retries-1)
                } else if (enabled) {
                    val remaining = deadline - clock()
                    if (remaining <= 0) finish("sample_timeout") else watch(id, remaining)
                }
            }
        }
    }
    private fun trim(now: Long): Boolean {
        val state = call(true)
        if (state < 0 || state and 6 == 0) {
            finish(when (state) {
                -1 -> "room_not_bound"
                -2 -> "media_control_failed"
                else -> "media_not_initialized"
            })
            return false
        }
        tried = true
        val requests = (state ushr 8) and 255
        val freed = (state ushr 16) and 255
        val alreadySilent = (state ushr 3) and 15
        val stillMixing = (state ushr 24) and 15
        val audio = state ushr 3
        val earlierSkip = state and 1 != 0
        if (freed > 0 || earlierSkip) ++usefulReadings
        if (audio != lastAudio || earlierSkip != video) {
            log("status=observed audioReady=${state and 2 != 0} videoReady=${state and 4 != 0} " +
                "withoutVoice=$freed requested=$requests videoThresholdAdjusted=$earlierSkip " +
                "alreadySilent=$alreadySilent restoredStillMixing=$stillMixing")
        }
        lastAudio = audio
        video = earlierSkip
        deadline = now + 3_500
        return true
    }
    private fun start(now: Long) {
        if (++attempts > 5) return finish("interrupted")
        enabled = true
        usefulReadings = 0
        lastAudio = -1
        video = false
        if (!trim(now)) return
        watch(++timer, 3_500)
        log("status=testing pair=${comparisons+1} attempt=$attempts")
    }

    @Synchronized fun sample(token: Long, tid: Int, now: Long, frame: Long, cpu: Long, timing: String?, live: Boolean) {
        if (closed || token != generation || tid <= 0 || tid != activeTid) return
        if (!live || clock()-now !in 0L..400L || timing == null) return interrupt("invalid_sample")
        if (enabled && now >= deadline) return finish("sample_timeout")
        if (now < retryAfter) return
        val last = prior
        prior = Point(now,frame,cpu)
        if (last == null) return
        val ticks = timing.substringBefore(' ').removePrefix("ticks=").toLongOrNull()
        val late = timing.substringAfter(" overBudget=", "").substringBefore(' ').toLongOrNull()
        val duration = now-last.ms
        if (duration !in 500L..2_000L || frame <= last.frame || cpu <= last.cpu ||
            ticks == null || ticks !in 10L..500L || late == null || late !in 0L..ticks)
            return interrupt("discontinuity")
        val interval = Block(duration,frame-last.frame,cpu-last.cpu,ticks,late)
        if (interval.commandsPerMs < .020) return interrupt("slow_or_stopped")
        block += interval
        if (enabled) {
            if (block.ms >= 2_000 && block.worse(baseline)) {
                log("status=early_stop ${block.describe()}")
                // Ordinary play can swing between two very different tick
                // rates. Always undo immediately. Allow one new baseline for
                // a timing swing alone, never for a CPU/command regression.
                if (comparisons == 0 && retryAfter == 0L &&
                    block.commandsPerMs >= baseline.commandsPerMs * .95 &&
                    block.cpuPerCommand <= baseline.cpuPerCommand) {
                    retryAfter = now + 15_000
                    interrupt("timing_swing")
                    return
                }
                return finish("regression")
            }
            if (!trim(now)) return
        } else if (retryAfter > 0L && comparisons == 0) {
            // After a noisy opening require two consistent, non-overlapping
            // four-second baseline readings before retrying.
            if (block.ms < 4_000) return
            val first = settling
            val second = block
            settling = second
            block = Block()
            if (first == null || second.stepsPerMs/first.stepsPerMs !in .92..1.08 ||
                second.commandsPerMs/first.commandsPerMs !in .95..1.05 ||
                kotlin.math.abs(second.misses-first.misses) > .06) return
            block = first + second
            settling = null
        }
        if (block.ms < 8_000) return
        val current = block
        block = Block()
        log("status=window trimmed=$enabled pair=${comparisons+1} ${current.describe()}")
        if (!enabled) {
            baseline = current
            start(now)
            return
        }
        if (usefulReadings < 2) return finish("no_confirmed_change")
        usefulReadings = 0
        if (comparisons == 0) {
            // Both pairs have to improve independently. Once this pair
            // fails there is no possible second result that can pass.
            if (!current.improves(baseline)) {
                log("status=comparison keep=false pairs=1 offCpuMs=${baseline.cpu} onCpuMs=${current.cpu} " +
                    "offCommands=${baseline.frames} onCommands=${current.frames}")
                return finish("first_pair_no_gain")
            }
            firstBaseline = baseline
            firstTrim = current
            comparisons = 1
            restore("second_baseline")
            return
        }
        if (comparisons == 1) {
            val off = firstBaseline + baseline
            val on = firstTrim + current
            val better = firstTrim.improves(firstBaseline) && current.improves(baseline) && on.improves(off)
            val saved = (1000 * (1 - on.cpuPerCommand/off.cpuPerCommand)).toInt()
            log("status=comparison keep=$better cpuPerCommandSavedPermille=$saved " +
                "offCpuMs=${off.cpu} onCpuMs=${on.cpu} offCommands=${off.frames} onCommands=${on.frames}")
            if (!better) return finish("no_repeatable_gain")
            comparisons = 2
            baseline = off
        } else if (!current.comparable(baseline) || current.cpuPerCommand >= baseline.cpuPerCommand ||
            current.cpuPerStep >= baseline.cpuPerStep || current.cpuPerMs >= baseline.cpuPerMs)
            finish("gain_lost")
    }
}
