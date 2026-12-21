package com.peerlink.app.bot

import java.io.File
import java.io.DataOutputStream
import java.util.zip.GZIPOutputStream
import java.lang.management.ManagementFactory
import java.util.Random

private fun scenarios(positions: List<IntArray>, seed: Long, count: Int): Array<IntArray> {
    val rng = Random(seed)
    val scratch = observation()
    return Array(count) { i ->
        val group = i / 8
        val side = (group / 32) % 2
        val s = if (i % 8 == 0) {
            val base = observation(1, side)
            if (group < positions.size * 44) {
                positions[group % positions.size].copyInto(base, 12)
            } else {
                for (id in 0..21) if (id % 11 != 0) {
                    base[12 + id*2] = rng.nextInt(98001) - 49000
                    base[13 + id*2] = rng.nextInt(64001) - 32000
                }
            }
            base[2] = side*11 + (group % 11)
            base[3] = when (group % 10) {
                in 0..4 -> base[2]
                5,6,7 -> (1-side)*11 + rng.nextInt(11)
                8 -> -2
                else -> -1
            }
            base.copyInto(scratch)
        } else {
            for (j in 12..55) if (j % 22 !in 12..13) scratch[j] += rng.nextInt(801) - 400
            scratch
        }
        s[0] = 3*i + 1
        val near = if (s[3] >= 0) s[3] else s[2]
        s[6] = s[12+near*2] + 50
        s[7] = s[13+near*2] + 80
        s.clone()
    }
}

// Reference uses the original Kotlin planner in a different test-only package.
private fun compare(cases: Array<IntArray>, fixture: DataOutputStream?) {
    fixture?.writeInt(cases.size)
    val core = DecisionCore()
    val previous = reference.BotBrain()
    val tracker = reference.BotControlTracker()
    val goals = reference.GoalCelebration()
    val tally = sortedMapOf<String,Int>()
    var side = -1
    for (s in cases) {
        if (s[1] != side) {
            side = s[1]
            core.reset()
            previous.resetDirection()
            tracker.reset()
            goals.reset()
        }
        val sample = reference.BotPlayState.decode(s)!!
        val expected = if (goals.observingGoal(sample)) reference.BotPlay()
            else previous.decide(tracker.resolve(sample))
        if (fixture != null) {
            for (v in s) fixture.writeInt(v)
            fixture.writeInt(expected.stick.x.toRawBits())
            fixture.writeInt(expected.stick.y.toRawBits())
            fixture.writeBoolean(expected.stick.sprint)
            fixture.writeInt(expected.receiver)
            fixture.writeUTF(expected.action?.name ?: "")
        }
        val actual = core.decide(s)!!
        check(expected.stick.x.toRawBits() == actual.x.toRawBits() &&
            expected.stick.y.toRawBits() == actual.y.toRawBits() &&
            expected.stick.sprint == actual.sprint && expected.action?.name == actual.action &&
            expected.receiver == actual.receiver) {
            "Different advice at frame ${s[0]}  expected $expected  got $actual"
        }
        val kind = actual.action ?: if (actual.sprint) "SPRINT" else "MOVE_OR_WAIT"
        tally[kind] = (tally[kind] ?: 0) + 1
    }
    println("Identical movement, sprint, receiver and action for ${cases.size} cases. Counts $tally")
}

@Volatile private var sink = 0L
private fun run(cases: Array<IntArray>, repeatCount: Int) {
    val core = DecisionCore()
    var check = 1L
    repeat(repeatCount) {
        var side = -1
        for (s in cases) {
            if (side != s[1]) { core.reset(); side = s[1] }
            val advice = core.decide(s)!!
            check = check * 31L + advice.x.toRawBits() + 3L * advice.y.toRawBits() +
                advice.receiver + (advice.action?.hashCode() ?: 0) + if (advice.sprint) 1 else 0
        }
    }
    sink = check
}

fun main(args: Array<String>) {
    val positions = args.firstOrNull()?.let { name ->
        File(name).readLines().map { line ->
            line.split(',').map { it.toInt() }.toIntArray().also { require(it.size == 44) }
        }
    } ?: emptyList()
    println("Saved layouts ${positions.size}. Ball, ownership, motion and generated layouts are synthetic.")
    val cases = scenarios(positions, 721346L, 32768)
    val fixture = System.getenv("DECISION_FIXTURE")?.let {
        DataOutputStream(GZIPOutputStream(File(it).outputStream().buffered()).buffered())
    }
    fixture.use { compare(cases, it) }
    countVisits(cases)
    if (args.size > 1 && args[1] == "--parity") return
    val meter = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    check(meter.isCurrentThreadCpuTimeSupported && meter.isThreadCpuTimeEnabled)
    check(meter.isThreadAllocatedMemorySupported && meter.isThreadAllocatedMemoryEnabled)
    run(cases, 16)
    val count = cases.size.toLong() * 3
    val data = LongArray(11)
    val alloc = LongArray(11)
    for (i in data.indices) {
        val allocated = meter.currentThreadAllocatedBytes
        val start = meter.currentThreadCpuTime
        run(cases, 3)
        data[i] = meter.currentThreadCpuTime - start
        alloc[i] = meter.currentThreadAllocatedBytes - allocated
    }
    println("Thread CPU ns, $count decisions/block " + data.joinToString(","))
    println("Median ns/decision ${data.sorted()[5].toDouble()/count}  allocated bytes/decision ${alloc.sorted()[5].toDouble()/count}  sink=$sink")
}
