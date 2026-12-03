"""Check session-input constructor, validator and provider in pinned engines.

Usage: python3 verify_native_session_input_layout.py LIBUE4_11_1_1 LIBUE4_11_2_0
"""
import sys

from verify_native_client_layout import Binary


def verify(binary, digest, constructor, validator, provider, append_pair, destroy):
    assert binary.sha256 == digest, "Unexpected engine digest"
    # The request constructor places the connection config at byte 0x20.
    assert binary.words(constructor + 4, 3) == (0xAA0003E8, 0x91008000, 0x52A7E00A)
    assert binary.words(constructor + 0x14, 5) == (
        0x52987009, 0x72A03929, 0xB900010A, 0x3C808100, 0xF9000D09,
    )
    # The validator checks the two identity-vector pointers and 48-byte pair.
    assert binary.words(validator, 2) == (0xB9400008, 0x71000D1F)
    assert binary.words(validator + 0x24, 3) == (0xA942A009, 0xCB09010A, 0xF100C15F)
    assert binary.words(validator + 0x34, 1) == (0xA9412C0A,)
    assert binary.words(provider, 9) == (
        0xD100C3FF, 0xA9017BFD, 0xF90013F3, 0x910043FD, 0xD53BD053,
        0x910003E2, 0xF9401668, 0xF90007E8, 0x790003FF,
    )
    assert binary.words(append_pair, 6) == (
        0xA9BC7BFD, 0xA9015FF8, 0xA90257F6, 0xA9034FF4, 0x910003FD, 0xA940240B,
    )
    assert binary.words(destroy, 6) == (
        0xA9BD7BFD, 0xA90157F6, 0xA9024FF4, 0x910003FD, 0xAA0003F3, 0xF9406800,
    )


verify(Binary(sys.argv[1]),
       "2cea0c85344d7d7f295aea1c2353621f02db78dbccd888a0a21a0508ac330659",
       0x7CEBE78, 0x7D52C14, 0x7CC4608, 0x7B37D48, 0x7B33BF8)
verify(Binary(sys.argv[2]),
       "1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4",
       0x7EAA858, 0x7F115F8, 0x7E82FE8, 0x7CF9DD4, 0x7CF5C84)
print("Verified pinned session-input constructor, validator, provider, and pair layout")
