"""Validate the updated gate keyword against the original engine binaries.

Usage: python3 verify_updated_gate_keyword.py LIBUE4_11_1_0 LIBUE4_11_2_0
This reads pinned files only. It does not contact the server or test a match.
"""
import struct
import sys

from verify_native_client_layout import Binary, adrp_add_address, branch_target


def verify(path, digest, keyword_site, data_address, decoder, expected):
    binary = Binary(path)
    if binary.sha256 != digest:
        raise ValueError("Unexpected engine image")
    adrp, add = binary.words(keyword_site, 2)
    assert adrp_add_address(keyword_site, adrp, add) == data_address
    assert branch_target(keyword_site + 12, binary.words(keyword_site + 12, 1)[0]) == decoder

    # The decoder reads the encrypted bytes and the two tables at these
    # offsets before XORing them with 0x75. Verify that code in both builds.
    assert binary.words(decoder + 0x78, 7) == (
        0x52800ea9, 0x39402288, 0x3940a28a, 0x3940c68b,
        0x4a0a0108, 0x4a09016a, 0x4a0a010a,
    )
    data = struct.pack("<16I", *binary.words(data_address, 16))
    assert struct.unpack_from("<Q", data, 0x20)[0] == 9
    encoded, first, second = data[8:16], data[0x28:0x31], data[0x31:0x3d]
    decoded = bytes(encoded[i] ^ first[i % 9] ^ second[i % 12] ^ 0x75 for i in range(8))
    assert decoded == expected
    print(f"{path}: keyword builder and decoder match the pinned image")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit(__doc__)
    verify(sys.argv[1], "2ea6b0b56bb590420f967dc62b4ee24c9495b92a2bb67a71c7b270e79bebc82b",
           0x7e46928, 0x9932ab0, 0x7e46b8c, b"YE5PUd6m")
    verify(sys.argv[2], "1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4",
           0x80055f4, 0x9bcef90, 0x8005858, b"4tuVmmFB")
