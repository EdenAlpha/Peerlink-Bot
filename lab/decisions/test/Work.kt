package com.peerlink.app.bot

// Instrument only the comparison, never the timed path or the library.
private class Counter(var n: Long = 0)
private class Reads<T>(private val base: List<T>, private val counter: Counter) : AbstractList<T>() {
    override val size get() = base.size
    override fun get(index: Int): T {
        counter.n++
        return base[index]
    }
}

/** Count visits to player coordinates over identical open-play decisions. */
internal fun countVisits(cases: Array<IntArray>) {
    val before = reference.BotBrain()
    val beforeControl = reference.BotControlTracker()
    val after = BotBrain()
    val afterControl = BotControlTracker()
    val oldVisits = Counter()
    val newVisits = Counter()
    var side = -1
    for (s in cases) {
        if (side != s[1]) {
            side = s[1]
            before.resetDirection()
            beforeControl.reset()
            after.resetDirection()
            afterControl.reset()
        }
        val a = reference.BotPlayState.decode(s)!!
        val b = BotPlayState.decode(s)!!
        val la = Reads(a.players, oldVisits)
        val lb = Reads(b.players, newVisits)
        val pre = beforeControl.resolve(a.copy(players = la))
        val post = afterControl.resolve(b.copy(players = lb))
        val expected = before.decide(pre)
        val actual = after.decide(post)
        check(expected.receiver == actual.receiver && expected.action?.name == actual.action?.name &&
            expected.stick.sprint == actual.stick.sprint &&
            expected.stick.x.toRawBits() == actual.stick.x.toRawBits() &&
            expected.stick.y.toRawBits() == actual.stick.y.toRawBits())
    }
    println("Open-play player lookups including previous snapshots   original ${oldVisits.n}   candidate ${newVisits.n}")
}
