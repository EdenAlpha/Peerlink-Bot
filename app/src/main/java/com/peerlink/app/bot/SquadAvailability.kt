package com.peerlink.app.bot

/** Return false only for a confirmed missing squad with no saved roster. */
internal fun ensureSquadAvailability(
    hasSavedRoster: Boolean,
    check: () -> String,
    bootstrap: () -> String,
): Boolean {
    val initial = check()
    if (initial == "NOERR") return true
    if (initial != "ERR_NOT_ENOUGH_PLAYER_IN_SQUAD") {
        throw KgsGate.GateException("Bot squad check failed ($initial). The bot account was kept.")
    }
    if (!hasSavedRoster) return false

    val setup = bootstrap()
    if (setup != "NOERR") {
        throw KgsGate.GateException("Bot squad setup failed ($setup). The bot account was kept.")
    }
    val confirmed = check()
    if (confirmed != "NOERR") {
        throw KgsGate.GateException("Bot squad verification failed ($confirmed). The bot account was kept.")
    }
    return true
}
