"""Verify peer input anchors in pinned 11.1.1 and 11.2.0 engines.

Usage: python3 verify_native_peer_input_layout.py LIBUE4_11_1_1 LIBUE4_11_2_0
This only reads the supplied ELF files; it never runs the game.
"""
import sys

from verify_native_client_layout import Binary, adrp_add_address, global_address


def verify(binary, digest, constructor, input_vtable, sdk_getter, sdk_slot,
           submit, client_slot, client_handler, io_getters):
    assert binary.sha256 == digest, "Unexpected engine digest"
    adrp, add = binary.words(constructor, 2)
    assert adrp_add_address(constructor, adrp, add) == input_vtable
    assert binary.words(constructor + 0x34, 1) == (0xF8008D0A,)  # store interface pointer
    adrp, load, ret = binary.words(sdk_getter, 3)
    assert global_address(sdk_getter, adrp, load) == sdk_slot and ret == 0xD65F03C0
    assert binary.words(submit + 0x48, 5) == (
        0xF9400008, 0xAA1403E1, 0xF9401D03, 0x2A1303E2, 0xA9414FF4,
    )  # dispatch peer input through client vtable + 0x38
    assert binary.relative_relocation(client_slot) == client_handler
    assert binary.words(client_handler + 0xC4, 1) == (0x91086273,)  # input stride 0x218
    assert binary.words(io_getters[0] + 0xC, 1) == (0xF9447C09,)  # client + 0x8f8
    assert binary.words(io_getters[1] + 0xC, 1) == (0xF9448009,)  # client + 0x900


verify(Binary(sys.argv[1]),
       "2cea0c85344d7d7f295aea1c2353621f02db78dbccd888a0a21a0508ac330659",
       0x7E03224, 0x98DA618, 0x7DB9468, 0xA5D5C28,
       0x7DB96B4, 0x9931AB0, 0x7DFD9C0, (0x7E02930, 0x7E029C4))
verify(Binary(sys.argv[2]),
       "1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4",
       0x7FC1C44, 0x9B71EA8, 0x7F77E88, 0xA892898,
       0x7F780D4, 0x9BCE000, 0x7FBC3E0, (0x7FC1350, 0x7FC13E4))
print("Verified pinned peer input vtables, SDK dispatch, stride, and network-I/O fields")
