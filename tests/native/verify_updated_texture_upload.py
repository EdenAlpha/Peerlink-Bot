"""Check the 11.2.0 sparse-texture guard against the original ARM64 code.

Run with the verified libUE4.so path. Requires unicorn and pyelftools.
"""
import hashlib
from pathlib import Path
import re
import struct
import sys

from elftools.elf.elffile import ELFFile
from unicorn import Uc, UC_ARCH_ARM64, UC_MODE_ARM
from unicorn.arm64_const import (
    UC_ARM64_REG_PC, UC_ARM64_REG_SP, UC_ARM64_REG_X0, UC_ARM64_REG_X1,
    UC_ARM64_REG_X2, UC_ARM64_REG_X3, UC_ARM64_REG_X4, UC_ARM64_REG_X5,
    UC_ARM64_REG_X6, UC_ARM64_REG_X7, UC_ARM64_REG_X8, UC_ARM64_REG_X9, UC_ARM64_REG_X10,
    UC_ARM64_REG_X19, UC_ARM64_REG_X20, UC_ARM64_REG_X21, UC_ARM64_REG_X22,
    UC_ARM64_REG_X23, UC_ARM64_REG_NZCV,
)

START, LOCK_CALL, CLEANUP = 0x557AEA0, 0x557AEE0, 0x557AF24
REGISTERS = (
    UC_ARM64_REG_X0, UC_ARM64_REG_X1, UC_ARM64_REG_X2, UC_ARM64_REG_X3,
    UC_ARM64_REG_X4, UC_ARM64_REG_X5, UC_ARM64_REG_X6, UC_ARM64_REG_X7,
    UC_ARM64_REG_X8, UC_ARM64_REG_X9, UC_ARM64_REG_X10, UC_ARM64_REG_X19, UC_ARM64_REG_X20,
    UC_ARM64_REG_X21, UC_ARM64_REG_X22, UC_ARM64_REG_X23, UC_ARM64_REG_SP, UC_ARM64_REG_NZCV,
)


def source_words():
    """Exercise the actual compiled patch definition, not a second copy of it."""
    source = (Path(__file__).resolve().parents[2] /
              "app/src/main/jni/game/null_ui_guard.cpp").read_text()
    pattern = r"\{0x557aea0,\s*14,\s*\{([^{}]+)\},\s*\{([^{}]+)\},\s*true,\s*true\}"
    matches = re.findall(pattern, source, re.IGNORECASE | re.DOTALL)
    assert len(matches) == 1, "Expected exactly one 11.2.0 texture guard"
    words = [tuple(int(value.strip(), 16) for value in part.split(",") if value.strip())
             for part in matches[0]]
    assert all(len(array) == 14 for array in words)
    return words


def code_page(path):
    with path.open("rb") as file:
        assert hashlib.file_digest(file, "sha256").hexdigest() == (
            "1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4"
        )
        file.seek(0)
        elf = ELFFile(file)
        page = START & ~0xFFF
        segment = next(segment for segment in elf.iter_segments()
                       if segment["p_type"] == "PT_LOAD"
                       and segment["p_vaddr"] <= page < segment["p_vaddr"] + segment["p_filesz"])
        file.seek(segment["p_offset"] + page - segment["p_vaddr"])
        return file.read(0x1000)


def execute(page, guarded, texture, patch):
    machine = Uc(UC_ARCH_ARM64, UC_MODE_ARM)
    machine.mem_map(START & ~0xFFF, 0x1000)
    machine.mem_write(START & ~0xFFF, page)
    if guarded:
        machine.mem_write(START, struct.pack("<14I", *patch))
    machine.mem_map(0x9C82000, 0x1000)
    machine.mem_map(0x10000000, 0x5000)
    machine.mem_map(0x20000000, 0x1000)
    put = lambda address, value: machine.mem_write(address, struct.pack("<Q", value))
    put(0x9C826C0, 0x10000000)
    put(0x9C826D0, 0x10001000)
    put(0x10001000, 0x10003000)
    put(0x10003000, 0x10002000)
    put(0x10002528, 0x30000000)
    put(0x10004008, texture)
    machine.reg_write(UC_ARM64_REG_X0, 0x10004000)
    machine.reg_write(UC_ARM64_REG_X19, 0x10004100)
    machine.reg_write(UC_ARM64_REG_X20, 0x10004200)
    machine.reg_write(UC_ARM64_REG_X22, 0x10004300)
    machine.reg_write(UC_ARM64_REG_SP, 0x20000800)
    machine.emu_start(START, CLEANUP if texture == 0 and guarded else LOCK_CALL, count=32)
    return machine


def verify(path):
    page = code_page(path)
    original_words, guarded_words = source_words()
    start = START & 0xFFF
    assert struct.unpack("<14I", page[start:start + 56]) == original_words
    assert struct.unpack("<I", page[CLEANUP & 0xFFF:(CLEANUP & 0xFFF) + 4])[0] == 0xF9400260
    original = execute(page, False, 0x10004400, guarded_words)
    guarded = execute(page, True, 0x10004400, guarded_words)
    assert original.reg_read(UC_ARM64_REG_PC) == LOCK_CALL
    assert guarded.reg_read(UC_ARM64_REG_PC) == LOCK_CALL
    assert [original.reg_read(r) for r in REGISTERS] == [guarded.reg_read(r) for r in REGISTERS]
    missing = execute(page, True, 0, guarded_words)
    assert missing.reg_read(UC_ARM64_REG_PC) == CLEANUP
    assert missing.reg_read(UC_ARM64_REG_X19) == 0x10004100
    print("UPDATED_TEXTURE_GUARD_PRESERVES_VALID_UPLOAD_AND_NULL_CLEANUP")


if __name__ == "__main__":
    verify(Path(sys.argv[1]))
