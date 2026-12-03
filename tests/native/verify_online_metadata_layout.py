#!/usr/bin/env python3
"""Verify original online-model status fields in both pinned engine builds.

Supply the 11.1.1 and 11.2.0 ARM64 libraries as positional arguments.
The test reads executable code; it never starts the game or changes data.
Requires capstone and pyelftools.
"""
import sys
from capstone import Cs, CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN
from verify_native_client_layout import Binary, global_address

PROFILES = (
    ("11.1.1", "2cea0c85344d7d7f295aea1c2353621f02db78dbccd888a0a21a0508ac330659",
     0x7a1d8d4, 0xa5bb188, 0x7a1edd4),
    ("11.2.0", "1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4",
     0x7bccdf0, 0xa877750, 0x7bce2f0),
)


def verify(path, profile):
    version, digest, getter, model_slot, tick = profile
    binary = Binary(path)
    if binary.sha256 != digest:
        raise ValueError(f"Unexpected {version} engine digest")
    adrp, load, ret = binary.words(getter, 3)
    if global_address(getter, adrp, load) != model_slot or ret != 0xd65f03c0:
        raise ValueError(f"{version}: original online-model getter changed")
    words = binary.words(tick, 0x68 // 4)
    code = b"".join(word.to_bytes(4, "little") for word in words)
    insns = {insn.address - tick: (insn.mnemonic, insn.op_str) for insn in
             Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN).disasm(code, tick)}
    expected = {
        0x2c: ("ldr", "x0, [x0, #0x848]"),
        0x48: ("strb", "w8, [x19, #0x7f1]"),
        0x54: ("strb", "w8, [x19, #0x7f2]"),
        0x64: ("ldr", "w8, [x19, #0x7b8]"),
    }
    for offset, want in expected.items():
        if insns.get(offset) != want:
            raise ValueError(f"{version}: model instruction +{offset:#x}: {insns.get(offset)} != {want}")
    print(f"{version}: model getter, transport flags and metadata phase verified")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit(__doc__)
    for path, profile in zip(sys.argv[1:], PROFILES):
        verify(path, profile)
