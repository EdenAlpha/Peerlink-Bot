#!/usr/bin/env python3
"""Exercise the 11.2 sparse-render guard. Pass --engine with the pinned libUE4.so."""
import argparse
from hashlib import file_digest
import re
from pathlib import Path
from struct import pack, unpack

from elftools.elf.elffile import ELFFile
from unicorn import UC_ARCH_ARM64, UC_HOOK_CODE, UC_MODE_ARM, Uc
from unicorn import arm64_const as arm


EXPECTED_BUILD_ID = 'fc7a6e42483eda80872b784c69f7b5e4'
EXPECTED_SHA256 = '1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4'
DEFAULT_SOURCE = Path(__file__).resolve().parents[2] / 'app/src/main/jni/game/null_ui_guard.cpp'
ENGINE = 0x7000000000
CALLBACK = ENGINE + 0x614D33C
DISPATCHER = ENGINE + 0x614DC0C
UNLINK = ENGINE + 0x614C048
MARKER_INIT = ENGINE + 0x441FD70
GUARD_SITE = ENGINE + 0x614D3C4
CONTINUE = ENGINE + 0x614D3C8
GRAPH_BUILD = ENGINE + 0x4B27750
GRAPH_GLOBAL_PAGE = ENGINE + 0x9C87000
CLEANUP = ENGINE + 0x614D53C
VTABLE = ENGINE + 0x98933F0
IMMEDIATE_CONTEXT = ENGINE + 0x4B40120
FETCH_ADD = ENGINE + 0x8E56160
RELEASE_LAST_OWNER = ENGINE + 0x43C4750
POOL_KEY_OBJECT = ENGINE + 0x43C46C4
POOL_GET = ENGINE + 0x8E56830
RET = ENGINE + 0x6210000
STACK = 0x5000000000
TLS = STACK + 0x10000
SCOPE = STACK + 0x20000
RESOURCE = STACK + 0x30000
PREVIOUS = STACK + 0x40000
NEXT = STACK + 0x50000
UPDATE = STACK + 0x60000
OWNER = STACK + 0x70000
POOL_KEY = STACK + 0x80000
POOL = STACK + 0x90000
CONTEXT = STACK + 0xA0000
DESTINATION_TEXTURE = STACK + 0xB0000
SOURCE_TEXTURE = STACK + 0xC0000

# The fixture seeds the stack canary, caller-saved registers and SIMD state.
# Native code may change caller-saved registers after taking either path.
X_REGISTERS = [getattr(arm, f'UC_ARM64_REG_X{i}') for i in range(31)]
Q_REGISTERS = [getattr(arm, f'UC_ARM64_REG_Q{i}') for i in range(32)]
ALL_REGISTERS = X_REGISTERS + Q_REGISTERS + [arm.UC_ARM64_REG_SP, arm.UC_ARM64_REG_NZCV]


def branch(start, end):
    delta = end - start
    assert delta % 4 == 0 and -(1 << 27) <= delta < (1 << 27)
    return 0x14000000 | ((delta // 4) & 0x03FFFFFF)


def emitted_guard(thunk):
    instructions = [
        0xF9402E68,                             # ldr x8, [x19, #0x58]
        0xB4000088,                             # cbz x8, missing
        0xF9400A68,                             # ldr x8, [x19, #0x10]
        0xB4000048,                             # cbz x8, missing
        0x14000002,                             # b present
        branch(thunk + 20, CLEANUP),            # missing: b original cleanup
        0x58000048,                             # present: ldr x8, literal
        branch(thunk + 28, CONTINUE),           # b original continuation
    ]
    return pack('<8IQ', *instructions, GRAPH_GLOBAL_PAGE)


def verify_source(path):
    source = path.read_text()
    match = re.search(r'bool install_updated_mip_guard\(\) \{(.*?)\n\}', source, re.S)
    assert match, 'could not find production mip guard'
    function = re.sub(r'//[^\n]*', '', match[1])
    for name, target in (('site_offset', GUARD_SITE), ('cleanup_offset', CLEANUP),
                         ('page_offset', GRAPH_GLOBAL_PAGE)):
        actual = re.search(rf'Address {name} = (0x[0-9a-f]+);', function)
        assert actual and int(actual[1], 16) == target - ENGINE, name
    original_words = {}
    for name, target in (('expected', GUARD_SITE - 12), ('cleanup', CLEANUP)):
        body = re.search(rf'uint32_t {name}\[\] = \{{([^}}]+)\}};', function)
        assert body, name
        values = [int(value, 16) for value in re.findall(r'0x[0-9a-f]+', body[1])]
        original_words[target] = pack(f'<{len(values)}I', *values)
    block = re.search(r'const Code code\{\{(.*?)\}, engine \+ page_offset\};', function, re.S)
    assert block, 'literal must be the relocated original ADRP page'
    assert 'static_assert(offsetof(Code, original_page) == 32)' in function
    assert 'const uint32_t enter = checked_branch(site, entry)' in function
    assert 'set_code(site_offset, &enter, sizeof(enter))' in function
    entries = re.findall(r'0x[0-9a-f]+|checked_branch\([^)]*\)', block[1])
    assert len(entries) == 8
    assert entries[5] == 'checked_branch(entry + 20, engine + cleanup_offset)'
    assert entries[7] == 'checked_branch(entry + 28, site + 4)'
    fixture_words = unpack('<8IQ', emitted_guard(ENGINE + 0x6200000))
    for index in (0, 1, 2, 3, 4, 6):
        assert int(entries[index], 16) == fixture_words[index], (index, entries[index])
    return original_words


def read_program(path, original_words):
    regions = {
        CALLBACK: 0x278,
        DISPATCHER: 0x1A4,
        UNLINK: 0x2C,
    }
    code = {}
    with path.open('rb') as executable:
        digest = file_digest(executable, 'sha256').hexdigest()
        assert digest == EXPECTED_SHA256, f'engine SHA-256 mismatch {digest}'
        executable.seek(0)
        elf = ELFFile(executable)
        assert elf['e_machine'] == 'EM_AARCH64'
        notes = elf.get_section_by_name('.note.gnu.build-id').iter_notes()
        assert any(note['n_desc'] == EXPECTED_BUILD_ID for note in notes)
        for segment in elf.iter_segments():
            if segment['p_type'] != 'PT_LOAD':
                continue
            start, size = segment['p_vaddr'], segment['p_filesz']
            for addr, count in regions.items():
                offset = addr - ENGINE
                if start <= offset and offset + count <= start + size:
                    executable.seek(segment['p_offset'] + offset - start)
                    code[addr] = executable.read(count)
    assert code.keys() == regions.keys()
    for address, expected in original_words.items():
        start = address - CALLBACK
        assert code[CALLBACK][start:start + len(expected)] == expected, hex(address)
    site_offset = GUARD_SITE - CALLBACK
    actual_adrp = code[CALLBACK][site_offset:site_offset + 4]
    # Decode the original PC-relative page operand to check the literal used by the guard.
    original = unpack('<I', actual_adrp)[0]
    assert original & 0x9F00001F == 0x90000008
    displacement = ((original >> 5) & 0x7FFFF) << 2 | ((original >> 29) & 3)
    displacement = (displacement ^ (1 << 20)) - (1 << 20)
    assert (GUARD_SITE & ~4095) + (displacement << 12) == GRAPH_GLOBAL_PAGE
    return code


class Fixture:
    def __init__(self, code, thunk, source, destination, flags, owner_count):
        self.machine = Uc(UC_ARCH_ARM64, UC_MODE_ARM)
        self.mapped_pages = set()
        self.sp = STACK + 0xFE0
        self.trace = []
        self.guard_state = None
        self.released_owners = []
        self.graph_state = None
        self.resume_state = None
        self.source = source
        self.destination = destination
        self.owner_count = owner_count
        for name, p in zip(ALL_REGISTERS, range(len(ALL_REGISTERS))):
            self.machine.reg_write(name, 0x12123412212120 + p)
        self.machine.reg_write(arm.UC_ARM64_REG_SP, self.sp)
        self.machine.reg_write(arm.UC_ARM64_REG_NZCV, flags)
        self.machine.reg_write(arm.UC_ARM64_REG_TPIDR_EL0, TLS)
        self.write_x(0, UPDATE)
        self.write_x(30, RET)
        self.saved_registers = self.registers()[19:31]
        for address, blob in code.items():
            self.load(address, blob)
        if thunk is not None:
            self.load(thunk, emitted_guard(thunk))
            self.load(GUARD_SITE, pack('<I', branch(GUARD_SITE, thunk)))
        self.map(STACK)
        self.put(TLS + 0x28, 0xDECAFAB)
        for address in (RET, GRAPH_BUILD, MARKER_INIT, IMMEDIATE_CONTEXT, FETCH_ADD,
                        RELEASE_LAST_OWNER, POOL_KEY_OBJECT, POOL_GET):
            self.load(address, pack('<I', 0xD65F03C0))
        initial_state = {
            GRAPH_GLOBAL_PAGE + 0xF40: CONTEXT + 0x38,
            CONTEXT + 0x38: 0x401000,
            UPDATE + 0x10: RESOURCE,
            UPDATE + 0x18: 1,
            UPDATE + 0x20: 1,
            UPDATE + 0x28: OWNER if owner_count else 0,
            OWNER + 0x50: owner_count,
            VTABLE + 0xA0: CALLBACK,
            RESOURCE: VTABLE,
            RESOURCE + 0x10: source,
            RESOURCE + 0x58: destination,
            RESOURCE + 0x68: PREVIOUS,
            RESOURCE + 0x70: NEXT,
            PREVIOUS + 0x08: RESOURCE + 0x68,
            NEXT: RESOURCE + 0x68,
            SCOPE + 0x10: 0x110,
            SCOPE + 0x20: 0x220,
            SCOPE + 0x28: 0x280,
            SCOPE + 0x30: 7,
            POOL_KEY: 5,
            POOL + 0x08: 0x21182218,
            POOL + 0x10: 6,
        }
        for address, value in initial_state.items():
            self.put(address, value)
        self.machine.hook_add(UC_HOOK_CODE, self.step)

    def map(self, address):
        begin = address & ~4095
        if begin not in self.mapped_pages:
            self.machine.mem_map(begin, 4096)
            self.mapped_pages.add(begin)

    def load(self, address, blob):
        for page in range(address & ~4095, address + len(blob), 4096):
            self.map(page)
        self.machine.mem_write(address, blob)

    def put(self, address, value, spec='<Q'):
        self.load(address, pack(spec, value))

    def get(self, address, spec='<Q'):
        size = {'<Q': 8, '<I': 4, '<B': 1}[spec]
        return unpack(spec, self.machine.mem_read(address, size))[0]

    def write_x(self, register, value):
        self.machine.reg_write(X_REGISTERS[register], value)

    def read_x(self, register):
        return self.machine.reg_read(X_REGISTERS[register])

    def registers(self):
        return tuple(self.machine.reg_read(register) for register in ALL_REGISTERS)

    def snapshot(self):
        return (
            self.registers(),
            bytes(self.machine.mem_read(STACK, 4096)),
            bytes(self.machine.mem_read(RESOURCE, 4096)),
            bytes(self.machine.mem_read(SCOPE, 4096)),
            self.get(PREVIOUS + 8), self.get(NEXT),
        )

    def step(self, machine, pc, _, __):
        self.trace.append(pc)
        if pc == MARKER_INIT:
            self.write_x(0, SCOPE)
        elif pc == IMMEDIATE_CONTEXT:
            self.write_x(0, CONTEXT)
        elif pc == FETCH_ADD:
            address = self.read_x(1)
            old = self.get(address, '<I')
            assert address == OWNER + 0x50
            self.put(address, (old + self.read_x(0)) & 0xFFFFFFFF, '<I')
            self.write_x(0, old)
        elif pc == RELEASE_LAST_OWNER:
            self.released_owners.append(self.read_x(0))
        elif pc == POOL_KEY_OBJECT:
            self.write_x(0, POOL_KEY)
        elif pc == POOL_GET:
            assert self.read_x(0) == 5
            self.write_x(0, POOL)
        elif pc == GUARD_SITE:
            self.guard_state = self.registers()
        elif pc in (CONTINUE, CLEANUP):
            assert self.guard_state[-1] == self.registers()[-1], 'guard modified NZCV'
            if pc == CONTINUE:
                self.resume_state = self.snapshot()
        elif pc == GRAPH_BUILD:
            self.graph_state = self.snapshot()
            machine.emu_stop()
        elif pc == RET:
            machine.emu_stop()

    def run(self):
        self.machine.emu_start(DISPATCHER, RET + 4, count=200)
        assert self.get(RESOURCE + 0x68) == self.get(RESOURCE + 0x70) == 0
        assert self.get(PREVIOUS + 8) == NEXT and self.get(NEXT) == PREVIOUS
        if self.source and self.destination:
            assert self.trace[-1] == GRAPH_BUILD
            assert CONTINUE in self.trace and CLEANUP not in self.trace
            assert self.resume_state[0][8] == GRAPH_GLOBAL_PAGE
            assert self.get(SCOPE + 0x30, '<I') == 8
            return self.resume_state, self.graph_state
        assert self.trace[-1] == RET, 'dispatcher did not return'
        assert CLEANUP in self.trace and CONTINUE not in self.trace
        assert GRAPH_BUILD not in self.trace
        assert self.get(SCOPE + 0x10) == 0x110
        assert self.get(SCOPE + 0x28) == 0x280
        assert self.get(SCOPE + 0x30, '<I') == 7
        assert self.get(UPDATE + 0x20, '<B') == 0
        assert self.get(OWNER + 0x50, '<I') == max(0, self.owner_count - 1)
        assert self.released_owners == ([OWNER] if self.owner_count == 1 else [])
        assert self.get(POOL + 0x08) == UPDATE and self.get(POOL + 0x10, '<I') == 7
        assert self.get(UPDATE) == 0x21182218
        assert self.get(RESOURCE + 0x10) == self.source
        assert self.get(RESOURCE + 0x58) == self.destination
        assert self.registers()[19:31] == self.saved_registers
        assert self.machine.reg_read(arm.UC_ARM64_REG_SP) == self.sp


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--engine', type=Path, required=True)
    parser.add_argument('--source', type=Path, default=DEFAULT_SOURCE)
    args = parser.parse_args()
    code = read_program(args.engine, verify_source(args.source))
    print('Production constants and engine SHA-256 verified')
    valid = 0
    missing = 0
    for flags in (0, 0x10000000, 0x20000000, 0x40000000, 0x80000000, 0xF0000000):
        baseline = Fixture(code, None, SOURCE_TEXTURE, DESTINATION_TEXTURE, flags, 1).run()
        for thunk in (ENGINE + 0x5F00000, ENGINE + 0x6200000):
            assert baseline == Fixture(code, thunk, SOURCE_TEXTURE, DESTINATION_TEXTURE, flags, 1).run()
            valid += 1
            for source, dest in ((SOURCE_TEXTURE, 0), (0, DESTINATION_TEXTURE), (0, 0)):
                for owners in (0, 1, 2):
                    Fixture(code, thunk, source, dest, flags, owners).run()
                    missing += 1
    print(f'{valid} present cases identical on original continuation and at graph entry')
    print(f'{missing} missing cases returned through original callback and dispatcher cleanup')


if __name__ == '__main__':
    main()
