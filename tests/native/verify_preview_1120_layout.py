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
