#!/usr/bin/env python3
"""Check pinned 11.1.1 and 11.2.0 match-rules entry points and selected layout.

Relocation-normalized similarity is not a substitute for exercising the
actual engine or checking every structure field. No game code is executed.
"""
import sys
from verify_native_client_layout import Binary, global_address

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
old, updated = (Binary(path) for path in sys.argv[1:])
assert old.sha256 == "2cea0c85344d7d7f295aea1c2353621f02db78dbccd888a0a21a0508ac330659"
assert updated.sha256 == "1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4"

for name, left, right, size in (
    ("commissioner initializer", 0x7b2a060, 0x7cec0ec, 112),
    ("commissioner getter", 0x7b2a3a8, 0x7cec434, 12),
    ("match root", 0x7a87db8, 0x7c46718, 12),
    ("work owner", 0x82468d4, 0x847fb58, 12),
    ("current settings getter", 0x7a58998, 0x7c17290, 8),
    ("category lookup", 0x7b8d648, 0x7d49c40, 76),
    ("native settings copy", 0x73d0694, 0x752baa0, 856),
    ("environment conversion", 0x7a5a958, 0x7c19250, 1332),
    ("rule conversion", 0x7a5b760, 0x7c1a058, 100),
    ("settings setter", 0x7a587f0, 0x7c170e8, 164),
    ("settings cleanup", 0x73d09ec, 0x752bdf8, 520),
):
    a = tuple(map(normalize, old.words(left, size // 4)))
    b = tuple(map(normalize, updated.words(right, size // 4)))
    if a != b:
        raise ValueError(f"{name}: pinned routines differ after relocation normalization")
    print(f"{name}: pinned routine structure matched")

for binary, getter, slot, table, vtable_targets, apply, moved_words in (
    (old, 0x7b2a3a8, 0xa5c7a88, 0x990ba20, (0x7b2a638, 0x7b2a5a8),
     0x7a589a0, (0x529b4008, 0x72a06308)),
    (updated, 0x7cec434, 0xa8842a0, 0x9ba73c8, (0x7cec6c4, 0x7cec634),
     0x7c17298, (0x5289eb08, 0x72a06328)),
):
    assert global_address(getter, *binary.words(getter, 2)) == slot
    assert tuple(binary.relative_relocation(table + 8 * i) for i in range(2)) == vtable_targets
    assert binary.words(apply + 0xc8, 1) == (0xf9402418,)  # owner[0x48]
    assert binary.words(apply + 0xcc, 2) == (0x9141b308, 0x9141b309)  # add 0x6c000
    assert binary.words(apply + 0xd8, 1) == (0x91130134,)  # settings at +0x4c0
    assert binary.words(apply + 0x148, 2) == moved_words  # changed native data offset

a = tuple(map(normalize, old.words(0x7a589a0, 2044 // 4)))
b = tuple(map(normalize, updated.words(0x7c17298, 2044 // 4)))
assert [4 * i for i, (x, y) in enumerate(zip(a, b)) if x != y] == [0x148, 0x14c]
assert old.words(0x7a589a0 + 0x8c, 1) != updated.words(0x7c17298 + 0x8c, 1)
print("settings apply: selected layout verified; changed enum and native data offset recorded")
