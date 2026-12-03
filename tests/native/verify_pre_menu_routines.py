#!/usr/bin/env python3
"""Check the pinned previous/current native pre-menu routing entry points."""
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
old, new = (Binary(path) for path in sys.argv[1:])
assert old.sha256 == "2cea0c85344d7d7f295aea1c2353621f02db78dbccd888a0a21a0508ac330659"
assert new.sha256 == "1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4"
for name, a, b, size in (
    ("flow owner initializer", 0x6aa1ad4, 0x6bf4370, 112),
    ("scene routing", 0x6aa70a8, 0x6bf9944, 212),
):
    assert tuple(map(normalize, old.words(a, size // 4))) == tuple(map(normalize, new.words(b, size // 4)))
    print(f"{name}: relocation-normalized structure matched")
for binary, pc, slot in ((old, 0x6aa1b14, 0xa53b6e8), (new, 0x6bf43b0, 0xa7f6438)):
    assert global_address(pc, binary.words(pc, 1)[0], binary.words(pc + 24, 1)[0]) == slot
print("Flow-owner initialization stores into the expected global in both versions.")
