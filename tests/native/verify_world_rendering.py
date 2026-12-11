"""Exercise eFootball's verified 11.1.1 and 11.2.0 world-rendering setter, getter and draw decision.

Usage: python verify_world_rendering.py /path/to/libUE4.so
Requires unicorn and pyelftools. Does not run a match or measure elapsed CPU.
Only engine lookups and the platform's rendering eligibility are represented by fixtures.
"""
import hashlib
import struct
import sys
from pathlib import Path
from typing import NamedTuple

from elftools.elf.elffile import ELFFile
from unicorn import Uc, UC_ARCH_ARM64, UC_MODE_ARM, UC_HOOK_CODE
from unicorn.arm64_const import (
    UC_ARM64_REG_PC, UC_ARM64_REG_SP, UC_ARM64_REG_X0, UC_ARM64_REG_X1,
    UC_ARM64_REG_X27, UC_ARM64_REG_X30,
)

class WorldRendering(NamedTuple):
    setter: int
    getter: int
    resolve_world: int
    resolve_viewport: int
    draw_decision: int
    draw_world: int
    skip_world: int
    renderer: int
    engine_ptr: int
    platform_ptr: int


PROFILES = {
    "2cea0c85344d7d7f295aea1c2353621f02db78dbccd888a0a21a0508ac330659": WorldRendering(
        0x5D16C74, 0x5D16CD0, 0x6031D10, 0x6066E68, 0x5D2F360, 0x5D2F410,
        0x5D2F438, 0x5CEF19C, 0x99E4C00, 0x99E81D0),
    "1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4": WorldRendering(
        0x5E69690, 0x5E696EC, 0x618472C, 0x61B9884, 0x5E81D7C, 0x5E81E2C,
        0x5E81E54, 0x5E41BB8, 0x9C826D8, 0x9C85DA8),
}
OBJECTS, VIEWPORT, WORLD = 0x10010000, 0x10010800, 0x10010A00
PLATFORM_CHECK, RETURN = 0x10011000, 0x10011040
STACK = 0x10012000


class ViewportFixture:
    def __init__(self, path):
        with path.open("rb") as native:
            digest = hashlib.file_digest(native, "sha256").hexdigest()
        if digest not in PROFILES:
            raise ValueError("Expected a verified eFootball 11.1.1 or 11.2.0 engine")
        self.profile = PROFILES[digest]
        self.cpu = Uc(UC_ARCH_ARM64, UC_MODE_ARM)
        regions = {addr & ~0xFFF for addr in (
            self.profile.setter, self.profile.draw_decision, self.profile.resolve_world, self.profile.resolve_viewport, self.profile.renderer,
            self.profile.engine_ptr, self.profile.platform_ptr, OBJECTS, PLATFORM_CHECK, STACK,
        )}
        for page in regions:
            self.cpu.mem_map(page, 4096)
        with path.open("rb") as native:
            elf = ELFFile(native)
            text = elf.get_section_by_name(".text")
            for page in (self.profile.setter & ~4095, self.profile.draw_decision & ~4095):
                native.seek(text["sh_offset"] + page - text["sh_addr"])
                self.cpu.mem_write(page, native.read(4096))

        def pointer(address, value):
            self.cpu.mem_write(address, struct.pack("<Q", value))

        pointer(self.profile.engine_ptr, OBJECTS)
        pointer(OBJECTS, OBJECTS + 0x20)
        pointer(self.profile.platform_ptr, OBJECTS + 0x40)
        pointer(OBJECTS + 0x40, OBJECTS + 0x80)
        pointer(OBJECTS + 0x80, OBJECTS + 0x100)
        pointer(OBJECTS + 0x100 + 0x118, PLATFORM_CHECK)
        pointer(OBJECTS + 0x380, OBJECTS + 0x400)
        self.world = WORLD
        self.viewport = VIEWPORT
        self.allowed = True
        self.route = None
        for address in (self.profile.resolve_world, self.profile.resolve_viewport, self.profile.renderer, PLATFORM_CHECK,
                        self.profile.draw_world, self.profile.skip_world):
            self.cpu.hook_add(UC_HOOK_CODE, self.callback, begin=address, end=address)

    def callback(self, cpu, address, size, user_data):
        if address in (self.profile.draw_world, self.profile.skip_world):
            self.route = address
            cpu.emu_stop()
            return
        result = {self.profile.resolve_world: self.world, self.profile.resolve_viewport: self.viewport,
                  self.profile.renderer: OBJECTS + 0x380, PLATFORM_CHECK: int(self.allowed)}[address]
        cpu.reg_write(UC_ARM64_REG_X0, result)
        cpu.reg_write(UC_ARM64_REG_PC, cpu.reg_read(UC_ARM64_REG_X30))

    def call(self, start, enabled=False):
        self.cpu.reg_write(UC_ARM64_REG_SP, STACK + 0x500)
        self.cpu.reg_write(UC_ARM64_REG_X0, WORLD)
        self.cpu.reg_write(UC_ARM64_REG_X1, int(enabled))
        self.cpu.reg_write(UC_ARM64_REG_X30, RETURN)
        self.cpu.emu_start(start, RETURN, count=100)
        assert self.cpu.reg_read(UC_ARM64_REG_PC) == RETURN
        return self.cpu.reg_read(UC_ARM64_REG_X0)

    def draw(self, views, allowed):
        self.allowed = allowed
        self.route = None
        sp = STACK + 0x500
        self.cpu.reg_write(UC_ARM64_REG_SP, sp)
        self.cpu.reg_write(UC_ARM64_REG_X27, VIEWPORT)
        self.cpu.mem_write(sp + 0x1A8, struct.pack("<i", views))
        self.cpu.mem_write(sp + 0x1D4, struct.pack("<i", 0))
        self.cpu.emu_start(self.profile.draw_decision, RETURN, count=100)
        assert self.route in (self.profile.draw_world, self.profile.skip_world)
        return self.route


def verify(path):
    fixture = ViewportFixture(path)
    cases = 0
    for prior_flags in range(256):
        for enabled in (False, True):
            original = bytearray((index + prior_flags) % 256 for index in range(256))
            original[0x6C] = prior_flags
            fixture.cpu.mem_write(VIEWPORT, bytes(original))
            fixture.call(fixture.profile.setter, enabled)
            expected = original[:]
            expected[0x6C] = prior_flags & ~4 if enabled else prior_flags | 4
            assert fixture.cpu.mem_read(VIEWPORT, len(expected)) == expected
            assert fixture.call(fixture.profile.getter) == int(enabled)
            for views in (0, 1):
                for allowed in (False, True):
                    assert fixture.draw(views, allowed) == (
                        fixture.profile.draw_world if enabled and views and allowed else fixture.profile.skip_world)
                    cases += 1
    for world, viewport in ((0, VIEWPORT), (WORLD, 0)):
        fixture.world, fixture.viewport = world, viewport
        before = fixture.cpu.mem_read(VIEWPORT, 256)
        fixture.call(fixture.profile.setter, False)
        assert fixture.cpu.mem_read(VIEWPORT, 256) == before
        assert fixture.call(fixture.profile.getter) == 0
    print(f"PASS: {cases} draw decisions and two missing-context cases. "
          "The setter changes only the world-draw flag in the test viewport.")


if __name__ == "__main__":
    verify(Path(sys.argv[1]))
