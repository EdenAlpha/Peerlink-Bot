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
observer = repo / 'tools/halftime-lab/observe-11.2.js'
image = Binary(sys.argv[1])
assert image.sha256 == '1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4'
manifest = json.loads(subprocess.check_output(
    ['node', '-e', 'const m=require(process.argv[1]); console.log(JSON.stringify({checks:m.checks,note:m.note}))', str(observer)],
    text=True))


def read(address, length):
    segment = next(s for s in image.loads if s[3] <= address and address + length <= s[3] + s[5])
    image.file.seek(segment[2] + address - segment[3])
    return image.file.read(length)

assert read(0x308, len(bytes.fromhex(manifest['note']))).hex() == manifest['note']
for address, expected in manifest['checks']:
    assert image.words(address, len(expected)) == tuple(expected), hex(address)

# The game's main phase switch maps phase 21 to the call of the handler we
# observe. Check the jump entry and call destination rather than just a prologue.
entry = struct.unpack('<H', read(0xc6aa0e + 2 * (21 - 1), 2))[0]
assert 0x6b9b6c4 + 4 * entry == 0x6b9ba20
assert branch_target(0x6b9ba38, image.words(0x6b9ba38, 1)[0]) == 0x6bcb7e8
assert branch_target(0x6bcb80c, image.words(0x6bcb80c, 1)[0]) == 0x6ac760c
assert image.words(0x6ac760c, 2) == (0x3944e400, 0xd65f03c0)  # byte at match +0x139
assert adrp_add_address(0x6bcb828, *image.words(0x6bcb828, 2)) == 0xc6c00c
jump = read(0xc6c00c, 8)
assert jump == bytes([0, 55, 71, 83, 115, 171, 186, 216])
assert 0x6bcb840 + 4 * jump[6] == 0x6bcbb28
# The phase-21 subphase-6 branch reads match +0x169a4 and can wait on zero.
assert image.words(0x6bcbb28, 3) == (0x91405a68, 0xf9400300, 0x91269114)
assert image.words(0x6bcbb4c, 2) == (0x39400288, 0x340021c8)
print('Observer signatures, phase dispatch, subphase and gate verified against the pinned ELF.')
print('This does not establish which branch ran during a match or prove a fix.')
