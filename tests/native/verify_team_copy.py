#!/usr/bin/env python3
"""Verify the pinned engines' native team constructor, reset, copy and destructor.

Requires pyelftools and unicorn. Supply both ARM64 libUE4.so files.

    python tests/native/verify_team_copy.py --legacy /path/to/11.1.1/libUE4.so \
        --updated /path/to/11.2.0/libUE4.so

Only detached emulated team buffers are used. The harness models the few
imported C library calls needed by these functions, including single-threaded
C++ static initialization. It neither starts the game nor accesses an account.
"""

import argparse
import hashlib
from collections import defaultdict
from dataclasses import dataclass
from mmap import ACCESS_READ, mmap
from struct import pack, pack_into

from elftools.elf.elffile import ELFFile
from unicorn import UC_ARCH_ARM64, UC_HOOK_CODE, UC_HOOK_MEM_UNMAPPED, UC_HOOK_MEM_WRITE, UC_MODE_ARM, Uc, UcError
from unicorn.arm64_const import (
    UC_ARM64_REG_LR, UC_ARM64_REG_PC, UC_ARM64_REG_SP, UC_ARM64_REG_TPIDR_EL0,
    UC_ARM64_REG_X0, UC_ARM64_REG_X1, UC_ARM64_REG_X2, UC_ARM64_REG_X3,
)


@dataclass(frozen=True)
class TeamLayout:
    version: str
    digest: str
    constructor: int
    reset: int
    copy: int
    destructor: int
    identity_setter: int
    club_setter: int
    formation_calls: tuple
    size: int
    row_stride: int
    serial_offset: int


LEGACY = TeamLayout(
    version="11.1.1", digest="2cea0c85344d7d7f295aea1c2353621f02db78dbccd888a0a21a0508ac330659",
    constructor=0x6A9B204, reset=0x6A9B664, copy=0x69C3894, destructor=0x6A9B42C,
    identity_setter=0x68F8454, club_setter=0x6905BCC,
    formation_calls=(0x82B5EDC, 0x70B2FE0, 0x82B5EF4, 0x82B5F10, 0x82B5F30),
    size=0x2100, row_stride=0xC8, serial_offset=0x58,
)
UPDATED = TeamLayout(
    version="11.2.0", digest="1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4",
    constructor=0x6BEDB0C, reset=0x6BEDF74, copy=0x6B1579C, destructor=0x6BEDD38,
    identity_setter=0x6A4B088, club_setter=0x6A58808,
    formation_calls=(0x84F06F4, 0x720AA00, 0x84F070C, 0x84F0728, 0x84F0748),
    size=0x2240, row_stride=0xD0, serial_offset=0x60,
)
PAGE_SIZE = 4096
GUARD_SIZE = 64
PLAYER_COUNT = 40
ROWS_OFFSET = 0x1B0
COUNT_OFFSET = 0x1AC
UNIFORM_OFFSET = 0x48
ARGUMENT_REGISTERS = (UC_ARM64_REG_X0, UC_ARM64_REG_X1, UC_ARM64_REG_X2, UC_ARM64_REG_X3)


def require(condition, message):
    if not condition:
        raise ValueError(message)


class SignedLEB128:
    def __init__(self, data):
        self.data = data
        self.offset = 0

    def read(self):
        value = 0
        for shift in range(0, 64, 7):
            require(self.offset < len(self.data), "Truncated Android packed relocation")
            byte = self.data[self.offset]
            self.offset += 1
            value |= (byte & 0x7f) << shift
            if not byte & 0x80:
                if byte & 0x40:
                    value -= 1 << (shift + 7)
                require(-(1 << 63) <= value < 1 << 63, "Android relocation integer overflow")
                return value
        raise ValueError("Invalid Android relocation integer")


def packed_relocations(section):
    """Decode Android APS2 RELA groups, including cumulative addend deltas."""
    require(section.startswith(b"APS2"), "Expected Android APS2 relocations")
    records = SignedLEB128(section[4:])
    count, offset = records.read(), records.read()
    require(0 <= count <= len(section), "Invalid Android relocation count")
    addend = 0
    pages = defaultdict(list)
    while count:
        group, flags = records.read(), records.read()
        require(0 < group <= count and 0 <= flags <= 15, "Invalid Android relocation group")
        grouped_info = flags & 1
        grouped_offset = flags & 2
        grouped_addend = flags & 4
        has_addend = flags & 8
        require(not grouped_addend or has_addend, "Invalid Android relocation addend flags")
        if grouped_offset:
            offset_delta = records.read()
        if grouped_info:
            info = records.read()
        if has_addend and grouped_addend:
            addend_delta = records.read()
        elif not has_addend:
            addend = 0
        for _ in range(group):
            offset += offset_delta if grouped_offset else records.read()
            relocation = info if grouped_info else records.read()
            if has_addend:
                addend += addend_delta if grouped_addend else records.read()
            require(offset >= 0 and offset % 8 == 0, "Unaligned Android relocation")
            # The emulator uses zero load bias. Leave external imports
            # unresolved and service only known PLT slots in the harness.
            target = addend if relocation == 1027 else 0  # R_AARCH64_RELATIVE
            require(0 <= target < 1 << 64, "Invalid relative relocation target")
            page = offset & -PAGE_SIZE
            pages[page].append((offset - page, target))
        count -= group
    require(records.offset == len(records.data), "Unexpected trailing relocation data")
    return pages


def verify(path, layout):
    with open(path, "rb") as stream, mmap(stream.fileno(), 0, access=ACCESS_READ) as binary:
        require(hashlib.sha256(binary).hexdigest() == layout.digest,
                f"Unexpected engine hash for {layout.version}: {path}")
        elf = ELFFile(stream)
        require(elf.elfclass == 64 and elf.little_endian and elf.header.e_machine == "EM_AARCH64",
                "Expected little-endian ARM64 engine")
        segments = [segment.header for segment in elf.iter_segments() if segment.header.p_type == "PT_LOAD"]
        relocations = packed_relocations(elf.get_section_by_name(".rela.dyn").data())
        check_team(elf, binary, segments, relocations, layout)


def check_team(elf, binary, segments, relocations, layout):
    cpu = Uc(UC_ARCH_ARM64, UC_MODE_ARM)
    image_pages = set()
    source, target = 0x20000000 + GUARD_SIZE, 0x21000000 + GUARD_SIZE
    stack, tls, stop = 0x22000000, 0x23000000, 0x24000000
    arena_size = 3 * PAGE_SIZE
    bounds = {source: 0, target: 0}
    max_stack = 16 * PAGE_SIZE
    for address, length in (
        (source - GUARD_SIZE, arena_size), (target - GUARD_SIZE, arena_size),
        (stack, max_stack), (tls, PAGE_SIZE), (stop, PAGE_SIZE),
    ):
        cpu.mem_map(address, length)
    cpu.reg_write(UC_ARM64_REG_TPIDR_EL0, tls)

    def load_page(emulator, access, address, length, value, user_data):
        page = address & -PAGE_SIZE
        if not page or page in image_pages:
            return False
        data = bytearray(PAGE_SIZE)
        found = False
        for segment in segments:
            start = max(page, segment.p_vaddr)
            finish = min(page + PAGE_SIZE, segment.p_vaddr + segment.p_memsz)
            if start >= finish:
                continue
            found = True
            size = min(finish, segment.p_vaddr + segment.p_filesz) - start
            if size > 0:
                offset = segment.p_offset + start - segment.p_vaddr
                data[start - page:start - page + size] = binary[offset:offset + size]
        if not found:
            return False
        for offset, target_address in relocations.get(page, ()):
            pack_into("<Q", data, offset, target_address)
        emulator.mem_map(page, PAGE_SIZE)
        emulator.mem_write(page, bytes(data))
        image_pages.add(page)
        return True

    def check_write(address, length):
        for team in bounds:
            region = team - GUARD_SIZE
            if address < region + arena_size and address + length > region:
                require(team <= address and address + length <= team + layout.size,
                        f"{layout.version}: native write outside team buffer at {address:#x}")
                bounds[team] = max(bounds[team], address + length - team)

    def observe_write(emulator, access, address, length, value, user_data):
        check_write(address, length)

    cpu.hook_add(UC_HOOK_MEM_UNMAPPED, load_page)
    cpu.hook_add(UC_HOOK_MEM_WRITE, observe_write)
    plt = elf.get_section_by_name(".plt")
    plt_relocations = elf.get_section_by_name(".rela.plt")
    symbols = elf.get_section(plt_relocations["sh_link"])
    imports = {
        plt["sh_addr"] + 32 + 16 * index: symbols.get_symbol(record["r_info_sym"]).name
        for index, record in enumerate(plt_relocations.iter_relocations())
    }

    def call_import(emulator, address, _size, _user_data):
        name = imports.get(address)
        first, second, length, capacity = (emulator.reg_read(register) for register in ARGUMENT_REGISTERS)
        if name == "__cxa_guard_acquire":
            result = int(emulator.mem_read(first, 1)[0] == 0)
        elif name == "__cxa_guard_release":
            check_write(first, 1)
            emulator.mem_write(first, b"\x01")
            result = 0
        elif name == "__cxa_atexit":
            # No process shutdown runs in this isolated constructor test.
            result = 0
        elif name in ("memcpy", "__memcpy_chk", "memset"):
            require(length <= layout.size and (name != "__memcpy_chk" or length <= capacity),
                    f"Unexpected {name} length {length}")
            check_write(first, length)
            if name == "memset":
                data = bytes([second & 0xff]) * length
            else:
                data = bytes(emulator.mem_read(second, length))
            emulator.mem_write(first, data)
            result = first
        elif name in ("strlen", "strnlen"):
            limit = second if name == "strnlen" else layout.size
            require(limit <= layout.size, f"Unexpected {name} limit {limit}")
            result = 0
            while result < limit and emulator.mem_read(first + result, 1)[0]:
                result += 1
            require(name == "strnlen" or result < limit, "Unterminated native string")
        else:
            raise ValueError(f"Unexpected native import at {address:#x}: {name}")
        emulator.reg_write(UC_ARM64_REG_X0, result)
        emulator.reg_write(UC_ARM64_REG_PC, emulator.reg_read(UC_ARM64_REG_LR))

    cpu.hook_add(UC_HOOK_CODE, call_import, begin=plt["sh_addr"], end=plt["sh_addr"] + plt["sh_size"] - 1)

    def call(address, *arguments):
        for register, argument in zip(ARGUMENT_REGISTERS, arguments):
            cpu.reg_write(register, argument)
        cpu.reg_write(UC_ARM64_REG_LR, stop)
        cpu.reg_write(UC_ARM64_REG_SP, stack + max_stack - 16)
        try:
            cpu.emu_start(address, stop, count=4_000_000)
        except UcError as error:
            raise ValueError(f"{layout.version}: ARM64 call {address:#x} failed at "
                             f"{cpu.reg_read(UC_ARM64_REG_PC):#x}: {error}") from error
        require(cpu.reg_read(UC_ARM64_REG_PC) == stop, f"{layout.version}: ARM64 call did not return")
        return cpu.reg_read(UC_ARM64_REG_X0)

    before = b"\xde" * GUARD_SIZE
    after = b"\xcc" * GUARD_SIZE
    for team in bounds:
        cpu.mem_write(team - GUARD_SIZE, before + bytes(layout.size) + after)
        call(layout.constructor, team)
        call(layout.reset, team)

    scratch = tls + 0x100
    club = 0x2134
    cpu.mem_write(scratch, pack("<II", 0, club))
    call(layout.club_setter, source, scratch, scratch + 4)
    team_fields = (
        (4, b"Canary Eleven\x00"), (0x4a, b"CEV\x00"), (0x110, bytes(range(PLAYER_COUNT))),
        (0x168, pack("<Q", 0x123456789abc)), (COUNT_OFFSET, pack("<I", PLAYER_COUNT)),
    )
    for offset, value in team_fields:
        cpu.mem_write(source + offset, value)
    call(layout.identity_setter, source + 0x148, 0x4321, 0x14321)

    set_role, make_position, set_position, get_role, get_position = layout.formation_calls
    positions = []
    for variant in range(2):
        for phase in range(2):
            formation = 0x50 + variant * 0x60 + phase * 0x22
            for slot in range(11):
                role = (slot + variant + phase) % 13
                x, y = slot * 17 + variant * 3, 199 - slot * 8 + phase * 5
                call(set_role, source + formation, slot, role)
                call(make_position, scratch, x, y)
                call(set_position, source + formation, slot, scratch)
                positions.append((formation, slot, role, bytes((x, y))))

    for player in range(PLAYER_COUNT):
        number = player + 1
        row = source + ROWS_OFFSET + player * layout.row_stride
        call(layout.identity_setter, row, number, number)
        cpu.mem_write(row + UNIFORM_OFFSET, pack("<H", number))
        cpu.mem_write(row + layout.serial_offset, pack("<Q", 0xf0000000000 + player))
    call(layout.copy, target, source)

    # The club setter preserves native low-bit flags.
    require(int.from_bytes(cpu.mem_read(target, 4), "little") >> 14 == club, "Club ID changed")
    require(cpu.mem_read(target + 0x148, 16) == pack("<QQ", 0x4321, 0x14321), "Coach identity changed")
    for offset, expected in team_fields:
        require(cpu.mem_read(target + offset, len(expected)) == expected,
                f"{layout.version}: team field {offset:#x} changed")
    for formation, slot, role, expected in positions:
        require(call(get_role, target + formation, slot) == role, "Formation role changed")
        position = call(get_position, target + formation, slot)
        require(target + formation <= position and position + 2 <= target + formation + 0x22,
                "Formation read returned a position outside the formation")
        require(cpu.mem_read(position, 2) == expected, "Formation position changed")
    for player in range(PLAYER_COUNT):
        number = player + 1
        row = target + ROWS_OFFSET + player * layout.row_stride
        fields = ((0, pack("<QQ", number, number)), (UNIFORM_OFFSET, pack("<H", number)),
                  (layout.serial_offset, pack("<Q", 0xf0000000000 + player)))
        for offset, expected in fields:
            require(cpu.mem_read(row + offset, len(expected)) == expected,
                    f"{layout.version}: player {player} field {offset:#x} changed")
    for team in bounds:
        call(layout.destructor, team)
        require(cpu.mem_read(team - GUARD_SIZE, GUARD_SIZE) == before and
                cpu.mem_read(team + layout.size, GUARD_SIZE) == after, "Team canary changed")
        limit = bounds[team]
        require(limit == layout.size - 4, f"Unexpected native team write high-water mark {limit:#x}")
    print(f"{layout.version}: {PLAYER_COUNT}/{PLAYER_COUNT} player rows and {len(positions)} placements preserved, "
          f"guards intact ({layout.size:#x} bytes, write end {max(bounds.values()):#x})")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--legacy", required=True, help="eFootball 11.1.1 ARM64 libUE4.so")
    parser.add_argument("--updated", required=True, help="eFootball 11.2.0 ARM64 libUE4.so")
    args = parser.parse_args()
    verify(args.legacy, LEGACY)
    verify(args.updated, UPDATED)


if __name__ == "__main__":
    main()
