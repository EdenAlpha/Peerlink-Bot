package com.peerlink.app.bot

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SquadInputTest {
    private val account = 0x76543210L

    @Test fun legacyDefaultMatchesTheOriginalLayout() {
        val parameters = List(147) { it + 100 }
        val response = syntheticSquad(parameters)
        val encoded = SquadInput.encode(response, account)
        assertArrayEquals(encoded, SquadInput.encode(response, account, GameDatabaseSchema.LEGACY_VERSION))
        assertArrayEquals(expectedDto(1, 608, parameters), encoded)
    }

    @Test fun updatedLayoutKeepsTheNewBitsBeforeTheThreeExistingTailValues() {
        val parameters = List(144) { 0 } + listOf(1, 0, 14, 327, 1023)
        val encoded = SquadInput.encode(syntheticSquad(parameters), account, GameDatabaseSchema.CURRENT_VERSION)
        assertArrayEquals(expectedDto(2, 616, parameters), encoded)
    }

    @Test fun versionsRejectOppositeBanksAndUnknownLayouts() {
        val legacy = syntheticSquad(List(147) { 0 })
        val updated = syntheticSquad(List(149) { 0 })
        assertThrows(IllegalArgumentException::class.java) { SquadInput.encode(updated, account) }
        assertThrows(IllegalArgumentException::class.java) {
            SquadInput.encode(legacy, account, GameDatabaseSchema.CURRENT_VERSION)
        }
        assertThrows(IllegalArgumentException::class.java) { SquadInput.encode(legacy, account, "11.3.0") }
    }

    @Test fun everyUpdatedParameterMustFitItsSignedEngineField() {
        val limits = intArrayOf(
            15, 3, 3, 3, 3, 3, 3, 3, 3,
            3, 3, 3, 3, 3, 127, 127, 127, 127,
            127, 127, 127, 127, 127, 127, 127, 127, 127,
            127, 127, 127, 127, 127, 127, 3, 127, 127,
            127, 127, 127, 127, 127, 3, 3, 1, 1,
            3, 63, 255, 255, 7, 3, 3, 7, 15,
            7, 15, 31, 7, 15, 511, 127, 63, 63,
        ) + IntArray(83) { 1 } + intArrayOf(1023, 1023, 1023)
        assertEquals(149, limits.size)
        for (slot in limits.indices) {
            val valid = List(149) { if (it == slot) limits[slot] else 0 }
            SquadInput.encode(syntheticSquad(valid), account, GameDatabaseSchema.CURRENT_VERSION)
            val parameters = List(149) { if (it == slot) limits[slot] + 1 else 0 }
            assertThrows(IllegalArgumentException::class.java) {
                SquadInput.encode(syntheticSquad(parameters), account, GameDatabaseSchema.CURRENT_VERSION)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            SquadInput.encode(syntheticSquad(List(149) { if (it == 145) -1 else 0 }),
                account, GameDatabaseSchema.CURRENT_VERSION)
        }
    }

    // These inputs exercise the private DTO only. They contain no live squad or account data.
    private fun syntheticSquad(parameters: List<Int>): Map<String, Any> {
        fun playerIdentity(index: Int) = mapOf("id" to (1001 + index), "serial" to (0x100000001L + index))
        val players = List(11) { mapOf("gameplayer_id" to playerIdentity(it), "uniform_number" to (it + 1)) }
        val roster = players.reversed().map { mapOf("gameplayer_id" to it.getValue("gameplayer_id"), "parameters" to parameters) }
        val coach = mapOf("coach_id" to mapOf("id" to 0x300070, "serial" to 12345L))
        val formationPositions = List(11) { mapOf("role" to it, "position_x" to (it + 22), "position_y" to (it + 44)) }
        val formation = mapOf("team_style" to 0, "use_multi_formation" to "NO",
            "formation_offensive" to formationPositions, "formation_defensive" to formationPositions)
        val settings = mapOf("order" to (0..10).toList() + List(29) { 255 }, "captain" to 2,
            "set_piece_taker" to List(6) { 255 }, "df_overlap_setplay" to List(3) { 255 },
            "auto_member_change" to 0, "auto_offside_trap" to 0, "auto_plan_change" to 0,
            "use_multi_tactics_plan" to 0, "auto_attack_level" to 0, "member_assisit" to 0)
        return mapOf("squad_data" to mapOf("player_list" to players, "coach" to listOf(coach),
            "squad_gameplan" to mapOf("formation" to listOf(formation, formation), "match_plan_settings" to settings)),
            "player_list" to roster, "coach_list" to listOf(coach),
            "team_data" to mapOf("base_team_id" to 55, "team_name" to "Test", "team_name_short" to "TST"))
    }

    private fun expectedDto(version: Int, stride: Int, parameters: List<Int>): ByteArray {
        val expected = ByteBuffer.allocate(864 + 11 * stride).order(ByteOrder.LITTLE_ENDIAN)
        expected.putInt(0, 0x31515350).putInt(4, version).putInt(8, 0x76543210)
            .putInt(12, 55).putInt(16, 11).putInt(20, 0x300070).putLong(24, 12345)
        expected.position(32)
        expected.put("Test".toByteArray())
        expected.position(104)
        expected.put("TST".toByteArray())
        repeat(40) { expected.putInt(112 + it * 4, if (it < 11) it else 255) }
        repeat(44) {
            val slot = it % 11
            expected.putInt(272 + it * 12, slot).putInt(276 + it * 12, slot + 22).putInt(280 + it * 12, slot + 44)
        }
        expected.putInt(800, 2)
        repeat(9) { expected.putInt(804 + 4 * it, 255) }
        repeat(11) { player ->
            val offset = 864 + player * stride
            expected.putInt(offset, 1001 + player).putInt(offset + 4, player + 1).putLong(offset + 8, 0x100000001L + player)
            parameters.forEachIndexed { slot, value -> expected.putInt(offset + 16 + slot * 4, value) }
        }
        return expected.array()
    }
}
