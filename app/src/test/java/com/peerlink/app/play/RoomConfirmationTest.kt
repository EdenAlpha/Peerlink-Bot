package com.peerlink.app.play

import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test

class RoomConfirmationTest {
    @Test fun roomKeepsLeadingZeroesAndDiagnosticSettings() {
        for (raw in listOf("00123456", " 0012 - 3456 ", "0012‑3456", "0012—3456")) {
            val state = MutableStateFlow<RoomState>(RoomState.Creating("Waiting"))
            val result = state.confirmCreatedRoom(raw, "Diagnostic note", primeConnected = true, clearRam = true)
            assertEquals(RoomState.Ready("00123456", diagnosticsNote = "Diagnostic note",
                primeConnectedForRoom = true), result)
            assertSame(result, state.value)
        }
        assertEquals("123456789", RoomNumber.parse("123456789"))
    }

    @Test fun neverTurnsErrorsOrPlaceholdersIntoCopyableNumbers() {
        for (invalid in listOf("", " ", "0", "0000-0000", "000000000", "404", "1234567", "1234567890",
            "room expired", "Error 12345678", "0012.3456", "1234-5678\n9876-5432", "１２３４５６７８",
            "12345678 denied", "1234\n-5678", "room=12345678", "0123ABCD")) {
            val state = MutableStateFlow<RoomState>(RoomState.Creating("Waiting"))
            assertNull(invalid, state.confirmCreatedRoom(invalid, null, primeConnected = false, clearRam = true))
            val failed = state.value as RoomState.Failed
            assertTrue(failed.clearRamOnRetry)
            assertEquals("No valid room number was returned. Try creating the room again.", failed.reason)
        }
    }

    @Test fun lateOrDuplicateCompletionCannotOverwriteAnInactiveRequest() {
        for (prior in listOf(RoomState.Idle, RoomState.Failed("Sign-in failed"), RoomState.Ending,
            RoomState.FilesNeeded(1, 20, 30), RoomState.Ready("11112222"))) {
            val state = MutableStateFlow<RoomState>(prior)
            assertNull(state.confirmCreatedRoom("12345678", null, false, false))
            assertNull(state.confirmCreatedRoom("error", null, false, false))
            assertSame(prior, state.value)
        }
    }
}
