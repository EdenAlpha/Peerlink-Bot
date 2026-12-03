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

    engine_version = PEERLINK_ENGINE_1120;
    assert(peerlink_squad_parameters_verify_1120(1, 123, path) == -3);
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
    assert(unlink(path) == 0);
    puts("Synthetic squad v1/v2 parsing and 11.2 production guards passed");
    return 0;
}
