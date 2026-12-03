"""Check TURN request/response call sites in the two pinned Android engines.

Usage: python3 verify_native_turn_layout.py LIBUE4_11_1_1 LIBUE4_11_2_0
The test is read-only and does not run the game or use any account data.
"""
import sys

from verify_native_client_layout import Binary, branch_target, global_address


def normalized(words):
    result = []
    for word in words:
        if word & 0x7C000000 == 0x14000000:  # B / BL
            word &= 0xFC000000
        elif word & 0x9F000000 in (0x10000000, 0x90000000):  # ADR / ADRP
            word &= 0x9F00001F
        elif word & 0xFF000010 == 0x54000000:  # B.cond
            word &= 0xFF00001F
        elif word & 0x7E000000 in (0x34000000, 0x36000000):  # CBZ / TBZ
            word &= 0xFF00001F
        result.append(word)
    return result


def verify(binary, profile):
    (digest, service, service_slot, request, parameter, limit, response,
     rows, account, constructor) = profile
    assert binary.sha256 == digest, "Unexpected engine digest"
    adrp, load, ret = binary.words(service, 3)
    assert global_address(service, adrp, load) == service_slot
    assert ret == 0xD65F03C0
    for pc, target in ((request + 0x28, service), (request + 0x40, parameter),
                       (request + 0x64, constructor), (request + 0x7C, limit),
                       (response + 0x38, rows), (response + 0x40, account),
                       (rows + 0x2C, service), (account + 0x24, service)):
        assert branch_target(pc, binary.words(pc, 1)[0]) == target
    assert binary.words(request + 0x30, 1) == (0xF9402814,)  # service + 0x50
    assert binary.words(rows + 0x54, 1) == (0x9100A108,)  # row stride 0x28
    assert binary.words(account + 0x60, 1) == (0xB9484E68,)  # certificate length at 0x84c


old = Binary(sys.argv[1])
new = Binary(sys.argv[2])
verify(old, (
    "2cea0c85344d7d7f295aea1c2353621f02db78dbccd888a0a21a0508ac330659",
    0x7E0AFBC, 0xA5D9CD0, 0x7E90154, 0x7E23024, 0x7E23220,
    0x7E90204, 0x7E902EC, 0x7E903DC, 0x2F3877C,
))
verify(new, (
    "1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4",
    0x7FC99B8, 0xA896940, 0x804EF64, 0x7FE1B10, 0x7FE1D0C,
    0x804F014, 0x804F0FC, 0x804F1EC, 0x2F8378C,
))
for a, b, length in ((0x7E902EC, 0x804F0FC, 0xF0),
                     (0x7E903DC, 0x804F1EC, 0x104),
                     (0x7E23468, 0x7FE1F54, 0x34)):
    assert normalized(old.words(a, length // 4)) == normalized(new.words(b, length // 4))
print("Verified pinned 11.1.1 and 11.2.0 TURN request/response call sites")
