package com.peerlink.app.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SquadAvailabilityTest {
    @Test fun existingSquadNeedsNoBootstrap() {
        var bootstrapped = false
        assertTrue(ensureSquadAvailability(true, { "NOERR" }) {
            bootstrapped = true
            "NOERR"
        })
        assertFalse(bootstrapped)
    }

    @Test fun onlyConfirmedMissingSquadWithNoRosterRequestsReplacement() {
        assertFalse(ensureSquadAvailability(false, { "ERR_NOT_ENOUGH_PLAYER_IN_SQUAD" }) {
            error("bootstrap must not run without a roster")
        })
    }

    @Test fun unexpectedCheckNeverRequestsReplacement() {
        for (response in listOf("ERR_DEFCLIENTVER", "ERR_TIMEOUT", "null", "")) {
            for (hasRoster in listOf(false, true)) {
                val error = assertThrows(KgsGate.GateException::class.java) {
                    ensureSquadAvailability(hasRoster, { response }) { error("must not bootstrap") }
                }
                assertTrue(error.message.orEmpty().contains("account was kept"))
            }
        }
    }

    @Test fun missingSquadWithRosterMustBootstrapAndRecheck() {
        val responses = ArrayDeque(listOf("ERR_NOT_ENOUGH_PLAYER_IN_SQUAD", "NOERR"))
        var bootstraps = 0
        assertTrue(ensureSquadAvailability(true, { responses.removeFirst() }) {
            bootstraps++
            "NOERR"
        })
        assertEquals(1, bootstraps)
        assertTrue(responses.isEmpty())
    }

    @Test fun failedBootstrapOrRecheckKeepsExistingAccount() {
        val responses = ArrayDeque(listOf("ERR_NOT_ENOUGH_PLAYER_IN_SQUAD"))
        assertThrows(KgsGate.GateException::class.java) {
            ensureSquadAvailability(true, { responses.removeFirst() }) { "ERR_INVALIDARG" }
        }
        val recheck = ArrayDeque(listOf("ERR_NOT_ENOUGH_PLAYER_IN_SQUAD", "ERR_TIMEOUT"))
        assertThrows(KgsGate.GateException::class.java) {
            ensureSquadAvailability(true, { recheck.removeFirst() }) { "NOERR" }
        }
    }
}
