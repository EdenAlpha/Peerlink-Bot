#!/usr/bin/env python3
"""Verify both signed game engines' parameter loaders with synthetic data.

Requires pyelftools and unicorn. The user supplies their own two library files;
no game data or account credentials are included in this test.
"""

import argparse
import hashlib
from mmap import ACCESS_READ, mmap
from random import Random
from struct import pack, unpack

from elftools.elf.elffile import ELFFile
from unicorn import UC_ARCH_ARM64, UC_HOOK_MEM_UNMAPPED, UC_MODE_ARM, Uc
from unicorn.arm64_const import (
    UC_ARM64_REG_LR, UC_ARM64_REG_PC, UC_ARM64_REG_SP,
    UC_ARM64_REG_X0, UC_ARM64_REG_X1, UC_ARM64_REG_X2,
)


def verify(path, digest, count, size, loader, getter):
    with open(path, "rb") as stream, mmap(stream.fileno(), 0, access=ACCESS_READ) as binary:
        if hashlib.sha256(binary).hexdigest() != digest:
            raise ValueError(f"Unexpected engine hash: {path}")
        segments = [s.header for s in ELFFile(stream).iter_segments() if s.header.p_type == "PT_LOAD"]
        cpu = Uc(UC_ARCH_ARM64, UC_MODE_ARM)
        mem = 0x20000000
        cpu.mem_map(mem, 0x4000)
        output, vector, values, scratch, stop = (mem + x for x in (0x100, 0x300, 0x400, 0x800, 0x1000))

        def page(emulator, access, address, length, value, user_data):
            start = address & -4096
            for segment in segments:
                left = max(start, segment.p_vaddr)
                right = min(start + 4096, segment.p_vaddr + segment.p_filesz)
                if left < right:
                    emulator.mem_map(start, 4096)
                    offset = segment.p_offset + left - segment.p_vaddr
                    emulator.mem_write(left, binary[offset:offset + right - left])
                    return True
            return False

        cpu.hook_add(UC_HOOK_MEM_UNMAPPED, page)

        def call(address, x0, x1, x2):
            for reg, val in ((UC_ARM64_REG_LR, stop), (UC_ARM64_REG_SP, mem + 0x3ff0),
                             (UC_ARM64_REG_X0, x0), (UC_ARM64_REG_X1, x1), (UC_ARM64_REG_X2, x2)):
                cpu.reg_write(reg, val)
            cpu.emu_start(address, stop, count=30000)
            assert cpu.reg_read(UC_ARM64_REG_PC) == stop
            return cpu.reg_read(UC_ARM64_REG_X0)

        def get(index):
            assert call(getter, output, index, scratch) == 1
            return unpack("<I", cpu.mem_read(scratch, 4))[0]

        cpu.mem_write(output, bytes([255]) * size)
        limits = [get(i) for i in range(count)]
        assert call(getter, output, count, scratch) == 0
        random = Random(123)
        sentinel = bytes([0xaa]) * 16
        examples = [[0] * count, limits] + [[random.randrange(n + 1) for n in limits] for _ in range(20)]
        for expected in examples:
            cpu.mem_write(output - 16, sentinel + bytes(size) + sentinel)
            cpu.mem_write(vector, pack("<QQQ", values, values + count * 4, values + count * 4))
            cpu.mem_write(values, pack("<" + "I" * count, *expected))
            call(loader, vector, output, 0)
            assert [get(i) for i in range(count)] == expected
            assert cpu.mem_read(output - 16, 16) == cpu.mem_read(output + size, 16) == sentinel

        # A truncated parameter bank must not partially write the packed data.
        cpu.mem_write(output, bytes(size))
        cpu.mem_write(vector, pack("<QQQ", values, values + (count - 2) * 4, values + count * 4))
        call(loader, vector, output, 0)
        assert bytes(cpu.mem_read(output, size)) == bytes(size)
        print(f"Verified {count} parameters: 22 synthetic banks and truncated input")
        return limits


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--legacy", required=True, help="eFootball 11.1.1 ARM64 libUE4.so")
    parser.add_argument("--updated", required=True, help="eFootball 11.2.0 ARM64 libUE4.so")
    args = parser.parse_args()
    old = verify(args.legacy, "2cea0c85344d7d7f295aea1c2353621f02db78dbccd888a0a21a0508ac330659",
                 147, 0x34, 0x7bcb1e4, 0x82a84d4)
    new = verify(args.updated, "1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4",
                 149, 0x38, 0x7d89458, 0x84e1854)
    limits = [
        15, 3, 3, 3, 3, 3, 3, 3, 3,
        3, 3, 3, 3, 3, 127, 127, 127, 127,
        127, 127, 127, 127, 127, 127, 127, 127, 127,
        127, 127, 127, 127, 127, 127, 3, 127, 127,
        127, 127, 127, 127, 127, 3, 3, 1, 1,
        3, 63, 255, 255, 7, 3, 3, 7, 15,
        7, 15, 31, 7, 15, 511, 127, 63, 63,
    ] + [1] * 83 + [1023] * 3
    assert new == limits, "Updated parameter limits differ from the signed engine"
    assert old[:144] == new[:144] and new[144:] == [1, 1, *old[144:]]
    print("Verified the two added one-bit parameters and the unchanged trailing fields")


if __name__ == "__main__":
    main()
