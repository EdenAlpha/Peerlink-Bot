package com.peerlink.app.bot

/** Runs on the engine service worker. Only the observed simulation thread is eligible. */
internal class MatchThreadPriority(
    private val target: Int,
    private val readNice: (Int) -> Int,
    private val writeNice: (Int, Int) -> Unit,
    private val isOwnThread: (Int) -> Boolean,
    private val journal: (String) -> Unit,
) {
    private var tid = 0
    private var restoreNice: Int? = null
    private var nextCheckMs = 0L
    private var failed = false

    fun update(nextTid: Int, nowMs: Long) {
        val changed = tid != nextTid
        if (changed) {
            restoreNice?.let { original ->
                try {
                    if (isOwnThread(tid) && readNice(tid) == target) writeNice(tid, original)
                } catch (error: RuntimeException) {
                    journal("BOT_CPU_RESTORE tid=$tid result=${error.javaClass.simpleName}")
                }
            }
            tid = nextTid
            restoreNice = null
            nextCheckMs = 0
            failed = false
        }
        if (tid <= 0 || nowMs < nextCheckMs) return
        nextCheckMs = nowMs + 5_000
        try {
            if (!isOwnThread(tid)) return
            val before = readNice(tid)
            if (before > target) {
                writeNice(tid, target)
                restoreNice = before
            }
            if (changed || before > target || failed) {
                journal("BOT_CPU_PRIORITY tid=$tid beforeNice=$before actualNice=${readNice(tid)} requestedNice=$target")
            }
            failed = false
        } catch (error: RuntimeException) {
            if (!failed) journal("BOT_CPU_PRIORITY tid=$tid requestedNice=$target result=${error.javaClass.simpleName}")
            failed = true
        }
    }
}
