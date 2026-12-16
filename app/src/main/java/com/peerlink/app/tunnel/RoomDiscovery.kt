package com.peerlink.app.tunnel

/** One private, per-game VPN. No socket, external I/O, DNS, or process-wide state. */
class RoomDiscovery private constructor(
    private val roomAddress: String,
    private val client4: String,
    private val client6: ByteArray,
) {
    companion object {
        internal fun forBot(config: NativeBackendConfig, gameOnly: Boolean): RoomDiscovery? {
            if (!gameOnly || config.peerLanIp != "127.0.0.1" || config.localLanIp != "127.0.0.1" ||
                config.localInterfaceIndex != 0 || config.peerPort !in 1..65535 ||
                config.vpnAddress != "10.0.0.2" || config.vpnAddressIpv6 != "fd00::2") return null
            return RoomDiscovery(config.myFabricatedIp, config.vpnAddress,
                ByteArray(16).apply { this[0] = 0xfd.toByte(); this[15] = 2 })
        }
    }

    // The room's second and third discovery endpoints have private, non-routable
    // VPN aliases. They must stay paired even if several checks are interleaved.
    // The addresses belong to this virtual interface and expire when it closes.
    internal class Pairing(val primary: ByteArray, val alternate: ByteArray, val third: ByteArray,
                           val third4: String)
    private val pairs = HashMap<List<Byte>, Pairing>()
    private var next = 1

    @Synchronized internal fun resolve(destination: ByteArray): Pairing? {
        val key = destination.toList()
        pairs[key]?.let { return it }
        if (next > 254) return null
        // Never adopt an unused local alias as a new external destination.
        if (isAlias(destination)) return null
        val slot = next++
        val v6 = destination.size == 16
        val mapped = v6 && (0..9).all { destination[it].toInt() == 0 } &&
            destination[10].toInt() == -1 && destination[11].toInt() == -1
        fun alias(last: Int): ByteArray {
            val address = byteArrayOf(198.toByte(), 18, slot.toByte(), last.toByte())
            if (!v6) return address
            return ByteArray(16).apply {
                if (mapped) { this[10] = -1; this[11] = -1 }
                else { this[0] = 0xfd.toByte(); this[1] = 0x44 }
                address.copyInto(this, 12)
            }
        }
        val pair = Pairing(destination.copyOf(), alias(81), alias(82), "198.18.$slot.82")
        for (ip in listOf(pair.primary, pair.alternate, pair.third)) pairs[ip.toList()] = pair
        // The optional third discovery address is always carried as IPv4.
        if (v6) {
            val v4 = Pairing(byteArrayOf(198.toByte(),18,slot.toByte(),80),
                pair.alternate.copyOfRange(12,16), pair.third.copyOfRange(12,16), pair.third4)
            for (ip in listOf(v4.primary, v4.alternate, v4.third)) pairs[ip.toList()] = v4
        }
        return pair
    }

    internal fun isAlias(address: ByteArray): Boolean {
        val offset = when (address.size) {
            4 -> 0
            16 -> {
                val mapped = (0..9).all { address[it].toInt() == 0 } &&
                    address[10].toInt() == -1 && address[11].toInt() == -1
                val private6 = address[0] == 0xfd.toByte() && address[1].toInt() == 0x44 &&
                    (2..11).all { address[it].toInt() == 0 }
                if (!mapped && !private6) return false
                12
            }
            else -> return false
        }
        return address[offset] == 198.toByte() && address[offset + 1].toInt() == 18 &&
            (address[offset + 2].toInt() and 255) in 1..254 && address[offset + 3].toInt() in 80..82
    }

    internal fun owns(address: ByteArray) = if (address.size == 16) address.contentEquals(client6)
        else address.contentEquals(byteArrayOf(10, 0, 0, 2))

    internal fun discoveryPort(port: Int) = port in 3478..3481 || port in 19302..19309

    // Reserve the local aliases even when a packet is malformed. Outside
    // those aliases only connection checks belong to the discovery service.
    internal fun handles(data: ByteArray, offset: Int, size: Int, destination: ByteArray, port: Int): Boolean {
        if (isAlias(destination)) return true
        if (size < 20 || offset < 0 || offset > data.size - size) return false
        return data[offset] == 0.toByte() && data[offset + 1] == 1.toByte() &&
            data[offset + 4] == 0x21.toByte() && data[offset + 5] == 0x12.toByte() &&
            data[offset + 6] == 0xa4.toByte() && data[offset + 7] == 0x42.toByte() && port in 1..65535
    }

    /** Called only for the game inside this local VPN. Reply bytes go back to the same TUN. */
    internal fun reply(packet: ByteArray, length: Int): ByteArray? {
        if (length < 20 || length > packet.size) return null
        return when ((packet[0].toInt() and 255) ushr 4) {
            4 -> {
                val parsed = PacketParser.parse(packet, length)
                if (!parsed.isValid || parsed.protocol != 17 || !parsed.isStun ||
                    parsed.sourceIp != client4 || parsed.sourcePort !in 1..65535) return null
                StunFabricator.fabricateStunResponse(parsed, packet, length, roomAddress, parsed.sourcePort, client4, this)
            }
            6 -> {
                if (length < 68 || !packet.copyOfRange(8, 24).contentEquals(client6)) return null
                val port = ((packet[40].toInt() and 255) shl 8) or (packet[41].toInt() and 255)
                StunFabricator.fabricateIpv6StunResponse(packet, length, roomAddress, port, this)
            }
            else -> null
        }
    }
}
