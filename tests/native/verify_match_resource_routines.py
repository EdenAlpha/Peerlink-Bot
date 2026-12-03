#!/usr/bin/env python3
"""Compare the pinned original match initializer and controller entry points.

Relocated branch and address immediates are normalized; this is not proof of
all data layouts or gameplay behavior. Requires the user's two engine files.
"""
import sys
from verify_native_client_layout import Binary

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
    ("match initializer", 0x6a9e2bc, 0x6bf0b58, 160),
    ("controller discovery", 0x6772fbc, 0x68c5a94, 3352),
    ("input dispatch", 0x677264c, 0x68c5124, 740),
):
    a = tuple(map(normalize, old.words(left, size // 4)))
    b = tuple(map(normalize, updated.words(right, size // 4)))
    if a != b:
        raise ValueError(f"{name}: pinned routines differ after relocation normalization")
    print(f"{name}: pinned old/new routine structure matched")
