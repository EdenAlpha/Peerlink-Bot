#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>

#define PEERLINK_ENGINE_LAB 1
#include "../../app/src/main/jni/game/squad_input.c"

static int engine_version = PEERLINK_ENGINE_1111;

int peerlink_engine_version(void)
{
    return engine_version;
}

static void write_fixture(const char *path, const SquadHeader *header, const void *players,
                          size_t bytes, int append_byte)
{
    FILE *output = fopen(path, "wb");
    assert(output);
    assert(fwrite(header, sizeof(*header), 1, output) == 1);
    assert(fwrite(players, 1, bytes, output) == bytes);
    if (append_byte) assert(fputc(0, output) == 0);
    assert(fclose(output) == 0);
}

static unsigned constructed;
static unsigned destroyed;
static int corrupt_copy;

static void test_team_construct(void *team)
{
    memset(team, 0, 0x2240);
    constructed++;
}

static void test_team_destroy(void *team)
{
    assert(team);
    destroyed++;
}

/* Host test doubles use the independently verified 11.2 offsets. The
 * separate signed-ELF test executes the original instructions. */
static void *test_team_copy(void *target, const void *source)
{
    memcpy(target, source, 0x2240);
    if (corrupt_copy) *((unsigned char *)target + 0x1b0 + 39 * 0xd0 + 0x60) ^= 1;
    return target;
}

static void test_team_set_club(void *team, const u32 *flags, const u32 *club)
{
    *(u32 *)team = (*club << 14) | (*flags & 0x3fff);
}

static void test_team_set_identity(void *data, u64 number, u64 identity)
{
    ((u64 *)data)[0] = number;
    ((u64 *)data)[1] = identity;
}

static void test_team_set_role(void *formation, u32 index, u32 role)
{
    ((unsigned char *)formation)[index] = (unsigned char)role;
}

static void test_team_position(void *position, u32 x, u32 y)
{
    ((unsigned char *)position)[0] = (unsigned char)x;
    ((unsigned char *)position)[1] = (unsigned char)y;
}

static const unsigned char *test_team_get_position(const void *formation, u32 index)
{
    return (const unsigned char *)formation + 11 + index * 2;
}

static void test_team_set_position(void *formation, u32 index, const void *position)
{
    memcpy((unsigned char *)formation + 11 + index * 2, position, 2);
}

static u32 test_team_get_role(const void *formation, u32 index)
{
    return ((const unsigned char *)formation)[index];
}

static void test_scratch_team_metadata(const char *path)
{
    SquadHeader header = {.magic = 0x31515350, .version = 2, .account = 123,
        .count = 40, .base_team = 456, .coach_id = 0x300070, .coach_serial = 0x123456789,
        .short_name = "SYN"};
    memset(header.name, 'X', 69);
    UpdatedPlayer players[40] = {0};
    for (u32 i = 0; i < 40; ++i) {
        players[i].id = 456 + i;
        players[i].serial = 0xfffeff000ULL + i;
        players[i].uniform = 40 - i;
        header.order[i] = 39 - i;
    }
    for (u32 variant = 0; variant < 2; ++variant)
        for (u32 phase = 0; phase < 2; ++phase)
            for (u32 i = 0; i < 11; ++i) {
                header.coordinates[variant][phase][i][0] = (i + variant * 3 + phase) % 13;
                header.coordinates[variant][phase][i][1] = 20 * variant + 30 * phase + i;
                header.coordinates[variant][phase][i][2] = 255 - 50 * phase - 17 * variant - i;
            }

    const UpdatedTeamApi api = {
        .construct = test_team_construct, .destroy = test_team_destroy, .copy = test_team_copy,
        .set_club = test_team_set_club, .set_identity = test_team_set_identity,
        .set_role = test_team_set_role, .position = test_team_position, .set_position = test_team_set_position,
        .get_role = test_team_get_role, .get_position = test_team_get_position,
    };
    _Alignas(16) unsigned char source[0x2240 + 16], copy[0x2240 + 16];
    memset(source, 0x5a, sizeof(source));
    memset(copy, 0xa5, sizeof(copy));
    assert(updated_team_metadata_valid(&header, players));
    assert(updated_team_metadata_roundtrip(&api, source, copy, &header, players));
    assert(constructed == 2 && destroyed == 2);
    for (size_t i = 0x2240; i < sizeof(source); ++i) {
        assert(source[i] == 0x5a);
        assert(copy[i] == 0xa5);
    }
    corrupt_copy = 1;
    assert(!updated_team_metadata_roundtrip(&api, source, copy, &header, players));
    assert(constructed == 4 && destroyed == 4);

    players[0].parameters[0] = 16; /* Reject an invalid packed value before touching native memory. */
    write_fixture(path, &header, players, sizeof(players), 0);
    assert(peerlink_player_cache_1120_lab(1, 123, path, 1) == -6);
    players[0].parameters[0] = 0;

    header.order[10] = header.order[9];
    assert(!updated_team_metadata_valid(&header, players));
    write_fixture(path, &header, players, sizeof(players), 0);
    assert(peerlink_squad_metadata_verify_1120(1, 123, path) == -6);
    header.order[10] = 29;
    memset(header.name, 'X', 70);
    assert(!updated_team_metadata_valid(&header, players));
}

int main(void)
{
    static const u32 head_limits[63] = {
        15, 3, 3, 3, 3, 3, 3, 3, 3,
        3, 3, 3, 3, 3, 127, 127, 127, 127,
        127, 127, 127, 127, 127, 127, 127, 127, 127,
        127, 127, 127, 127, 127, 127, 3, 127, 127,
        127, 127, 127, 127, 127, 3, 3, 1, 1,
        3, 63, 255, 255, 7, 3, 3, 7, 15,
        7, 15, 31, 7, 15, 511, 127, 63, 63,
    };
    char path[] = "/tmp/peerlink-synthetic-squad.XXXXXX";
    int fd = mkstemp(path);
    assert(fd >= 0);
    assert(close(fd) == 0);

    SquadHeader header = {.magic = 0x31515350, .version = 1, .account = 123, .count = 11};
    Player legacy[11] = {0};
    legacy[10].parameters[146] = 327;
    header.order[39] = 11;
    write_fixture(path, &header, legacy, sizeof(legacy), 0);
    /* The original 11.1 parser accepts the file layout and reaches its lineup check. */
    assert(peerlink_squad_import(1, 0, 123, path) == -6);
    assert(peerlink_squad_parameters_verify_1120(1, 123, path) == -1);
    assert(peerlink_squad_metadata_verify_1120(1, 123, path) == -1);
    assert(peerlink_squad_metadata_install_1120_lab(1, 0, 123, path) == -1);
    assert(peerlink_squad_metadata_verify_live_1120_lab(1, 0, 123, path) == -1);
    assert(peerlink_player_cache_1120_lab(1, 123, path, 1) == -1);

    engine_version = PEERLINK_ENGINE_1120;
    assert(peerlink_squad_metadata_install_1120_lab(1, 2, 123, path) == -1);
    assert(peerlink_squad_metadata_verify_live_1120_lab(1, 2, 123, path) == -1);
    assert(peerlink_squad_metadata_install_1120_lab(1, 0, 123, path) == -3);
    assert(peerlink_squad_metadata_verify_live_1120_lab(1, 0, 123, path) == -3);
    assert(peerlink_player_cache_1120_lab(1, 123, path, 2) == -1);
    assert(peerlink_player_cache_1120_lab(1, 123, path, 1) == -3);
    assert(peerlink_squad_parameters_verify_1120(1, 123, path) == -3);
    assert(peerlink_squad_metadata_verify_1120(1, 123, path) == -3);
    assert(peerlink_squad_import(1, 0, 123, path) == -1);
    assert(peerlink_player_cache_import(1, 123, path) == -1);
    assert(peerlink_team_metadata_verify_at(1, 1, 123, path) == -1);

    header.version = 2;
    header.order[39] = 255;
    UpdatedPlayer updated[11] = {0};
    for (u32 i = 0; i < 11; ++i) {
        updated[i].id = 100 + i;
        updated[i].serial = 0x100000001ULL + i;
        updated[i].uniform = i + 1;
        updated[i].parameters[144] = 1;
        updated[i].parameters[146] = 14;
        updated[i].parameters[147] = 327;
        updated[i].parameters[148] = 1023;
    }
    write_fixture(path, &header, updated, sizeof(updated), 0);
    SquadHeader parsed;
    UpdatedPlayer *players;
    assert(read_updated_squad_dto(path, 123, &parsed, &players) == 0);
    assert(parsed.count == 11);
    assert(players[10].serial == 0x10000000bULL);
    assert(players[10].parameters[144] == 1);
    assert(players[10].parameters[145] == 0);
    assert(players[10].parameters[146] == 14);
    assert(players[10].parameters[147] == 327);
    assert(players[10].parameters[148] == 1023);
    assert(updated_player_parameters_valid(&players[10]));
    free(players);
    assert(peerlink_squad_parameters_verify_1120(1, 124, path) == -3);
    engine_version = PEERLINK_ENGINE_1111;
    assert(peerlink_squad_import(1, 0, 123, path) == -3);
    assert(peerlink_player_cache_import(1, 123, path) == -3);
    assert(peerlink_team_metadata_verify_at(1, 1, 123, path) == -3);
    engine_version = PEERLINK_ENGINE_1120;

    write_fixture(path, &header, updated, sizeof(updated) - 1, 0);
    assert(peerlink_squad_parameters_verify_1120(1, 123, path) == -5);
    write_fixture(path, &header, updated, sizeof(updated), 1);
    assert(peerlink_squad_parameters_verify_1120(1, 123, path) == -5);
    updated[0].padding = 1;
    write_fixture(path, &header, updated, sizeof(updated), 0);
    assert(peerlink_squad_parameters_verify_1120(1, 123, path) == -6);
    updated[0].padding = 0;
    for (u32 slot = 0; slot < PARAMETERS_1120; ++slot) {
        u32 limit = slot < 63 ? head_limits[slot] : (slot < 146 ? 1 : 1023);
        u32 value = updated[0].parameters[slot];
        updated[0].parameters[slot] = limit;
        assert(updated_player_parameters_valid(&updated[0]));
        updated[0].parameters[slot] = limit + 1;
        write_fixture(path, &header, updated, sizeof(updated), 0);
        assert(peerlink_squad_parameters_verify_1120(1, 123, path) == -6);
        updated[0].parameters[slot] = value;
    }
    test_scratch_team_metadata(path);
    assert(unlink(path) == 0);
    puts("Synthetic squad v1/v2 parsing, scratch metadata and 11.2 production guards passed");
    return 0;
}
