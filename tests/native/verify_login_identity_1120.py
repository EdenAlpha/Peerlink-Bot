#!/usr/bin/env python3
"""Verify the updated engine's original login-ID getter and setter.

Reads a user-supplied 11.2.0 ARM64 engine file; does not run the game.
"""
import sys
from verify_native_client_layout import Binary

if len(sys.argv) != 2:
    raise SystemExit(__doc__)
binary = Binary(sys.argv[1])
assert binary.sha256 == "1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4"
# The original setter writes the caller's UID to 0x3420 and sets its ready byte.
setter = binary.words(0x7fd4198, 5)
assert setter == (0x52867908, 0x52800029, 0xb9342001, 0x38286809, 0xd65f03c0), setter
# The original getter returns the same UID field.
assert binary.words(0x7fd41ac, 2) == (0xb9742000, 0xd65f03c0)
print("11.2.0: native login-ID setter and getter fields verified")
