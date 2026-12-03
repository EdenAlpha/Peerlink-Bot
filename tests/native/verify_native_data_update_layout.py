"""Check pinned game instructions used by the isolated data-update experiment.

Usage: python3 verify_native_data_update_layout.py LIBUE4_11_1_1 LIBUE4_11_2_0
This is a read-only fingerprint check; a passing result does not establish that
PeerLink loaded the update, verified every resource, or synchronized a match.
"""
from verify_native_client_layout import Binary, branch_target, global_address
import sys


def direct_branch(binary, pc, target, call=True):
    word = binary.words(pc, 1)[0]
    if call:
        assert branch_target(pc, word) == target
    else:
        assert word & 0xfc000000 == 0x14000000
        displacement = word & 0x03ffffff
        displacement -= (1 << 26) if displacement & (1 << 25) else 0
        assert pc + 4 * displacement == target


def split_constant(binary, pc, gap, wanted):
    first = binary.words(pc, 1)[0]
    second = binary.words(pc + 4 * gap, 1)[0]
    assert first & 0x7f800000 == 0x52800000  # movz
    assert second & 0x7f800000 == 0x72800000 and (second >> 21) & 3 == 1  # movk lsl 16
    assert first & 31 == second & 31
    assert (((first >> 5) & 0xffff) | (((second >> 5) & 0xffff) << 16)) == wanted


def verify(binary, version):
    if version == '11.1.1':
        digest = '2cea0c85344d7d7f295aea1c2353621f02db78dbccd888a0a21a0508ac330659'
        calls = [(0x7a1a1e0, 0x8213804), (0x7a1b840, 0x81f0d6c),
                 (0x7a1b874, 0x81f0e20), (0x7a1b8c0, 0x82468d4),
                 (0x7a1b8d0, 0x82469e4)]
        jump = (0x7a1b84c, 0x81f0cb8)
        player_pc, appearance_pc = 0x824bebc, 0x8244d54
        binder_pc, binder_slot = 0x7a1970c, 0xa538680
    else:
        digest = '1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4'
        calls = [(0x7bc93fc, 0x844b9ec), (0x7bcaa64, 0x8427f14),
                 (0x7bcaa98, 0x8427fc8), (0x7bcaae4, 0x847fb58),
                 (0x7bcaaf4, 0x847fc68)]
        jump = (0x7bcaa70, 0x8427e60)
        player_pc, appearance_pc = 0x8485168, 0x847dfd8
        binder_pc, binder_slot = 0x7bc8924, 0xa7f33d0
    if binary.sha256 != digest:
        raise ValueError('Unexpected engine image')
    for pc, target in calls:
        direct_branch(binary, pc, target)
    direct_branch(binary, *jump, call=False)
    assert global_address(binder_pc, binary.words(binder_pc, 1)[0],
                          binary.words(binder_pc + 0x18, 1)[0]) == binder_slot
    split_constant(binary, player_pc, 2, 0x2686098)
    split_constant(binary, appearance_pc, 1, 0x66b0c4)
    assert binary.words(player_pc + 4, 1) == (0xf9400674,)  # ldr x20, [x19, #8]
    assert binary.words(player_pc + 12, 1) == (0xb8286a80,)  # str w0, [x20, x8]
    assert binary.words(appearance_pc + 8, 1) == (0xb8286a76,)  # str w22, [x19, x8]
    print(version + ': archive registration, load/reload calls and count offsets match')


if __name__ == '__main__':
    old, new = map(Binary, sys.argv[1:])
    verify(old, '11.1.1')
    verify(new, '11.2.0')
