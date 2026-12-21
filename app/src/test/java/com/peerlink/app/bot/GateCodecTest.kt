package com.peerlink.app.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class GateCodecTest {
    @Test
    fun keywordTracksTheSelectedGameBuild() {
        assertArrayEquals(
            byteArrayOf(0x6f, 0x6b, 0x04, 0x7e, 0x64, 0x52, 0x18, 0x5c),
            GateCodec.sKeyword(GateProtocol.LEGACY.clientVersion, GateProtocol.LEGACY.build)
                .toByteArray(Charsets.ISO_8859_1),
        )
        assertArrayEquals(
            byteArrayOf(0x02, 0x5a, 0x47, 0x78, 0x5d, 0x5b, 0x68, 0x70),
            GateCodec.sKeyword(GateProtocol.EFOOTBALL_11_2.clientVersion, GateProtocol.EFOOTBALL_11_2.build)
                .toByteArray(Charsets.ISO_8859_1),
        )
        assertEquals(GateCodec.CLIENT_VERSION, GateProtocol.LEGACY.clientVersion)
        assertEquals(GateCodec.BUILD, GateProtocol.LEGACY.build)
        assertEquals(GateProtocol.LEGACY, GateProtocol.forGameVersion("11.1.1"))
        assertEquals(GateProtocol.EFOOTBALL_11_2, GateProtocol.forGameVersion("11.2.0"))
        assertThrows(IllegalArgumentException::class.java) { GateProtocol.forGameVersion("11.3.0") }
        assertThrows(IllegalArgumentException::class.java) { GateProtocol.forGameVersion(null) }
    }

    @Test
    fun userAgentPlacesTimestampAfterDeviceModel() {
        val before = System.currentTimeMillis() / 1000L
        val header = GateCodec.userAgent(
            clientVersion = "6.1.1",
            model = "TestDevice",
            build = "11.1.1",
        )
        val after = System.currentTimeMillis() / 1000L
        val fields = header.substringAfter('(').substringBeforeLast(')')
            .split(';').map(String::trim)

        assertEquals(8, fields.size)
        val timestamp = fields[3].toLong()
        assertTrue(timestamp in before..after)
        assertEquals(
            listOf("ANDROID 14", "0", "TestDevice", timestamp.toString(), "6.1.1", "", "11.1.1", ""),
            fields,
        )
    }
}
