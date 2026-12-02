"""Run the eFootball 11.1.1 player-clothing quality decision offline.

Usage: python verify_player_cloth_quality.py /path/to/libUE4.so
Requires unicorn and pyelftools. The player, mesh, settings and thread IDs
are fixtures. The quality branch, suspension flag and getter are original
engine code. The resume notification after clearing the flag is stubbed.
"""
import hashlib
import struct
import sys
from itertools import product
from pathlib import Path

from elftools.elf.elffile import ELFFile
from unicorn import UC_ARCH_ARM64, UC_HOOK_CODE, UC_MODE_ARM, Uc
from unicorn.arm64_const import (
    UC_ARM64_REG_PC, UC_ARM64_REG_X0, UC_ARM64_REG_X19, UC_ARM64_REG_X20,
    UC_ARM64_REG_X30,
)

ENGINE_SHA256 = "2cea0c85344d7d7f295aea1c2353621f02db78dbccd888a0a21a0508ac330659"
READ_CLOTH_SETTING, CONTINUE_PLAYER_SETUP = 0x394B178, 0x394B22C
SUSPEND, RESUME, IS_SUSPENDED = 0x591B3B4, 0x591B3D0, 0x591B3F0
GET_TID, RESUME_NOTIFICATION = 0x8C1BC20, 0x5F5DEF8
THREADED_PTR, GAME_TID_PTR = 0x99E4CD0, 0x99E4CD8
CLOTH_PTR, SKIP_RESUME_PTR = 0x9D11368, 0x9D11B90
PLAYER, MESH, SETTINGS = 0x11000000, 0x11003000, 0x11006000


def verify(path):
    cpu = Uc(UC_ARCH_ARM64, UC_MODE_ARM)
    code_pages = {address & ~4095 for address in (READ_CLOTH_SETTING, SUSPEND)}
    other_pages = {address & ~4095 for address in (
        GET_TID, RESUME_NOTIFICATION, THREADED_PTR, CLOTH_PTR, PLAYER, MESH, SETTINGS,
    )}
    for page in code_pages | other_pages:
        cpu.mem_map(page, 4096)
    with path.open("rb") as src:
        if hashlib.file_digest(src, "sha256").hexdigest() != ENGINE_SHA256:
            raise ValueError("Expected the verified 11.1.1 engine")
        src.seek(0)
        section = ELFFile(src).get_section_by_name(".text")
        for page in code_pages:
            src.seek(section["sh_offset"] + page - section["sh_addr"])
            cpu.mem_write(page, src.read(4096))

    for address, offset in ((THREADED_PTR, 0), (GAME_TID_PTR, 4), (CLOTH_PTR, 8), (SKIP_RESUME_PTR, 16)):
        cpu.mem_write(address, struct.pack("<Q", SETTINGS + offset))
    cpu.mem_write(SETTINGS + 4, struct.pack("<I", 17))
    called = []

    def callback(cpu, address, size, user_data):
        if address in (SUSPEND, RESUME):
            called.append(address)
            return  # Execute the original function.
        if address == GET_TID:
            cpu.reg_write(UC_ARM64_REG_X0, current_tid)
        cpu.reg_write(UC_ARM64_REG_PC, cpu.reg_read(UC_ARM64_REG_X30))

    for address in (GET_TID, RESUME_NOTIFICATION, SUSPEND, RESUME):
        cpu.hook_add(UC_HOOK_CODE, callback, begin=address, end=address)

    count = 0
    for (threaded, current_tid), values, excluded, skip_resume, prior in product(
        ((False, 17), (True, 17), (True, 31)), product((0, 4), repeat=2),
        (False, True), (False, True), (False, True),
    ):
        called.clear()
        cpu.mem_write(SETTINGS, bytes([threaded]))
        cpu.mem_write(SETTINGS + 8, struct.pack("<II", *values))
        cpu.mem_write(SETTINGS + 16, bytes([skip_resume, skip_resume]))
        cpu.mem_write(PLAYER + 0xDA5, bytes([excluded]))
        cpu.mem_write(MESH + 0x8A9, bytes([0x50, 0x10]))
        cpu.mem_write(MESH + 0x8B4, bytes([0x81 | (4 if prior else 0)]))
        cpu.mem_write(MESH + 0xED0, bytes([0]))
        cpu.reg_write(UC_ARM64_REG_X19, PLAYER)
        cpu.reg_write(UC_ARM64_REG_X20, MESH)
        cpu.emu_start(READ_CLOTH_SETTING, CONTINUE_PLAYER_SETUP, count=100)
        assert cpu.reg_read(UC_ARM64_REG_PC) == CONTINUE_PLAYER_SETUP

        setting = values[int(threaded and current_tid != 17)]
        disabled = setting == 0 or excluded
        expected = [] if skip_resume else [RESUME]
        assert called == ([SUSPEND] if disabled else expected)
        cpu.reg_write(UC_ARM64_REG_X0, MESH)
        cpu.reg_write(UC_ARM64_REG_X30, CONTINUE_PLAYER_SETUP)
        cpu.emu_start(IS_SUSPENDED, CONTINUE_PLAYER_SETUP, count=32)
        assert cpu.reg_read(UC_ARM64_REG_PC) == CONTINUE_PLAYER_SETUP
        assert cpu.reg_read(UC_ARM64_REG_X0) == (disabled or (skip_resume and prior))
        assert cpu.mem_read(MESH + 0xED0, 1) == bytes([disabled])
        assert cpu.mem_read(MESH + 0x8A9, 2) == bytes([0x50, 0x10 | int(disabled)])
        count += 1
    print(f"PASS: {count} clothing quality decisions reached normal player setup.")


if __name__ == "__main__":
    verify(Path(sys.argv[1]))
