"""Verify restart fields used by the pinned old and updated game engines."""
import sys
from verify_native_client_layout import Binary, branch_target

if len(sys.argv) != 3:
    raise SystemExit(__doc__)
old, new = (Binary(path) for path in sys.argv[1:])
assert old.sha256 == '2cea0c85344d7d7f295aea1c2353621f02db78dbccd888a0a21a0508ac330659'
assert new.sha256 == '1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4'

def branch(pc, word):
    assert word & 0xfc000000 in (0x14000000, 0x94000000)
    delta = word & 0x03ffffff
    if delta & (1 << 25): delta -= 1 << 26
    return pc + 4 * delta

def check(binary, selector, world, simulation, world_getter, load_world,
          phase, phase_field, phase_getter, kind, kind_field, kind_getter,
          side, side_getter):
    for at, target in ((selector + 0x48, world), (selector + 0x218, phase),
                       (selector + 0x26c, kind), (selector + 0x360, side)):
        assert branch_target(at, binary.words(at, 1)[0]) == target
    w = binary.words(world, 5)
    assert branch_target(world + 8, w[2]) == simulation
    assert branch(world + 16, w[4]) == world_getter
    getter = binary.words(world_getter, 2)
    assert getter[0] == 0x91130000  # add x0, x0, #0x4c0
    assert branch(world_getter + 4, getter[1]) == load_world
    assert binary.words(load_world, 2) == (0xf9400800, 0xd65f03c0)  # load +0x10
    for at, offset, tail, expected in ((phase, phase_field - 4, phase_getter, 0xb9400400),
                                        (kind, kind_field, kind_getter, 0xb9400000),
                                        (side, kind_field, side_getter, 0xb9400400)):
        ins = binary.words(at, 3)
        assert ins[0] == 0x52800008 | offset << 5
        assert ins[1] == 0x8b080000
        assert branch(at + 8, ins[2]) == tail
        assert binary.words(tail, 2) == (expected, 0xd65f03c0)

check(old, 0x6fa40f8, 0x72c3e80, 0x698f7e0, 0x6a64350, 0x699244c,
      0x697b60c, 0x3314, 0x698b118, 0x68fb454, 0x34ac, 0x6905d80, 0x6a4e0b4, 0x6a4eb98)
check(new, 0x70fac14, 0x741d510, 0x6ae26e8, 0x6bb616c, 0x6ae5358,
      0x6ace428, 0x36b4, 0x6addf54, 0x6a4e090, 0x384c, 0x6a589bc, 0x6b9fdf8, 0x6ba08dc)
print('Pinned controller selectors and world restart fields verified for both engine versions.')

def normalize(word):
    for mask, value, keep in ((0x7c000000, 0x14000000, 0xfc000000),
                              (0x1f000000, 0x10000000, 0x9f00001f),
                              (0x3b000000, 0x18000000, 0xff00001f),
                              (0x1f000000, 0x11000000, 0xffc003ff),
                              (0x3b000000, 0x39000000, 0xffc003ff)):
        if word & mask == value: return word & keep
    return word

for name, previous, updated in (
    ('live goalkeeper getter', 0x733d0f4, 0x7496f0c),
    ('fallback goalkeeper getter', 0x733d078, 0x7496e90),
    ('fallback roster availability', 0x72c749c, 0x7420b34),
    ('direct selected-player getter', 0x6b75188, 0x6cc86d0),
):
    assert tuple(map(normalize, old.words(previous, 32))) == tuple(map(normalize, new.words(updated, 32))), name
    print(f'{name}: pinned routines matched')
