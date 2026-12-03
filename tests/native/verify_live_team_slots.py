#!/usr/bin/env python3
"""Check the two team slots in each pinned engine's native match reader.

Requires capstone and pyelftools; callers supply both game engine files.
This reads executable code only and does not start the game or modify data.
"""
import argparse
import hashlib
from capstone import Cs, CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN
from elftools.elf.elffile import ELFFile

BUILDS = (
    ("11.1.1", "2cea0c85344d7d7f295aea1c2353621f02db78dbccd888a0a21a0508ac330659", 0x7b2b930,
     (0x82468d4, 0x318e790, 0x3190890, 0x2100, 0x69c3894)),
    ("11.2.0", "1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4", 0x7ced9bc,
     (0x847fb58, 0x3195ce8, 0x3197f28, 0x2240, 0x6b1579c)),
)


def verify(path, spec):
    version, digest, start, (getter, first, second, team_size, copy) = spec
    if second - first != team_size:
        raise ValueError(f"{version}: slots are not consecutive")
    with open(path, "rb") as source:
        if hashlib.file_digest(source, "sha256").hexdigest() != digest:
            raise ValueError(f"{version}: unexpected engine hash")
        source.seek(0)
        elf = ELFFile(source)
        segment = next(s for s in elf.iter_segments() if s["p_type"] == "PT_LOAD" and
                       s["p_vaddr"] <= start < s["p_vaddr"] + s["p_filesz"])
        source.seek(segment["p_offset"] + start - segment["p_vaddr"])
        code = source.read(0xf0)
    instructions = {i.address - start: (i.mnemonic, i.op_str)
                    for i in Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN).disasm(code, start)}
    expected = {
        0x34: ("bl", f"#0x{getter:x}"),
        0x38: ("ldr", "x25, [x0, #0x40]"),
        0x64: ("mov", f"w8, #0x{second & 0xffff:x}"),
        0x6c: ("movk", f"w8, #0x{second >> 16:x}, lsl #16"),
        0x90: ("mov", f"w8, #0x{first & 0xffff:x}"),
        0x9c: ("movk", f"w8, #0x{first >> 16:x}, lsl #16"),
        0xa4: ("add", "x1, x25, x8"),
        0xd0: ("mov", f"w2, #0x{team_size:x}"),
        0xe4: ("bl", f"#0x{copy:x}"),
    }
    for offset, want in expected.items():
        got = instructions.get(offset)
        if got != want:
            raise ValueError(f"{version}: instruction at +0x{offset:x}: {got} != {want}")
    print(f"{version}: original owner, both team slots, copy size and native copy verified")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--legacy", required=True)
    parser.add_argument("--updated", required=True)
    args = parser.parse_args()
    for path, spec in zip((args.legacy, args.updated), BUILDS):
        verify(path, spec)


if __name__ == "__main__":
    main()
