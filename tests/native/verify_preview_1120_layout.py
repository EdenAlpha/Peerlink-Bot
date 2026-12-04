#!/usr/bin/env python3
"""Check the old and new original preview-menu tick used by the lab hook."""
import sys

from verify_native_client_layout import Binary, adrp_add_address, branch_target, global_address

if len(sys.argv) != 3:
    raise SystemExit("usage: verify_preview_1120_layout.py OLD_ENGINE NEW_ENGINE")
old, new = (Binary(path) for path in sys.argv[1:])
assert old.sha256 == "2cea0c85344d7d7f295aea1c2353621f02db78dbccd888a0a21a0508ac330659"
assert new.sha256 == "1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4"

def normalize(word):
    for mask, value, keep in (
        (0x7c000000, 0x14000000, 0xfc000000),
        (0x1f000000, 0x10000000, 0x9f00001f),
        (0x3b000000, 0x18000000, 0xff00001f),
        (0x1f000000, 0x11000000, 0xffc003ff),
        (0x3b000000, 0x39000000, 0xffc003ff),
    ):
        if word & mask == value:
            return word & keep
    return word

old_tick, new_tick, size = 0x3ac97c8, 0x3bcad34, 1528
assert tuple(map(normalize, old.words(old_tick, size // 4))) == tuple(
    map(normalize, new.words(new_tick, size // 4)))
# Preserve exact instructions for the actor fields read by preview_host.cpp;
# normalization above deliberately ignores immediate offsets.
for offset in (0x2c, 0x38, 0x64, 0x12c, 0x198, 0x2b4, 0x304, 0x3a4):
    assert old.words(old_tick + offset, 1) == new.words(new_tick + offset, 1)
print("Pinned preview menu ticks match; actor-field instructions are unchanged.")

# These are the three original calls that enter flow state 7. The lab hook
# replaces only these calls and invokes the same setter before observing it.
for site in (0x6bf8ea0, 0x6bf93cc, 0x6bf93f4):
    before, argument, call = new.words(site - 8, 3)
    assert (before, argument) == (0xaa1303e0, 0x528000e1)
    assert branch_target(site, call) == 0x6bf5138
print("Updated introduction state transitions match the lab hook's call sites.")

# Both constructors publish their match object in the profile's global slot.
# The first setup instruction also references the same phase-field offset.
for image, ctor, adrp, slot in (
    (old, 0x6971e8c, 0x69722fc, 0xa533ec0),
    (new, 0x6ac4ac8, 0x6ac4f3c, 0xa7eec10),
):
    assert global_address(adrp, image.words(adrp, 1)[0], image.words(adrp + 0x10, 1)[0]) == slot
    assert image.words(ctor + 0x6c, 2) == (0x9104e269, 0xf900b67f)
print("Pinned match constructors publish the expected globals and use phase offset 0x138.")

# The original updated presentation step builds event 0x0105001d and posts
# it through the same task manager and enqueue routine used by the host.
assert new.words(0x34939f0, 2) == (0x528003b4, 0x72a020b4)
assert branch_target(0x3493a6c, new.words(0x3493a6c, 1)[0]) == 0x846163c
assert new.words(0x3493a70, 2) == (0x2a1403e1, 0xaa1f03e2)
assert branch_target(0x3493a78, new.words(0x3493a78, 1)[0]) == 0x8461a38
assert adrp_add_address(0x8461640, *new.words(0x8461640, 2)) == 0xa8b8a28
assert adrp_add_address(0x6a4d53c, *new.words(0x6a4d53c, 2)) == 0x9cf6bd8
assert new.words(0x6a4d544, 2) == (0xf9400100, 0xd65f03c0)
assert new.words(0x7169184, 1) == (0xf9400400,)  # command service's inner object at +8
print("Updated presentation event, task manager and command service references verified.")

assert new.words(0x7169074, 1) == (0xf9405128,)  # controller at inner +0xa0
assert new.relative_relocation(0x9b45bd0) == 0x716cf44
assert new.words(0x716cf44, 2) == (0xb9403000, 0xd65f03c0)  # frame at controller +0x30
# The updated command controller tests the same stop flags as 11.1.1.
assert new.words(0x716cf98, 1) == (0x39412408,)  # stopped at +0x49
assert new.words(0x716cfa4, 1) == (0x39411408,)  # pending stop at +0x45
assert global_address(0x6cb59b8, *new.words(0x6cb59b8, 2)) == 0xa7fc5c0
assert branch_target(0x6ba295c, new.words(0x6ba295c, 1)[0]) == 0x6c11258
assert new.words(0x6ba2960, 1) == (0xf9017e74,)  # match holds its core at +0x2f8
assert adrp_add_address(0x6c112a4, *new.words(0x6c112a4, 2)) == 0x9b30aa0
assert adrp_add_address(0x6c4798c, *new.words(0x6c4798c, 2)) == 0x9b30f10
assert adrp_add_address(0x6c479c8, *new.words(0x6c479c8, 2)) == 0xa84b710
assert new.words(0x6c479d0, 1) == (0xf900b513,)  # ball manager at bank +0x168
assert adrp_add_address(0x72de298, *new.words(0x72de298, 2)) == 0x9b490f8
assert adrp_add_address(0x72de3f0, *new.words(0x72de3f0, 2)) == 0xa84b710
assert new.words(0x72de3f8, 2) == (0x8b080d28, 0xf900b913)  # player array at bank +0x170
print("Pinned current match core, command frame, player and ball manager ownership verified.")

# The normal ball-placement call passes the live ball as x0 and a position
# vector as x1. Both original versions copy that vector into ball+0x30 and
# clear the adjacent vector at ball+0x3c. This checks the test reader against
# the game's own writes, including the unmasked field offsets.
for image, call, place, zero in (
    (old, 0x6af6d0c, 0x6f57860, 0x6984350),
    (new, 0x6c49cfc, 0x70ae604, 0x6ad716c),
):
    assert image.words(call - 0x64, 1) == (0x91016014,)  # ball-manager context at +0x58
    assert image.words(call - 12, 3) == (0x9100a3e1, 0xd10063a2, 0xaa1703e0)
    assert branch_target(call, image.words(call, 1)[0]) == place
    assert image.words(call - 0x20, 1) == (0xf9400317,)  # ball from the current slot
    # The same routine iterates the three ball-manager slots at +0x38.
    assert image.words(call + 0x20, 2) == (0x910006b5, 0xf1000ebf)
    assert image.words(call + 0x2c, 2) == (0x8b150e78, 0xf8438f00)
    assert image.words(place + 0x10, 2) == (0xaa0003f3, 0x9100f000)
    assert branch_target(place + 0x20, image.words(place + 0x20, 1)[0]) == zero
    assert image.words(zero, 3) == (0x2f00e400, 0x2f00e401, 0x2f00e402)
    assert image.words(place + 0x2c, 7) == (
        0xf94002c8, 0xaa1303f4, 0xb9400ac9, 0x5280e00a,
        0xf8030e88, 0x91026296, 0xb9000a89,
    )
print("Both original ball-placement routines write the position and velocity fields read by the pass test.")

# The lab's selected-player observer follows the same cursor getters as the
# working 11.1 bot. Verify the original +0x340 cursor pointer and +0x10
# player index without normalizing away the object-field immediates.
for old_pc, new_pc, expected in (
    (0x698f7f0, 0x6ae26f8, (0x910cc000, 0x1400011c)),
    (0x698fc64, 0x6ae2b6c, (0xf9400800, 0xd65f03c0)),
    (0x6a4eb78, 0x6ba08bc, (0xb9401000, 0xd65f03c0)),
    (0x698fac0, 0x6ae29c8, (0x1400006d,)),
):
    assert old.words(old_pc, len(expected)) == new.words(new_pc, len(expected)) == expected
print("Old and updated local-controller cursor and selected-player getters match.")

# The game-thread observation follows the updated selector's first matching
# local pad across all 24 records. Pin the pad field, record stride, and the
# selector's first and last comparisons, as well as the local-pad getter.
assert new.words(0x6ae2b74, 2) == (0xb9400800, 0xd65f03c0)  # cursor +8: pad
assert new.words(0x6ae2b7c, 6) == (
    0x528002e8, 0x71005c3f, 0x1a883028, 0x52801a09, 0x9ba90100, 0xd65f03c0,
)  # 24 records, stride 0xd0
assert branch_target(0x6ae271c, new.words(0x6ae271c, 1)[0]) == 0x6ae29c8
assert branch_target(0x6ae2720, new.words(0x6ae2720, 1)[0]) == 0x6ae2b74
assert new.words(0x6ae2728, 2) == (0x6b13001f, 0x54001440)
assert branch_target(0x6ae29a4, new.words(0x6ae29a4, 1)[0]) == 0x6ae29c8
assert branch_target(0x6ae29a8, new.words(0x6ae29a8, 1)[0]) == 0x6ae2b74
assert new.words(0x6ae29ac, 3) == (0x6b13001f, 0x1a940695, 0x2a1503e0)
assert branch_target(0x845bb8c, new.words(0x845bb8c, 1)[0]) == 0x68c3c40
assert new.words(0x845bb90, 2) == (0x71000c1f, 0x1a8083e0)
print("Updated frame observer uses the original 24-slot local-pad selection.")

# Both original command drivers advance the controller's +0x30 frame only
# after dispatch. The following call is therefore the earliest pinned point
# in this routine where an observer could see the next frame number. Runtime
# observation is still needed to prove which world data exists at that point.
for image, start, helper in ((old, 0x70180d8, 0x7018a28), (new, 0x716ea6c, 0x716f3bc)):
    assert image.words(start, 4) == (0xb9403268, 0xb9002a7f, 0x11000508, 0xb9003268)
    assert branch_target(start + 0x10, image.words(start + 0x10, 1)[0]) == helper
    assert image.words(start + 0x14, 1) == (0xb9003660,)
# The 11.2 helper is a no-argument lookup: it fetches the simulation global
# itself before using the returned pointer. Its w0 result is stored by the
# caller. This pins the wrapper's calling convention as well as its call site.
assert new.words(0x716f3bc, 2) == (0xa9bf7bfd, 0x910003fd)
assert branch_target(0x716f3c4, new.words(0x716f3c4, 1)[0]) == 0x716e088
assert branch_target(0x716e090, new.words(0x716e090, 1)[0]) == 0x6ae26e8
assert new.words(0x716e098, 1) == (0x17e92035,)  # tail branch to 0x6bb616c
assert new.words(0x6ae26f0, 2) == (0xf9400100, 0xd65f03c0)
print("Old and updated dispatchers both advance the command frame after dispatch.")

# The old and updated possession readers follow the same ball-context pointer
# and expose the same player-index field at +0x28780.
assert old.words(0x699245c, 2) == new.words(0x6ae5368, 2) == (0xf9400800, 0xd65f03c0)
assert old.words(0x6b60a00, 3) == new.words(0x6cb417c, 3) == (0x9140a008, 0x911e0100, 0xd65f03c0)
assert old.words(0x72c745c, 2) == new.words(0x7420af4, 2) == (0x52862208, 0x8b080000)
print("Old and updated possession-reader fields match.")

# Both versions fetch the indexed player and then add 0x10, 0xd8 and 0x4f4
# to reach its canonical position. Their sum is the reader's +0x5dc.
for image, caller, player_getter, component, position in (
    (old, 0x6b007d8, 0x69c5228, 0x6b01114, 0x6a9d2ac),
    (new, 0x6c537c8, 0x6b17138, 0x6c54100, 0x6befbc8),
):
    assert branch_target(caller, image.words(caller, 1)[0]) == player_getter
    assert image.words(caller + 8, 1) == (0x91004000,)
    assert branch_target(caller + 12, image.words(caller + 12, 1)[0]) == component
    assert branch_target(caller + 24, image.words(caller + 24, 1)[0]) == position
    assert image.words(component, 2) == (0x91036000, 0xd65f03c0)
    assert image.words(position, 2) == (0x9113d000, 0xd65f03c0)
print("Old and updated player-position paths both resolve to player+0x5dc.")

assert old.words(0x72ea4dc, 2) == (0x39034c01, 0xd65f03c0)
assert new.words(0x7443d90, 2) == (0x3903cc01, 0xd65f03c0)
assert new.words(0x84cd2d8, 2) == (0x39040801, 0xd65f03c0)
assert branch_target(0x6baf4b4, new.words(0x6baf4b4, 1)[0]) == 0x7443d90
assert adrp_add_address(0x6ae26e8, *new.words(0x6ae26e8, 2)) == 0xa848b98
assert new.words(0x6ae7bac, 2) == (0x91158000, 0x17fff5ec)
assert new.words(0x6ae5360, 2) == (0xf9400800, 0xd65f03c0)
print("Updated controller setting moved from +0xd3 to +0xf3; original setters and getter verified.")
