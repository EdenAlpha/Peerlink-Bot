package com.peerlink.app.bot

import java.io.Closeable
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** One measurement for one room attempt. The authenticated calls stay on
 * the room driver. These workers can only measure the supplied alternatives. */
internal class RoomQualityMeasurements(
    val source: List<BotRelayQuality.Row>,
    maxWorkers: Int,
    private val echo: (String, Int) -> Int?,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) : Closeable {
    private val started = clock()
    private val pool = Executors.newFixedThreadPool(maxWorkers)
    private val pending = ArrayList<Pair<String, List<Future<Int?>>>>()
    val expected get() = pending.size
    val ageMs get() = clock() - started
    private var consumed = false

    init {
        try {
            // A region with six unresponsive alternatives used to occupy a
            // worker for six successive timeouts. Start long rows first and
            // give each address its own slot in the same bounded pool.
            val work = source.filterNot { "@nogs" in it.address }
                .map { it.region to BotRelayQuality.candidates(it.address).distinct() }
                .filter { it.second.isNotEmpty() }
                .sortedByDescending { it.second.size }
            for ((region, choices) in work) {
                pending += region to choices.map { (host, port) ->
                    pool.submit(Callable { echo(host, port) })
                }
            }
        } finally {
            // No worker may outlive an unconsumed round indefinitely.
            pool.shutdown()
        }
    }

    fun freshFor(rows: List<BotRelayQuality.Row>) =
        !consumed && rows === source && ageMs in 0L..30_000L

    fun finish(): List<Pair<String, Int>> {
        check(!consumed)
        consumed = true
        return pending.mapNotNull { (region, samples) ->
            samples.mapNotNull { it.get() }.minOrNull()?.let { region to it }
        }.sortedBy { it.second }
    }

    override fun close() {
        consumed = true
        pending.forEach { (_, samples) -> samples.forEach { if (!it.isDone) it.cancel(true) } }
        pool.shutdownNow()
    }
}
