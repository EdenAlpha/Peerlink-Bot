package com.peerlink.app.bot

/** The connection decision and peer must come from the same successful room reply. */
internal sealed interface RoomSessionConnection {
    data class Direct(val session: Map<*, *>, val opponent: Map<*, *>) : RoomSessionConnection
    data class Unavailable(val message: String, val relayAssigned: Boolean = false) : RoomSessionConnection

    companion object {
        private const val EXTRA_ROUTE_READS = 2
        private val modeToken = Regex("[A-Za-z0-9_-]{1,32}")

        fun await(
            initial: Map<*, *>?, previousStart: Long?, active: () -> Boolean,
            readSession: () -> Map<*, *>, opponentAddress: (Map<*, *>) -> Map<*, *>?,
            log: (String) -> Unit, status: (String) -> Unit,
            pause: () -> Unit = { Thread.sleep(3_000L) },
        ): RoomSessionConnection? {
            var cached = initial
            var read = 0
            var lastRouteRead: Int? = null
            var observedStart: Long? = null
            while (active()) {
                val reply = cached ?: readSession()
                cached = null
                if (!active()) return null
                read++
                val result = reply["result"]
                log("game_session -> $result (read $read)")
                if (result == "ERR_ROOM_NOT_FOUND" || result == "ERR_INVALID_SESSION") {
                    return Unavailable("The game server closed this session before kickoff.")
                }
                if (result == "NOERR" && (previousStart == null || BotRoomRounds.freshSession(reply, previousStart))) {
                    val start = (reply["connecting_start_time"] as? Number)?.toLong()?.takeIf { it > 0 }
                    if (observedStart != null && start != null && start != observedStart) {
                        return Unavailable("The room moved to a different match while PeerLink was waiting.")
                    }
                    if (observedStart == null) observedStart = start

                    val raw = reply["game_sycom"]
                    val label = modeLabel(reply, raw)
                    val opponent = opponentAddress(reply)
                    val relay = hasRelayEndpoint(reply["gamerelay"])
                    val mapping = portMapping(opponent)
                    log("ROOM_ROUTE read=$read mode=$label relayEndpoint=$relay peerAddress=${opponent != null} gamePort=$mapping")
                    when {
                        raw == "P2P" -> {
                            if (opponent != null) return Direct(reply, opponent)
                            lastRouteRead = null
                            log("Waiting for the game's address on the direct connection")
                        }
                        raw == "SC" && relay -> return Unavailable(
                            "The game server assigned a relay to this room. PeerLink currently supports direct connections.",
                            relayAssigned = true,
                        )
                        raw == "SC" -> return Unavailable(
                            "The game server returned SC without a relay address. PeerLink needs a direct connection."
                        )
                        raw == null || (raw is String && raw.isBlank()) -> {
                            if (lastRouteRead == null) {
                                lastRouteRead = read + EXTRA_ROUTE_READS
                                status("Both sides are ready. Waiting for the server to confirm the connection type…")
                            }
                        }
                        else -> return Unavailable(
                            if (raw is String && modeToken.matches(raw))
                                "The game server requested connection type $label. PeerLink currently supports direct connections."
                            else "The game server returned an unrecognized connection type for this room."
                        )
                    }
                } else if (result == "NOERR") {
                    log("ROOM_ROUTE read=$read state=waiting_for_current_match")
                }
                if (lastRouteRead != null && read >= lastRouteRead) {
                    return Unavailable("The game server hasn't confirmed the connection type after three checks.")
                }
                if (active()) pause()
            }
            return null
        }

        private fun modeLabel(reply: Map<*, *>, value: Any?): String = when {
            !reply.containsKey("game_sycom") -> "<missing>"
            value == null -> "<null>"
            value is String && value.isBlank() -> "<blank>"
            value is String && modeToken.matches(value) -> value
            value is Number -> "<number:${value.toString().take(24)}>"
            value is String -> "<invalid-text>"
            else -> "<invalid-type>"
        }

        private fun port(value: Any?): Int? = when (value) {
            is Number, is String -> value.toString().toIntOrNull()?.takeIf { it in 1..65535 }
            else -> null
        }

        private fun hasRelayEndpoint(value: Any?): Boolean {
            val relay = value as? Map<*, *> ?: return false
            val address = (relay["ip_addr"] as? String)?.trim().orEmpty()
            return address.isNotEmpty() && address != "0.0.0.0" && address != "::" && port(relay["port"]) != null
        }

        private fun portMapping(opponent: Map<*, *>?): String {
            val address = opponent?.get("address_ipv4") as? Map<*, *> ?: return "unknown"
            val local = port(address["host_port"]) ?: return "unknown"
            val declared = port(address["reflexive_port"]) ?: return "unknown"
            return if (local == declared) "preserved" else "changed"
        }
    }
}
