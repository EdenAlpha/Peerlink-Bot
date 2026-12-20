package com.peerlink.app.service

import com.peerlink.app.core.MatchStatRow
import com.peerlink.app.core.MatchStats
import com.peerlink.app.service.PrimeScreenScoreDetector.Score

/** Owned by a single capture burst. Each call represents one new screenshot. */
internal class FinalBoardConsensus {
    private val votes = mutableMapOf<String, MutableMap<MatchStatRow, Int>>()
    var hits = 0
        private set
    var agreed: Score? = null
        private set
    val ready get() = hits >= 2 && (hits >= 5 ||
        agreed?.stats?.rows?.size == ScoreBoardDetector.STAT_NAMES.size)

    fun read(frame: Score?) {
        val board = frame?.takeIf { it.finalScreen && it.source == "f33:board" }
        if (board == null || board.home != agreed?.home || board.away != agreed?.away) {
            votes.clear()
            hits = 0
            agreed = null
        }
        if (board == null) return
        hits++
        val names = ScoreBoardDetector.STAT_NAMES
        board.stats?.rows.orEmpty().groupBy { it.name }.forEach { (name, matches) ->
            val row = matches.singleOrNull() ?: return@forEach
            if (name !in names || !ScoreBoardDetector.validStat(name, row.home, row.away)) return@forEach
            val counts = votes.getOrPut(name) { mutableMapOf() }
            counts[row] = (counts[row] ?: 0) + 1
        }
        val rows = names.mapNotNull { name ->
            val counts = votes[name] ?: return@mapNotNull null
            val best = counts.maxByOrNull { it.value } ?: return@mapNotNull null
            best.key.takeIf { best.value >= 2 && best.value * 2 > counts.values.sum() }
        }.associateBy { it.name }.toMutableMap()
        fun checkTotals(part: String, total: String) {
            val sub = rows[part] ?: return
            val all = rows[total] ?: return
            if (sub.home > all.home || sub.away > all.away) {
                rows.remove(part)
                rows.remove(total)
            }
        }
        checkTotals("ShotsOnTarget", "TotalShots")
        checkTotals("SuccessfulPasses", "Passes")
        agreed = board.copy(stats = if (rows.isEmpty()) null else MatchStats(rows.values.toList()))
    }
}
