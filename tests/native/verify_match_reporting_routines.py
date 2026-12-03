#!/usr/bin/env python3
"""Check selected old/new original coordinator and reporting entry points.

These checks pin offsets; they do not prove server reporting or gameplay.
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

for name, left, right, size, differences in (
    ("platform initializer", 0x7e4762c, 0x8006308, 340, []),
    ("platform getter", 0x7e47780, 0x800645c, 12, []),
    ("online setup", 0x7a2469c, 0x7bd3bbc, 852,
     [0x38, 0x3c, 0x70, 0x104, 0x228, 0x230, 0x298, 0x29c, 0x2a8, 0x2ac, 0x2c4, 0x2cc]),
    ("coordinator update", 0x7b2a638, 0x7cec6c4, 2496,
     [0x64, 0x6c, 0x278, 0x434, 0x524, 0x678, 0x738]),
):
    a = tuple(map(normalize, old.words(left, size // 4)))
    b = tuple(map(normalize, new.words(right, size // 4)))
    assert [4 * i for i, (x, y) in enumerate(zip(a, b)) if x != y] == differences
    print(f"{name}: expected relocation-normalized structure matched")

for binary, online_getter, online_slot, table, tick, case, game_root, attach in (
    (old, 0x7a1d8d4, 0xa5bb188, 0x990ba20, 0x7b2a638, 0x7b2ae84, 0x7a87db8, 0x822b6d0),
    (new, 0x7bccdf0, 0xa877750, 0x9ba73c8, 0x7cec6c4, 0x7cecf10, 0x7c46718, 0x84639d0),
):
    assert global_address(online_getter, *binary.words(online_getter, 2)) == online_slot
    assert binary.relative_relocation(table) == tick
    assert case - tick == 0x84c
    assert branch_target(case + 0x18, binary.words(case + 0x18, 1)[0]) == game_root
    assert branch_target(case + 0x4c, binary.words(case + 0x4c, 1)[0]) == attach
    assert binary.words(case + 0x108, 2) == (0x52800108, 0xb900ae68)  # state 8 at +0xac
print("Online model, coordinator vtable, child attachment and terminal state field verified.")
