/* Participant IDs supplied from the current server-selected room.
 * Other profile fields retain native defaults until TaskSyncUserData runs. */
#include "engine_version.h"

typedef __SIZE_TYPE__ size_t; typedef __UINTPTR_TYPE__ uintptr_t; typedef unsigned int u32;
extern void *calloc(size_t,size_t); extern void free(void*);
#define ORIGINAL(old, current) (base + (version == PEERLINK_ENGINE_1120 ? (current) : (old)))

__attribute__((visibility("default")))
u32 peerlink_lab_uid_participants(uintptr_t base, u32 host, u32 away, u32 self)
{
    if (!base || !host || !away || host == away || (self != host && self != away)) return 0;
    int version = peerlink_engine_version();
    if (version != PEERLINK_ENGINE_1111 && version != PEERLINK_ENGINE_1120) return 0;
    typedef uintptr_t (*Get)(void);
    typedef void (*Construct)(void *);
    uintptr_t root = ((Get)ORIGINAL(0x7a87db8, 0x7c46718))();
    if (!root || !*(uintptr_t *)(root + 0x20)) return 0;
    if (!*(uintptr_t *)(root + 0x70)) {
        if (*(uintptr_t *)(root + 0x60) || *(uintptr_t *)(root + 0x68)) return 0;
        ((void (*)(uintptr_t))ORIGINAL(0x7a9f080, 0x7c5cd78))(root);
    }
    uintptr_t user_model = ((Get)ORIGINAL(0x7ac2488, 0x7c806d0))();
    if (!user_model) return 0;
    unsigned char *users = calloc(2, 0x438), *input = calloc(1, 0xa48);
    if (!users || !input) { free(users); free(input); return 0; }
    for (u32 i = 0; i < 2; ++i) {
        ((Construct)ORIGINAL(0x7ad6c9c, 0x7c98584))(users + i * 0x438);
        *(u32 *)(users + i * 0x438 + 0x410) = i ? away : host;
    }
    ((Construct)ORIGINAL(0x7a579bc, 0x7c162b4))(input);
    *(u32 *)(input + 0x2c) = self == host ? 0 : 1;
    typedef void (*CopyRange)(void *, const void *, const void *);
    for (u32 i = 0; i < 2; ++i)
        ((CopyRange)ORIGINAL(0x776a614, 0x78e3ba0))(input + 0x30 + i * 0x18,
                                       users + i * 0x438, users + (i + 1) * 0x438);
    const void *local_user = users + (self == host ? 0 : 0x438);
    // The new setter performs the same UserInfo copy at model + 0x260
    // and handles display-name synchronization without a third argument.
    if (version == PEERLINK_ENGINE_1120)
        ((void (*)(uintptr_t, const void *))(base + 0x7c81adc))(user_model, local_user);
    else
        ((void (*)(uintptr_t, const void *, u32))(base + 0x7ac3894))(user_model, local_user, 1);
    ((void (*)(uintptr_t, const void *))ORIGINAL(0x7a58894, 0x7c1718c))
        (*(uintptr_t *)(root + 0x20) + 0x18, input);
    /* Original reset destroys copied UserInfo entries and empties the vectors;
     * their storage is still owned by the temporary input and released here. */
    ((Construct)ORIGINAL(0x7a57b1c, 0x7c16414))(input);
    for (u32 i = 0; i < 4; ++i) {
        uintptr_t storage = *(uintptr_t *)(input + 0x30 + i * 0x18);
        if (storage) ((void (*)(uintptr_t))ORIGINAL(0x2f376d4, 0x2f826e4))(storage);
    }
    for (u32 i = 0; i < 2; ++i)
        ((Construct)ORIGINAL(0x7ad70ac, 0x7c98994))(users + i * 0x438);
    free(input); free(users);
    return 1;
}
