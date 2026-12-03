#!/usr/bin/env python3
"""Check the signed engines' original player-cache layout and entry points.

Requires capstone and pyelftools. The supplied engine files are read-only.
"""
import argparse
import hashlib
from capstone import Cs, CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN
from elftools.elf.elffile import ELFFile

BUILDS = (
    ("11.1.1", "2cea0c85344d7d7f295aea1c2353621f02db78dbccd888a0a21a0508ac330659",
     (0x7a729d8, 0x7a7be44, 0x709cf54, 0x823fb78, 0x7bcb1e4), 147),
    ("11.2.0", "1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4",
     (0x7c312e0, 0x7c3a74c, 0x71f4950, 0x8478ddc, 0x7d89458), 149),
)


def verify(path, spec):
    version, digest, (data_getter, lookup, constructor, identity_setter, loader), count = spec
    with open(path, "rb") as source:
        if hashlib.file_digest(source, "sha256").hexdigest() != digest:
            raise ValueError(f"{version}: unexpected engine hash")
        source.seek(0)
        elf = ELFFile(source)
        segments = list(elf.iter_segments())
        def read(address, length):
            segment = next(s for s in segments if s["p_type"] == "PT_LOAD" and
                           s["p_vaddr"] <= address and address + length <= s["p_vaddr"] + s["p_filesz"])
            source.seek(segment["p_offset"] + address - segment["p_vaddr"])
            return source.read(length)
        disassembler = Cs(CS_ARCH_ARM64, CS_MODE_LITTLE_ENDIAN)
        def instructions(address, length):
            return {i.address - address: (i.mnemonic, i.op_str)
                    for i in disassembler.disasm(read(address, length), address)}
        checks = (
            (data_getter, 8, {0: ("ldr", "x0, [x0, #0x28]"), 4: ("ret", "")}),
            (lookup, 100, {
                0: ("ldr", "x8, [x0, #0x318]"), 4: ("ldr", "x9, [x0, #0x320]"),
                0x1c: ("add", "x8, x8, #0x1e8"), 0x54: ("add", "x0, x8, #0x18"),
                0x5c: ("add", "x0, x0, #0x330"),
            }),
            (constructor, 268, {0x18: ("add", "x0, x19, #0x38"),
                                0x20: ("add", "x0, x19, #0x48")}),
            (identity_setter, 80, {0x14: ("add", "x0, x0, #0x38")}),
            (loader, 136, {0x18: ("cmp", f"x8, #0x{count * 4:x}"),
                           0x48: ("cmp", f"x21, #0x{count:x}")}),
        )
        for start, length, expected in checks:
            actual = instructions(start, length)
            for offset, want in expected.items():
                got = actual.get(offset)
                if got != want:
                    raise ValueError(f"{version}: {start:#x}+{offset:#x}: {got} != {want}")
    print(f"{version}: cache lookup, record layout and {count}-value loader verified")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--legacy", required=True)
    parser.add_argument("--updated", required=True)
    args = parser.parse_args()
    for path, spec in zip((args.legacy, args.updated), BUILDS):
        verify(path, spec)


if __name__ == "__main__":
    main()
