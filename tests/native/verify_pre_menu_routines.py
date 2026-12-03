#!/usr/bin/env python3
"""Check the pinned previous/current native pre-menu routing entry points."""
import sys
from verify_native_client_layout import Binary, global_address, adrp_add_address, branch_target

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
for binary, ctor, main_table, roster_factory, roster_table, secondary, secondary_table in (
    (old, 0x813702c, 0x996fde8, 0x8137d4c, 0x996ff60, 0x8145d24, 0x9971ff0),
    (new, 0x836baa4, 0x9c0c880, 0x836c7c4, 0x9c0c9f8, 0x837a7ac, 0x9c0ea88),
):
    assert adrp_add_address(ctor + 0x28, *binary.words(ctor + 0x28, 2)) == main_table
    assert binary.words(ctor + 0x44, 2) == (0xf8090edf, 0xf9004e7f)  # children at +0x90/+0x98
    assert binary.words(ctor + 0x74, 1) == (0xb900a268,)  # task state at +0xa0
    assert branch_target(ctor + 0xfc, binary.words(ctor + 0xfc, 1)[0]) == roster_factory
    assert branch_target(ctor + 0x114, binary.words(ctor + 0x114, 1)[0]) == secondary
    assert binary.words(ctor + 0x118, 1) == (0xf9004e60,)  # store secondary child
    assert adrp_add_address(roster_factory + 0x94, *binary.words(roster_factory + 0x94, 2)) == roster_table
    assert adrp_add_address(secondary + 0x28, *binary.words(secondary + 0x28, 2)) == secondary_table
    assert binary.words(secondary + 0x34, 1) == (0xb900727f,)  # child state at +0x70
print("Pre-menu parent and child vtables, ownership and state fields verified.")
assert old.relative_relocation(0x996ff60) == 0x8138044
assert new.relative_relocation(0x9c0c9f8) == 0x836cabc
assert new.words(0x836cabc + 0x120, 1) == (0xb9407268,)  # task state at +0x70
assert new.words(0x836cabc + 0x3f0, 3) == (0x528cfa08, 0x8b090260, 0x8b080274)
assert new.words(0x836cabc + 0x400, 4) == (0x39400288, 0x34fff228, 0x39400688, 0x34fff1e8)
assert new.words(0x836cf5c, 1) == (0xf9628a60,)  # request object at task +0x4510
assert new.words(0x836cf78, 1) == (0x39422008,)  # request flag at +0x88
assert branch_target(0x836cf94, new.words(0x836cf94, 1)[0]) == 0x7dba6a8
assert new.words(0x7dba6d8, 1) == (0x39424008,)  # result string at +0x90
assert new.words(0x7dba72c, 1) == (0x39420668,)  # request flag at +0x81
print("Team-transfer update vtable and the two original readiness-byte reads verified.")
