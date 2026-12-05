"""Verify the passive halftime observer against the exact 11.2 game ELF.

Usage: python3 tests/native/verify_halftime_observer_1120.py LIBUE4_11_2_0
This is a read-only static check, not a gameplay or timing test.
"""
import json
from pathlib import Path
import struct
import subprocess
import sys

from verify_native_client_layout import Binary, adrp_add_address, branch_target

if not __debug__:
    raise RuntimeError('Run without Python -O')

repo = Path(__file__).resolve().parents[2]
image = Binary(sys.argv[1])
assert image.sha256 == '1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4'


def read(address, length):
    segment = next(s for s in image.loads if s[3] <= address and address + length <= s[3] + s[5])
    image.file.seek(segment[2] + address - segment[3])
    return image.file.read(length)

for name in ('observe-11.2.js', 'observe-subphase-11.2.js', 'observe-producer-11.2.js',
             'observe-signal-factory-11.2.js', 'probe-gate-11.2.js', 'probe-signal-11.2.js'):
    observer = repo / 'tools/halftime-lab' / name
    manifest = json.loads(subprocess.check_output(
        ['node', '-e', 'const m=require(process.argv[1]); console.log(JSON.stringify({checks:m.checks,note:m.note}))', str(observer)],
        text=True))
    assert read(0x308, len(bytes.fromhex(manifest['note']))).hex() == manifest['note']
    for address, expected in manifest['checks']:
        assert image.words(address, len(expected)) == tuple(expected), hex(address)

# The game's main phase switch maps phase 21 to the call of the handler we
# observe. Check the jump entry and call destination rather than just a prologue.
entry = struct.unpack('<H', read(0xc6aa0e + 2 * (21 - 1), 2))[0]
assert 0x6b9b6c4 + 4 * entry == 0x6b9ba20
assert branch_target(0x6b9ba38, image.words(0x6b9ba38, 1)[0]) == 0x6bcb7e8
assert image.words(0x6b9ba30, 3) == (0xaa1403e0, 0xaa1303e1, 0x9400bf6c)
assert branch_target(0x6bcb80c, image.words(0x6bcb80c, 1)[0]) == 0x6ac760c
assert image.words(0x6ac760c, 2) == (0x3944e400, 0xd65f03c0)  # byte at match +0x139
assert adrp_add_address(0x6bcb828, *image.words(0x6bcb828, 2)) == 0xc6c00c
jump = read(0xc6c00c, 8)
assert jump == bytes([0, 55, 71, 83, 115, 171, 186, 216])
assert 0x6bcb840 + 4 * jump[6] == 0x6bcbb28
# The phase-21 subphase-6 branch reads match +0x169a4 and can wait on zero.
assert image.words(0x6bcbb28, 3) == (0x91405a68, 0xf9400300, 0x91269114)
assert image.words(0x6bcbb4c, 2) == (0x39400288, 0x340021c8)
# In the lab observations, direct 0x1050038 precedes the stalled idle scene.
# The handler's call sets match+0x14e; this identifies the candidate hook, not
# the semantics of the original UI or the safety of the lab intervention.
post_entry = struct.unpack('<H', read(0xc6c0fc + 2 * (0x38 - 1), 2))[0]
assert 0x6bd5710 + 4 * post_entry == 0x6bd5cf0
assert image.words(0x6bd5cf0, 2) == (0xaa1303e0, 0x94000bf8)
assert branch_target(0x6bd5cf4, image.words(0x6bd5cf4, 1)[0]) == 0x6bd8cd4
assert image.words(0x6bd8cdc, 3) == (0x52800028, 0x52800021, 0x39053808)
# Both the direct and nested forms of event 0x10500fa can call the
# original routine that sets the gate; observing neither does not by itself
# establish why the event was absent or whether this branch was reached.
nested = read(0xc6c0a2 + (0xfa - 0xa2), 1)[0]
assert 0x6bd569c + 4 * nested == 0x6bd5a6c
direct = struct.unpack('<H', read(0xc6c0fc + 2 * (0xfa - 1), 2))[0]
assert 0x6bd5710 + 4 * direct == 0x6bd6af0
for call in (0x6bd5a78, 0x6bd6afc):
    assert branch_target(call, image.words(call, 1)[0]) == 0x6be1098
assert image.words(0x753d250, 3) == (0x52801f41, 0xaa1f03e2, 0x72a020a1)
assert branch_target(0x753d25c, image.words(0x753d25c, 1)[0]) == 0x8461a38
# The sender sets its return value to 1 after dispatch without checking the
# dispatch result, so the caller's return value is not a delivery verdict.
assert image.words(0x753d260, 1) == (0x52800020,)
# One verified sender is a virtual method of an object constructed with this
# name. Its existence does not establish that this object runs at halftime.
assert adrp_add_address(0x753d1d4, *image.words(0x753d1d4, 2)) == 0xae520c
assert read(0xae520c, len(b'MatchResultTimeUpDemo\0')) == b'MatchResultTimeUpDemo\0'
assert adrp_add_address(0x753d1e4, *image.words(0x753d1e4, 2)) == 0x9b59ae0
assert image.relative_relocation(0x9b59ae0) == 0x753d240
# The object's constructor is reached from the registered Create wrapper.
# This still does not prove that the task is supposed to run at halftime.
assert branch_target(0x34c9070, image.words(0x34c9070, 1)[0]) == 0x753d1c0
assert branch_target(0x419ac9c, image.words(0x419ac9c, 1)[0]) == 0x34c9020
assert image.relative_relocation(0x950c030) == 0xb20615
assert read(0xb20615, 7) == b'Create\0'
assert image.relative_relocation(0x950c038) == 0x419ac7c
# A different producer constructs the same signal with OR and routes it via
# an event helper. Its parent dispatcher selects it for its own state 7;
# those observations do not establish that this producer is the right path
# for every halftime or that its destination is present in a failing run.
assert 0x6c6072c + 4 * read(0xc6cfb2 + (7 - 3), 1)[0] == 0x6c6077c
assert branch_target(0x6c60788, image.words(0x6c60788, 1)[0]) == 0x6c6158c
assert image.words(0x6c61818, 5) == (0x52801c09, 0x52800348, 0x72a020a9,
                                     0xaa1303e0, 0x2a080122)  # 0x10500e0 | 0x1a
assert branch_target(0x6c61838, image.words(0x6c61838, 1)[0]) == 0x6c5ef90
assert image.words(0x6bd0650, 2) == (0x91002000, 0xd65f03c0)  # nested event at +8
assert image.words(0x6be10a0, 5) == (0x528d3488, 0x39452c09, 0x72a00028,
                                    0x5280002a, 0x3828680a)
for call, destination in ((0x6bcb978, 0x6b98970), (0x6bcb994, 0x6a49dd4),
                          (0x6bcbb68, 0x6a49dd4), (0x6bcbda4, 0x6a2b144)):
    assert branch_target(call, image.words(call, 1)[0]) == destination
print('Observer signatures, phase dispatch, subphase, gate and signal verified against the pinned ELF.')
print('This does not establish which branch ran during a match or prove a fix.')
