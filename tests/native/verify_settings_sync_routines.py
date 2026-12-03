#!/usr/bin/env python3
"""Verify pinned old/new original match-settings task entry points and layout.

This checks specific instructions and relocated vtable entries, not behavior.
"""
import sys
from verify_native_client_layout import Binary, branch_target, global_address

MASKS = (
    (0x7c000000, 0x14000000, 0xfc000000),
    (0x1f000000, 0x10000000, 0x9f00001f),
    (0x3b000000, 0x18000000, 0xff00001f),
    (0x1f000000, 0x11000000, 0xffc003ff),
    (0x3b000000, 0x39000000, 0xffc003ff),
)


def normalize(word):
    for mask, value, keep in MASKS:
        if word & mask == value:
            return word & keep
    return word


if len(sys.argv) != 3:
    raise SystemExit(__doc__)
old, new = (Binary(path) for path in sys.argv[1:])
assert old.sha256 == "2cea0c85344d7d7f295aea1c2353621f02db78dbccd888a0a21a0508ac330659"
assert new.sha256 == "1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4"
for name, a, b, size, allowed in (
    ("factory", 0x7b3e278, 0x7d0034c, 576, [0x44, 0x19c]),
    ("constructor", 0x7b3e4c4, 0x7d00598, 716, [0x9c]),
    ("update", 0x7b3f0f8, 0x7d011cc, 512, [0x64]),
):
    left = tuple(map(normalize, old.words(a, size // 4)))
    right = tuple(map(normalize, new.words(b, size // 4)))
    assert [4 * i for i, (x, y) in enumerate(zip(left, right)) if x != y] == allowed
    for offset in allowed:
        assert old.words(a + offset, 1) == (0x52800e02,)  # old source path length
        assert new.words(b + offset, 1) == (0x52800f02,)  # updated path length
    print(f"{name}: expected relocation-normalized structure matched")

for binary, factory, slot, getter, constructor, attach, table, tick in (
    (old, 0x7b3e278, 0xa5c8310, 0x7b2a3a8, 0x7b3e4c4, 0x822b6d0, 0x990c778, 0x7b3f0f8),
    (new, 0x7d0034c, 0xa884b28, 0x7cec434, 0x7d00598, 0x84639d0, 0x9ba8120, 0x7d011cc),
):
    assert global_address(factory + 0x18, binary.words(factory + 0x18, 1)[0],
                          binary.words(factory + 0x24, 1)[0]) == slot
    for offset, target in ((0x104, getter), (0x11c, constructor), (0x12c, attach)):
        assert branch_target(factory + offset, binary.words(factory + offset, 1)[0]) == target
    assert binary.relative_relocation(table) == tick
    assert binary.words(constructor + 0x44, 1) == (0xb900727f,)  # state at +0x70
    assert binary.words(tick + 0x28, 1) == (0xb9407268,)  # read state at +0x70
print("Task slot, owner, update entry and state field verified in both versions.")
