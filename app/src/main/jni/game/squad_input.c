/* Owned native inputs and original constructors/copy routines.
 * Team member JSON at 0x813f860 omits the 147-value parameter bank. A local
 * member bank exists at +0x10 (consumer 0x70b71dc), but filling it does not make
 * those values survive the peer metadata codec. The separate cache probe below
 * follows original parameter-cache insertion/lookup APIs. Neither path loads
 * the static game databases or authenticates an account.
 */
#include "engine_version.h"

typedef __SIZE_TYPE__ size_t;
typedef __UINTPTR_TYPE__ uintptr_t;
typedef unsigned int u32;
typedef unsigned long long u64;
extern void *calloc(size_t, size_t);
extern void free(void *);
extern int open(const char *, int, ...);
extern long read(int, void *, size_t);
extern int close(int);
extern int dprintf(int, const char *, ...);

typedef struct {
    u32 magic, version, account, base_team, count, coach_id;
    u64 coach_serial;
    char name[72], short_name[8];
    u32 order[40], coordinates[2][2][11][3];
    u32 captain, set_pieces[6], overlaps[3], extras[6];
} SquadHeader;
/* DTO version 1 carries the 11.1.1 engine's 147-value parameter bank. */
typedef struct { u32 id, uniform; u64 serial; u32 parameters[147], padding; } Player;
_Static_assert(sizeof(SquadHeader) == 864, "squad DTO header");
_Static_assert(sizeof(Player) == 608, "player DTO size");

static int read_all(int fd, void *output, size_t length)
{
    unsigned char *p = output;
    while (length) {
        long n = read(fd, p, length);
        if (n <= 0) return 0;
        p += n;
        length -= (size_t)n;
    }
    return 1;
}

static u32 verify(uintptr_t base, const unsigned char *team, const SquadHeader *s, const Player *players)
{
    if ((*(const u32 *)team >> 14) != s->base_team || *(const u32 *)(team + 0x1ac) != s->count) {
        dprintf(2, "SQUAD_MISMATCH header team=%u/%u players=%u/%u\n", *(const u32 *)team,
                s->base_team, *(const u32 *)(team + 0x1ac), s->count);
        return 0;
    }
    for (u32 i = 0; i < s->count; ++i) {
        const unsigned char *p = team + 0x1b0 + i * 0xc8;
        if (*(const u64 *)p != players[i].id || *(const u64 *)(p + 8) != players[i].id ||
            *(const u64 *)(p + 0x58) != players[i].serial ||
            *(const unsigned short *)(p + 0x48) != players[i].uniform) {
            dprintf(2, "SQUAD_MISMATCH player=%u id=%llu/%u serial=%llu/%llu uniform=%u/%u\n",
                    i, *(const u64 *)(p + 8), players[i].id, *(const u64 *)(p + 0x58), players[i].serial,
                    *(const unsigned short *)(p + 0x48), players[i].uniform);
            return 0;
        }
    }
    for (u32 i = 0; i < 40; ++i)
        if (team[0x110 + i] != s->order[i]) {
            dprintf(2, "SQUAD_MISMATCH order_slot=%u value=%u/%u\n", i, team[0x110 + i], s->order[i]);
            return 0;
        }
    for (u32 variant = 0; variant < 2; ++variant) {
        for (u32 phase = 0; phase < 2; ++phase) {
            const void *formation = team + 0x50 + variant * 0x60 + phase * 0x22;
            for (u32 i = 0; i < 11; ++i) {
                typedef u32 (*GetRole)(const void *, u32);
                typedef const unsigned char *(*GetPosition)(const void *, u32);
                const unsigned char *p = ((GetPosition)(base + 0x82b5f30))(formation, i);
                if (((GetRole)(base + 0x82b5f10))(formation, i) != s->coordinates[variant][phase][i][0] ||
                    p[0] != s->coordinates[variant][phase][i][1] ||
                    p[1] != s->coordinates[variant][phase][i][2]) {
                    dprintf(2, "SQUAD_MISMATCH formation=%u phase=%u slot=%u\n", variant, phase, i);
                    return 0;
                }
            }
        }
    }
    /* Coach IDs use a 16-bit native number. The server card ID includes a
     * category prefix; the native codec and coach lookup (0x823c6ac) retain
     * only this number. Player card numbers instead use their full uint32. */
    u32 coach_number = s->coach_id & 0xffff;
    if (*(const u64 *)(team + 0x148) != coach_number || *(const u64 *)(team + 0x150) != s->coach_id ||
        *(const u64 *)(team + 0x168) != s->coach_serial) {
        dprintf(2, "SQUAD_MISMATCH coach_id=%llu/%u serial=%llu/%llu\n", *(const u64 *)(team + 0x148),
                coach_number, *(const u64 *)(team + 0x168), s->coach_serial);
        return 0;
    }
    return 1;
}

/* Read-only oracle for an already received/decoded native team. The expected
 * DTO is loaded AFTER the native exchange; it is never copied into the engine.
 * This checks metadata only; parameter arrays remain unapplied in the DTO.
 */
__attribute__((visibility("default")))
int peerlink_team_metadata_verify_at(uintptr_t base, uintptr_t team, u32 account, const char *path)
{
    if (!base || !team || !account || !path || peerlink_engine_version() != PEERLINK_ENGINE_1111) return -1;
    int fd = open(path, 0);
    if (fd < 0) return -2;
    SquadHeader header;
    if (!read_all(fd, &header, sizeof(header)) || header.magic != 0x31515350 ||
        header.version != 1 || header.account != account || header.count < 11 || header.count > 40) {
        close(fd); return -3;
    }
    Player *players = calloc(header.count, sizeof(Player));
    if (!players) { close(fd); return -4; }
    unsigned char extra;
    int result = -5;
    if (read_all(fd, players, header.count * sizeof(Player)) && read(fd, &extra, 1) == 0) {
        result = verify(base, (void *)team, &header, players) ? (int)header.count : 0;
        if (result > 0)
            dprintf(2, "RECEIVED_TEAM_METADATA_VERIFIED account=%u players=%u positions=44 parameters_loaded=0\n",
                    account, header.count);
    }
    close(fd); free(players);
    return result;
}

__attribute__((visibility("default")))
int peerlink_squad_import(uintptr_t base, u32 side, u32 account, const char *path)
{
    if (!base || side > 1 || !account || !path || peerlink_engine_version() != PEERLINK_ENGINE_1111) return -1;
    int fd = open(path, 0);
    if (fd < 0) return -2;
    SquadHeader header;
    if (!read_all(fd, &header, sizeof(header)) || header.magic != 0x31515350 ||
        header.version != 1 || header.account != account || header.count < 11 || header.count > 40) {
        close(fd);
        return -3;
    }
    Player *players = calloc(header.count, sizeof(Player));
    if (!players) { close(fd); return -4; }
    unsigned char extra;
    if (!read_all(fd, players, header.count * sizeof(Player)) || read(fd, &extra, 1) != 0) {
        close(fd); free(players); return -5;
    }
    close(fd);
    for (u32 i = 0; i < 40; ++i)
        if (header.order[i] != 255 && header.order[i] >= header.count) { free(players); return -6; }
    for (u32 v = 0; v < 2; ++v)
        for (u32 p = 0; p < 2; ++p)
            for (u32 i = 0; i < 11; ++i)
                if (header.coordinates[v][p][i][0] > 12 || header.coordinates[v][p][i][1] > 255 ||
                    header.coordinates[v][p][i][2] > 255) { free(players); return -7; }
    typedef void (*Construct)(void *);
    typedef void (*SetIdentity)(void *, u64, u64);
    unsigned char *team = calloc(1, 0x2100);
    if (!team) { free(players); return -4; }
    ((Construct)(base + 0x6a9b204))(team);
    ((Construct)(base + 0x6a9b664))(team);
    /* GameTeamId stores the club number in bits 14..31. Construct it using
     * the same original routine as native conversion at 0x8244708. */
    u32 team_identity_flags = 0;
    ((void (*)(void *, const u32 *, const u32 *))(base + 0x6905bcc))
        (team, &team_identity_flags, &header.base_team);
    for (u32 i = 0; i < 69 && header.name[i]; ++i) team[4 + i] = (unsigned char)header.name[i];
    for (u32 i = 0; i < 3 && header.short_name[i]; ++i) team[0x4a + i] = (unsigned char)header.short_name[i];
    ((SetIdentity)(base + 0x68f8454))(team + 0x148, header.coach_id & 0xffff, header.coach_id);
    *(u64 *)(team + 0x168) = header.coach_serial;
    for (u32 i = 0; i < header.count; ++i) {
        unsigned char *p = team + 0x1b0 + i * 0xc8;
        /* Native identity is (number, card ID), not (card ID, serial).
         * CmdStartGame reads card ID at +8 and unique serial at +0x58.
         * The peer codec preserves uniqueId separately from its id object. */
        ((SetIdentity)(base + 0x68f8454))(p, players[i].id, players[i].id);
        *(u64 *)(p + 0x58) = players[i].serial;
        *(unsigned short *)(p + 0x48) = (unsigned short)players[i].uniform;
    }
    *(u32 *)(team + 0x1ac) = header.count;
    for (u32 i = 0; i < 40; ++i) team[0x110 + i] = (unsigned char)header.order[i];
    for (u32 v = 0; v < 2; ++v)
        for (u32 phase = 0; phase < 2; ++phase) {
            void *formation = team + 0x50 + v * 0x60 + phase * 0x22;
            for (u32 i = 0; i < 11; ++i) {
                const u32 *input = header.coordinates[v][phase][i];
                typedef void (*SetRole)(void *, u32, u32);
                typedef void (*Position)(void *, u32, u32);
                typedef void (*SetPosition)(void *, u32, const void *);
                unsigned char position[2];
                ((SetRole)(base + 0x82b5edc))(formation, i, input[0]);
                ((Position)(base + 0x70b2fe0))(position, input[1], input[2]);
                ((SetPosition)(base + 0x82b5ef4))(formation, i, position);
            }
        }
    int result = -8;
    if (verify(base, team, &header, players)) {
        typedef uintptr_t (*Get)(void);
        uintptr_t owner = ((Get)(base + 0x82468d4))();
        if (!owner) {
            ((void (*)(void))(base + 0x82468a4))();
            owner = ((Get)(base + 0x82468d4))();
        }
        if (owner && !*(uintptr_t *)(owner + 0x40))
            ((void (*)(uintptr_t, u32))(base + 0x82468e0))(owner, 0);
        uintptr_t work = owner ? *(uintptr_t *)(owner + 0x40) : 0;
        if (work) {
            void *destination = (void *)(work + 0x318e790 + side * 0x2100);
            ((void (*)(void *, const void *))(base + 0x69c3894))(destination, team);
            if (verify(base, destination, &header, players)) {
                result = (int)header.count;
                dprintf(2, "SQUAD_NATIVE_METADATA_VERIFIED players=%u positions=44 order_slots=40 coach_id=%u parameters_loaded=0\n",
                        header.count, header.coach_id);
            }
        }
    }
    free(team);
    free(players);
    return result;
}

/* Diagnostic archived-data input for the native player cache used by the
 * server-data consumers at 0x78258ec and 0x765edf0. This is not a CmdStartGame
 * response, opponent delivery, a CommonWork database load or match readiness.
 * Every record is constructed/keyed/packed by original code, then copied by
 * the original cache API. Verification repeats lookups after ALL insertions,
 * so vector growth and fallback records cannot produce a setter-only pass.
 */
__attribute__((visibility("default")))
int peerlink_player_cache_import(uintptr_t base, u32 account, const char *path)
{
    if (!base || !account || !path || peerlink_engine_version() != PEERLINK_ENGINE_1111) return -1;
    int fd = open(path, 0);
    if (fd < 0) return -2;
    SquadHeader header;
    if (!read_all(fd, &header, sizeof(header)) || header.magic != 0x31515350 ||
        header.version != 1 || header.account != account || header.count < 11 || header.count > 40) {
        close(fd); return -3;
    }
    Player *players = calloc(header.count, sizeof(Player));
    if (!players) { close(fd); return -4; }
    unsigned char extra;
    if (!read_all(fd, players, header.count * sizeof(Player)) || read(fd, &extra, 1) != 0) {
        close(fd); free(players); return -5;
    }
    close(fd);
    typedef uintptr_t (*Get)(void);
    uintptr_t root = ((Get)(base + 0x7a87db8))();
    if (!root) { free(players); return -6; }
    if (!*(uintptr_t *)(root + 0x28)) {
        /* The original initializer owns this entire group. Refuse a partial
         * group instead of replacing existing objects or writing root links. */
        const u32 slots[] = {0x38, 0x40, 0xb8, 0xc0, 0xa8, 0xd0, 0xe0,
                             0x108, 0x130, 0x138, 0x158, 0x168, 0x170};
        for (u32 i = 0; i < sizeof(slots) / sizeof(slots[0]); ++i)
            if (*(uintptr_t *)(root + slots[i])) { free(players); return -7; }
        ((void (*)(uintptr_t))(base + 0x7a9e57c))(root);
    }
    uintptr_t data = *(uintptr_t *)(root + 0x28);
    uintptr_t cache = data ? ((uintptr_t (*)(uintptr_t))(base + 0x7a729d8))(data) : 0;
    if (!cache) { free(players); return -8; }
    unsigned char *record = calloc(1, 0x1d0);
    if (!record) { free(players); return -4; }
    typedef struct { u32 id, padding; u64 serial, extra; } CacheKey;
    typedef struct { u32 id, padding; u64 serial; } Identity;
    _Static_assert(sizeof(CacheKey) == 24, "native player-cache key");
    typedef void (*LoadParameters)(const uintptr_t *, void *, u32);
    typedef void (*Insert)(uintptr_t, const void *, const CacheKey *);
    typedef uintptr_t (*Lookup)(uintptr_t, const CacheKey *);
    typedef Identity (*GetIdentity)(const void *);
    typedef u32 (*GetParameter)(const void *, u32, u32 *);
    for (u32 i = 0; i < header.count; ++i) {
        if (!players[i].id || !players[i].serial) { free(record); free(players); return -9; }
        CacheKey key = {players[i].id, 0, players[i].serial, 0};
        ((void (*)(void *))(base + 0x709cf54))(record);
        ((void (*)(void *, u64, u64))(base + 0x823fb78))(record, key.id, key.serial);
        uintptr_t parameters[3] = {(uintptr_t)players[i].parameters,
                                  (uintptr_t)(players[i].parameters + 147),
                                  (uintptr_t)(players[i].parameters + 147)};
        ((LoadParameters)(base + 0x7bcb1e4))(parameters, record, 0);
        ((Insert)(base + 0x7a7ba6c))(cache, record, &key);
    }
    int result = (int)header.count;
    for (u32 i = 0; i < header.count; ++i) {
        CacheKey key = {players[i].id, 0, players[i].serial, 0};
        uintptr_t found = ((Lookup)(base + 0x7a7be44))(cache, &key);
        if (!found || found == cache + 0x330) { result = -10; break; }
        Identity identity = ((GetIdentity)(base + 0x68fe720))((void *)found);
        if (identity.id != key.id || identity.serial != key.serial) { result = -11; break; }
        for (u32 j = 0; j < 147; ++j) {
            u32 value = 0;
            if (!((GetParameter)(base + 0x82a84d4))((void *)found, j, &value) ||
                value != players[i].parameters[j]) {
                dprintf(2, "PLAYER_CACHE_MISMATCH player=%u parameter=%u value=%u/%u\n",
                        i, j, value, players[i].parameters[j]);
                result = -12; break;
            }
        }
        if (result < 0) break;
        key.extra = 1; /* A distinct key must resolve to the native fallback. */
        if (((Lookup)(base + 0x7a7be44))(cache, &key) != cache + 0x330) {
            result = -13; break;
        }
    }
    if (result > 0)
        dprintf(2, "PLAYER_CACHE_VERIFIED account=%u players=%u parameters_each=147 missing_keys_rejected=%u\n",
                account, header.count, header.count);
    free(record);
    free(players);
    return result;
}

#ifdef PEERLINK_ENGINE_LAB
#include <string.h>

/* DTO version 2 is a separate 11.2.0 local diagnostic format. */
enum { PARAMETERS_1120 = 149 };
typedef struct { u32 id, uniform; u64 serial; u32 parameters[PARAMETERS_1120], padding; } UpdatedPlayer;
_Static_assert(sizeof(UpdatedPlayer) == 616, "updated player DTO size");
_Static_assert(__builtin_offsetof(UpdatedPlayer, parameters) == 16, "updated player parameter offset");

static int read_updated_squad_dto(const char *path, u32 account, SquadHeader *header,
                                  UpdatedPlayer **records)
{
    int fd = open(path, 0);
    if (fd < 0) return -2;
    if (!read_all(fd, header, sizeof(*header)) || header->magic != 0x31515350 ||
        header->version != 2 || header->account != account || header->count < 11 || header->count > 40) {
        close(fd);
        return -3;
    }
    UpdatedPlayer *players = calloc(header->count, sizeof(*players));
    if (!players) {
        close(fd);
        return -4;
    }
    unsigned char extra;
    int complete = read_all(fd, players, header->count * sizeof(*players)) && read(fd, &extra, 1) == 0;
    close(fd);
    if (!complete) {
        free(players);
        return -5;
    }
    *records = players;
    return 0;
}

static int updated_player_parameters_valid(const UpdatedPlayer *player)
{
    /* Limits obtained from the signed 11.2 getter, tested for all fields. */
    static const u32 head_limits[] = {
        15, 3, 3, 3, 3, 3, 3, 3, 3,
        3, 3, 3, 3, 3, 127, 127, 127, 127,
        127, 127, 127, 127, 127, 127, 127, 127, 127,
        127, 127, 127, 127, 127, 127, 3, 127, 127,
        127, 127, 127, 127, 127, 3, 3, 1, 1,
        3, 63, 255, 255, 7, 3, 3, 7, 15,
        7, 15, 31, 7, 15, 511, 127, 63, 63,
    };
    _Static_assert(sizeof(head_limits) / sizeof(head_limits[0]) == 63, "parameter limits");
    if (!player->id || !player->serial || player->uniform > 65535 || player->padding) return 0;
    for (u32 i = 0; i < PARAMETERS_1120; ++i) {
        u32 limit = i < 63 ? head_limits[i] : (i < 146 ? 1 : 1023);
        if (player->parameters[i] > limit) return 0;
    }
    return 1;
}

/* Lab-only round trip through the signed 11.2 loader and reader. Original
 * 0x7d89458 reads exactly 149 u32 values. Its setter at 0x84e2424 and the
 * getter at 0x84e1854 access a standalone 0x38-byte packed parameter bank.
 * This entry point never installs a team or inserts a cache record. */
__attribute__((visibility("default")))
int peerlink_squad_parameters_verify_1120(uintptr_t base, u32 account, const char *path)
{
    if (!base || !account || !path || peerlink_engine_version() != PEERLINK_ENGINE_1120) return -1;
    SquadHeader header;
    UpdatedPlayer *players;
    int result = read_updated_squad_dto(path, account, &header, &players);
    if (result < 0) return result;
    result = (int)header.count;
    typedef void (*LoadParameters)(const uintptr_t *, void *, u32);
    typedef u32 (*GetParameter)(const void *, u32, u32 *);
    for (u32 i = 0; i < header.count; ++i) {
        if (!updated_player_parameters_valid(&players[i])) { result = -6; break; }
        const u32 *values = players[i].parameters;
        uintptr_t parameters[3] = {(uintptr_t)values, (uintptr_t)(values + PARAMETERS_1120),
                                  (uintptr_t)(values + PARAMETERS_1120)};
        _Alignas(u64) u32 packed[0x38 / sizeof(u32)] = {0};
        ((LoadParameters)(base + 0x7d89458))(parameters, packed, 0);
        for (u32 j = 0; j < PARAMETERS_1120; ++j) {
            u32 value = 0;
            if (!((GetParameter)(base + 0x84e1854))(packed, j, &value) || value != values[j]) {
                dprintf(2, "SQUAD_PARAMETER_MISMATCH version=11.2.0 player=%u parameter=%u value=%u/%u\n",
                        i, j, value, values[j]);
                result = -7;
                break;
            }
        }
        if (result < 0) break;
    }
    if (result > 0)
        dprintf(2, "SQUAD_PARAMETERS_VERIFIED version=11.2.0 players=%u parameters_each=%u\n",
                header.count, PARAMETERS_1120);
    free(players);
    return result;
}

enum {
    UPDATED_TEAM_SIZE = 0x2240,
    UPDATED_TEAM_COACH = 0x148,
    UPDATED_TEAM_COUNT = 0x1ac,
    UPDATED_TEAM_PLAYERS = 0x1b0,
    UPDATED_PLAYER_STRIDE = 0xd0,
    UPDATED_PLAYER_SERIAL = 0x60,
};

typedef struct {
    void (*construct)(void *);
    void (*destroy)(void *);
    void *(*copy)(void *, const void *);
    void (*set_club)(void *, const u32 *, const u32 *);
    void (*set_identity)(void *, u64, u64);
    void (*set_role)(void *, u32, u32);
    void (*position)(void *, u32, u32);
    void (*set_position)(void *, u32, const void *);
    u32 (*get_role)(const void *, u32);
    const unsigned char *(*get_position)(const void *, u32);
} UpdatedTeamApi;

static int updated_team_metadata_valid(const SquadHeader *header, const UpdatedPlayer *players)
{
    if (!header->base_team || header->base_team > 0x3ffff || !header->coach_id ||
        !header->coach_serial || header->coach_serial > 0x7fffffffffffffffULL ||
        !memchr(header->name, 0, 70) || !memchr(header->short_name, 0, 4)) return 0;

    u64 used = 0;
    for (u32 i = 0; i < 40; ++i) {
        u32 slot = header->order[i];
        if (slot == 255 && i >= 11) continue;
        if (slot >= header->count || (used & (1ULL << slot))) return 0;
        used |= 1ULL << slot;
    }
    for (u32 i = 0; i < header->count; ++i) {
        const UpdatedPlayer *player = &players[i];
        if (!player->id || !player->serial || player->serial > 0x7fffffffffffffffULL ||
            player->uniform > 65535 || player->padding) return 0;
        for (u32 j = 0; j < i; ++j)
            if (players[j].id == player->id && players[j].serial == player->serial) return 0;
    }
    for (u32 variant = 0; variant < 2; ++variant)
        for (u32 phase = 0; phase < 2; ++phase)
            for (u32 i = 0; i < 11; ++i) {
                const u32 *input = header->coordinates[variant][phase][i];
                if (input[0] > 12 || input[1] > 255 || input[2] > 255) return 0;
            }
    return 1;
}

static int updated_team_metadata_matches(const UpdatedTeamApi *api, const unsigned char *team,
                                         const SquadHeader *header, const UpdatedPlayer *players)
{
    if ((*(const u32 *)team >> 14) != header->base_team ||
        *(const u32 *)(team + UPDATED_TEAM_COUNT) != header->count ||
        strncmp((const char *)team + 4, header->name, 70) ||
        strncmp((const char *)team + 0x4a, header->short_name, 4)) return 0;

    const unsigned char *coach = team + UPDATED_TEAM_COACH;
    if (*(const u64 *)coach != (header->coach_id & 0xffff) ||
        *(const u64 *)(coach + 8) != header->coach_id ||
        *(const u64 *)(coach + 0x20) != header->coach_serial) return 0;

    for (u32 i = 0; i < header->count; ++i) {
        const unsigned char *row = team + UPDATED_TEAM_PLAYERS + i * UPDATED_PLAYER_STRIDE;
        if (*(const u64 *)row != players[i].id || *(const u64 *)(row + 8) != players[i].id ||
            *(const unsigned short *)(row + 0x48) != players[i].uniform ||
            *(const u64 *)(row + UPDATED_PLAYER_SERIAL) != players[i].serial) return 0;
    }
    for (u32 i = 0; i < 40; ++i)
        if (team[0x110 + i] != header->order[i]) return 0;

    for (u32 variant = 0; variant < 2; ++variant)
        for (u32 phase = 0; phase < 2; ++phase) {
            const void *formation = team + 0x50 + variant * 0x60 + phase * 0x22;
            for (u32 i = 0; i < 11; ++i) {
                const u32 *input = header->coordinates[variant][phase][i];
                const unsigned char *position = api->get_position(formation, i);
                if (api->get_role(formation, i) != input[0] || position[0] != input[1] ||
                    position[1] != input[2]) return 0;
            }
        }
    return 1;
}

static void updated_team_metadata_construct(const UpdatedTeamApi *api, unsigned char *team,
                                             const SquadHeader *header, const UpdatedPlayer *players)
{
    api->construct(team);
    const u32 club_flags = 0;
    api->set_club(team, &club_flags, &header->base_team);
    memcpy(team + 4, header->name, strlen(header->name) + 1);
    memcpy(team + 0x4a, header->short_name, strlen(header->short_name) + 1);

    unsigned char *coach = team + UPDATED_TEAM_COACH;
    api->set_identity(coach, header->coach_id & 0xffff, header->coach_id);
    *(u64 *)(coach + 0x20) = header->coach_serial;
    for (u32 i = 0; i < header->count; ++i) {
        unsigned char *row = team + UPDATED_TEAM_PLAYERS + i * UPDATED_PLAYER_STRIDE;
        api->set_identity(row, players[i].id, players[i].id);
        *(unsigned short *)(row + 0x48) = (unsigned short)players[i].uniform;
        *(u64 *)(row + UPDATED_PLAYER_SERIAL) = players[i].serial;
    }
    *(u32 *)(team + UPDATED_TEAM_COUNT) = header->count;
    for (u32 i = 0; i < 40; ++i) team[0x110 + i] = (unsigned char)header->order[i];

    for (u32 variant = 0; variant < 2; ++variant)
        for (u32 phase = 0; phase < 2; ++phase) {
            void *formation = team + 0x50 + variant * 0x60 + phase * 0x22;
            for (u32 i = 0; i < 11; ++i) {
                const u32 *input = header->coordinates[variant][phase][i];
                _Alignas(2) unsigned char position[2];
                api->set_role(formation, i, input[0]);
                api->position(position, input[1], input[2]);
                api->set_position(formation, i, position);
            }
        }

}

static int updated_team_metadata_roundtrip(const UpdatedTeamApi *api, unsigned char *team,
                                           unsigned char *copy, const SquadHeader *header,
                                           const UpdatedPlayer *players)
{
    updated_team_metadata_construct(api, team, header, players);
    api->construct(copy);
    int valid = api->copy(copy, team) == copy && updated_team_metadata_matches(api, copy, header, players);
    api->destroy(copy);
    api->destroy(team);
    return valid;
}

static UpdatedTeamApi updated_team_api(uintptr_t base)
{
    return (UpdatedTeamApi) {
        .construct = (void (*)(void *))(base + 0x6bedb0c),
        .destroy = (void (*)(void *))(base + 0x6bedd38),
        .copy = (void *(*)(void *, const void *))(base + 0x6b1579c),
        .set_club = (void (*)(void *, const u32 *, const u32 *))(base + 0x6a58808),
        .set_identity = (void (*)(void *, u64, u64))(base + 0x6a4b088),
        .set_role = (void (*)(void *, u32, u32))(base + 0x84f06f4),
        .position = (void (*)(void *, u32, u32))(base + 0x720aa00),
        .set_position = (void (*)(void *, u32, const void *))(base + 0x84f070c),
        .get_role = (u32 (*)(const void *, u32))(base + 0x84f0728),
        .get_position = (const unsigned char *(*)(const void *, u32))(base + 0x84f0748),
    };
}

/* Verify the pinned 11.2 team constructor and copy on two private scratch
 * records. Only roster/coach metadata, display names and formation coordinates
 * enter those records. No live team, roster or connection is modified. The
 * original constructor may initialize its own static defaults on first use. */
__attribute__((visibility("default")))
int peerlink_squad_metadata_verify_1120(uintptr_t base, u32 account, const char *path)
{
    if (!base || !account || !path || peerlink_engine_version() != PEERLINK_ENGINE_1120) return -1;
    SquadHeader header;
    UpdatedPlayer *players;
    int result = read_updated_squad_dto(path, account, &header, &players);
    if (result < 0) return result;
    if (!updated_team_metadata_valid(&header, players)) {
        free(players);
        return -6;
    }
    unsigned char *teams = calloc(2, UPDATED_TEAM_SIZE);
    if (!teams) {
        free(players);
        return -4;
    }
    const UpdatedTeamApi api = updated_team_api(base);
    result = updated_team_metadata_roundtrip(&api, teams, teams + UPDATED_TEAM_SIZE, &header, players)
        ? (int)header.count : -7;
    if (result > 0)
        dprintf(2, "SQUAD_METADATA_SCRATCH_VERIFIED version=11.2.0 players=%u positions=44 order_slots=40\n",
                header.count);
    free(teams);
    free(players);
    return result;
}

/* Test-only installation into an already initialized disposable 11.2 engine.
 * The two slots and size are read from original function 0x7ced9bc; the
 * destination is owned by the engine and must not be destroyed here. */
__attribute__((visibility("default")))
int peerlink_squad_metadata_install_1120_lab(uintptr_t base, u32 side, u32 account, const char *path)
{
    if (!base || side > 1 || !account || !path || peerlink_engine_version() != PEERLINK_ENGINE_1120) return -1;
    SquadHeader header;
    UpdatedPlayer *players;
    int result = read_updated_squad_dto(path, account, &header, &players);
    if (result < 0) return result;
    if (!updated_team_metadata_valid(&header, players)) { free(players); return -6; }
    unsigned char *team = calloc(1, UPDATED_TEAM_SIZE);
    if (!team) { free(players); return -4; }
    const UpdatedTeamApi api = updated_team_api(base);
    uintptr_t owner = ((uintptr_t (*)(void))(base + 0x847fb58))();
    uintptr_t work = owner ? *(uintptr_t *)(owner + 0x40) : 0;
    if (!work) {
        result = -8;
    } else {
        unsigned char *destination = (unsigned char *)(work + 0x3195ce8 + side * UPDATED_TEAM_SIZE);
        updated_team_metadata_construct(&api, team, &header, players);
        result = api.copy(destination, team) == destination &&
            updated_team_metadata_matches(&api, destination, &header, players) ? (int)header.count : -9;
        api.destroy(team);
    }
    free(team);
    free(players);
    return result;
}

__attribute__((visibility("default")))
int peerlink_squad_metadata_verify_live_1120_lab(uintptr_t base, u32 side, u32 account, const char *path)
{
    if (!base || side > 1 || !account || !path || peerlink_engine_version() != PEERLINK_ENGINE_1120) return -1;
    SquadHeader header;
    UpdatedPlayer *players;
    int result = read_updated_squad_dto(path, account, &header, &players);
    if (result < 0) return result;
    if (!updated_team_metadata_valid(&header, players)) { free(players); return -6; }
    const UpdatedTeamApi api = updated_team_api(base);
    uintptr_t owner = ((uintptr_t (*)(void))(base + 0x847fb58))();
    uintptr_t work = owner ? *(uintptr_t *)(owner + 0x40) : 0;
    if (!work) result = -8;
    else {
        const unsigned char *team = (const unsigned char *)(work + 0x3195ce8 + side * UPDATED_TEAM_SIZE);
        result = updated_team_metadata_matches(&api, team, &header, players) ? (int)header.count : 0;
    }
    free(players);
    return result;
}

/* Test-only insertion/lookup through the original 11.2 player cache.
 * All records are checked after insertion so vector growth cannot hide a
 * failed copy. Each fixture must be fully validated before cache mutation. */
__attribute__((visibility("default")))
int peerlink_player_cache_1120_lab(uintptr_t base, u32 account, const char *path, int install)
{
    if (!base || !account || !path || (install != 0 && install != 1) ||
        peerlink_engine_version() != PEERLINK_ENGINE_1120) return -1;
    SquadHeader header;
    UpdatedPlayer *players;
    int result = read_updated_squad_dto(path, account, &header, &players);
    if (result < 0) return result;
    if (!updated_team_metadata_valid(&header, players)) { free(players); return -6; }
    for (u32 i = 0; i < header.count; ++i)
        if (!updated_player_parameters_valid(&players[i])) { free(players); return -6; }

    typedef uintptr_t (*Get)(void);
    uintptr_t root = ((Get)(base + 0x7c46718))();
    if (!root) { free(players); return -7; }
    if (!*(uintptr_t *)(root + 0x28) && install) {
        const u32 slots[] = {0x38, 0x40, 0xb8, 0xc0, 0xa8, 0xd0, 0xe0,
                             0x108, 0x130, 0x138, 0x158, 0x168, 0x170};
        for (u32 i = 0; i < sizeof(slots) / sizeof(slots[0]); ++i)
            if (*(uintptr_t *)(root + slots[i])) { free(players); return -8; }
        ((void (*)(uintptr_t))(base + 0x7c5c274))(root);
    }
    uintptr_t data = *(uintptr_t *)(root + 0x28);
    uintptr_t cache = data ? ((uintptr_t (*)(uintptr_t))(base + 0x7c312e0))(data) : 0;
    if (!cache) { free(players); return -9; }
    typedef struct { u32 id, padding; u64 serial, extra; } CacheKey;
    typedef struct { u32 id, padding; u64 serial; } Identity;
    _Static_assert(sizeof(CacheKey) == 24, "native player-cache key");
    typedef void (*LoadParameters)(const uintptr_t *, void *, u32);
    typedef void (*Insert)(uintptr_t, const void *, const CacheKey *);
    typedef uintptr_t (*Lookup)(uintptr_t, const CacheKey *);
    typedef Identity (*GetIdentity)(const void *);
    typedef u32 (*GetParameter)(const void *, u32, u32 *);

    if (install) {
        unsigned char *record = calloc(1, 0x1d0);
        if (!record) { free(players); return -4; }
        for (u32 i = 0; i < header.count; ++i) {
            CacheKey key = {players[i].id, 0, players[i].serial, 0};
            ((void (*)(void *))(base + 0x71f4950))(record);
            ((void (*)(void *, u64, u64))(base + 0x8478ddc))(record, key.id, key.serial);
            uintptr_t values[3] = {(uintptr_t)players[i].parameters,
                                   (uintptr_t)(players[i].parameters + PARAMETERS_1120),
                                   (uintptr_t)(players[i].parameters + PARAMETERS_1120)};
            ((LoadParameters)(base + 0x7d89458))(values, record, 0);
            ((Insert)(base + 0x7c3a374))(cache, record, &key);
        }
        free(record);
    }

    result = (int)header.count;
    for (u32 i = 0; i < header.count; ++i) {
        CacheKey key = {players[i].id, 0, players[i].serial, 0};
        uintptr_t found = ((Lookup)(base + 0x7c3a74c))(cache, &key);
        if (!found || found == cache + 0x330) { result = -10; break; }
        Identity identity = ((GetIdentity)(base + 0x6a5135c))((void *)found);
        if (identity.id != key.id || identity.serial != key.serial) { result = -11; break; }
        for (u32 j = 0; j < PARAMETERS_1120; ++j) {
            u32 value = 0;
            if (!((GetParameter)(base + 0x84e1854))((void *)found, j, &value) ||
                value != players[i].parameters[j]) { result = -12; break; }
        }
        if (result < 0) break;
        key.extra = 1;
        if (((Lookup)(base + 0x7c3a74c))(cache, &key) != cache + 0x330) { result = -13; break; }
    }
    free(players);
    return result;
}
#endif /* PEERLINK_ENGINE_LAB */
