#!/usr/bin/env python3
"""Verify original user-sync task factory, vtable and completion field.

Reads the two owner-supplied, pinned ARM64 engine files and never runs them.
"""
import sys
from verify_native_client_layout import Binary, branch_target

PROFILES = (
    ("11.1.1", "2cea0c85344d7d7f295aea1c2353621f02db78dbccd888a0a21a0508ac330659",
     0x7b488c8, 0x7b488fc, 0x990d9c8, 0x7b48d08, 0x7b49344),
    ("11.2.0", "1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4",
     0x7d0a9a8, 0x7d0a9dc, 0x9ba9370, 0x7d0ade8, 0x7d0b424),
)


def verify(path, profile):
    version, digest, factory, constructor, vtable, tick, success = profile
    binary = Binary(path)
    if binary.sha256 != digest:
        raise ValueError(f"Unexpected {version} engine digest")
    # The factory allocates 0x200 bytes and calls the task constructor.
    assert binary.words(factory + 0x10, 1) == (0x52804000,)
    assert branch_target(factory + 0x20, binary.words(factory + 0x20, 1)[0]) == constructor
    assert binary.relative_relocation(vtable) == tick
    # The engine publishes successful task state 4 at offset 0x70.
    assert binary.words(success, 2) == (0x52800088, 0xb9007268)
    print(f"{version}: task factory, native tick vtable and completion field verified")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit(__doc__)
    for path, profile in zip(sys.argv[1:], PROFILES):
        verify(path, profile)
