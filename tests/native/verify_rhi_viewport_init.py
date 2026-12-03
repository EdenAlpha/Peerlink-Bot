#!/usr/bin/env python3
"""Verify the versioned NullRHI flags and reproduce the missing viewport array."""
import argparse
from dataclasses import dataclass
from hashlib import file_digest
from pathlib import Path
import re
from struct import pack, unpack

from elftools.elf.elffile import ELFFile
from unicorn import UC_ARCH_ARM64, UC_ERR_READ_UNMAPPED, UC_HOOK_CODE, UC_MODE_ARM, Uc, UcError
from unicorn import arm64_const as reg


@dataclass(frozen=True)
class Version:
    profile: str
    sha256: str
    build_id: str
    null_slot: int
    null_data: int
    initialized_slot: int
    initialized_data: int
    initializer_write: int
    resource_init: int
    resource_registry: int


OLD = Version(
    'kRhi1111',
    '2cea0c85344d7d7f295aea1c2353621f02db78dbccd888a0a21a0508ac330659',
    '9068c18632a8023ad3e9c6faf3fe92d9', 0x99E4E50, 0xA013EAC,
    0x99E5140, 0xA013E0C, 0x4965F34, 0x49F1F18, 0xA034620,
)
NEW = Version(
    'kRhi1120',
    '1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4',
    'fc7a6e42483eda80872b784c69f7b5e4', 0x9C82928, 0xA2CEBEC,
    0x9C82C18, 0xA2CEB4C, 0x4AB8894, 0x4B44878, 0xA2EF360,
)
DEFAULT_SOURCE = Path(__file__).resolve().parents[2] / 'app/src/main/jni/game/null_ui_guard.cpp'
BASE = 0x7000000000
REGISTRY = 0x5000000000
VIEWPORT = REGISTRY + 0x100
BUFFER_SLOTS = 0x5000010000


def signed_leb128(blob):
    value = 0
    count = 0
    for byte in blob:
        value |= (byte & 127) << count
        count += 7
        if not byte & 128:
            yield value - (1 << count) if byte & 64 else value
            value = 0
            count = 0
    assert count == 0


def read_relative_slots(section, targets):
    blob = section.data()
    assert blob[:4] == b'APS2'
    fields = signed_leb128(memoryview(blob)[4:])
    remaining = next(fields)
    offset = next(fields)
    addend = 0
    found = {}
    while remaining and found.keys() != targets:
        count = next(fields)
        flags = next(fields)
        group_info, group_offset, group_addend, has_addend = (flags & (1 << bit) for bit in range(4))
        stride = next(fields) if group_offset else 0
        info = next(fields) if group_info else 0
        delta = next(fields) if group_addend and has_addend else 0
        for _ in range(count):
            offset += stride if group_offset else next(fields)
            entry_info = info if group_info else next(fields)
            addend = addend + (delta if group_addend else next(fields)) if has_addend else 0
            if offset in targets:
                assert entry_info == 1027, 'expected R_AARCH64_RELATIVE'
                found[offset] = addend
        remaining -= count
    return found


def source_profile_slots(path):
    text = path.read_text()
    result = []
    for version in (OLD, NEW):
        profile = re.search(rf'constexpr RhiProfile {version.profile}\{{(.*?)\}};', text, re.S)
        assert profile, version.profile
        slots = re.findall(r'0x[0-9a-f]+', profile[1])
        assert len(slots) == 24
        null_slot = int(slots[11], 16)
        assert null_slot == version.null_slot
        result.append(null_slot)
    ready = re.search(r'constexpr Address kRhiInitializedSlot1120 = (0x[0-9a-f]+);', text)
    assert ready and int(ready[1], 16) == NEW.initialized_slot
    method = re.search(r'void initialize_null_for_android\(Address instance\) \{(.*?)\n\}', text, re.S)
    assert method
    assert 'Address null_flag = pointer(profile->null_flag_slot)' in method[1]
    assert 'pointer(kRhiInitializedSlot1120)' in method[1]
    assert '*reinterpret_cast<uint8_t *>(null_flag) = 0;' in method[1]
    return tuple(result)


class Engine:
    def __init__(self, binary, version):
        self.executable = binary.open('rb')
        assert file_digest(self.executable, 'sha256').hexdigest() == version.sha256
        self.executable.seek(0)
        self.elf = ELFFile(self.executable)
        assert self.elf['e_machine'] == 'EM_AARCH64'
        notes = self.elf.get_section_by_name('.note.gnu.build-id').iter_notes()
        assert any(note['n_desc'] == version.build_id for note in notes)
        expected = {version.null_slot: version.null_data, version.initialized_slot: version.initialized_data}
        assert read_relative_slots(self.elf.get_section_by_name('.rela.dyn'), expected.keys()) == expected
        self.version = version

    def read(self, address, size):
        for part in self.elf.iter_segments():
            if part['p_type'] != 'PT_LOAD':
                continue
            start, limit = part['p_vaddr'], part['p_vaddr'] + part['p_filesz']
            if start <= address and address + size <= limit:
                self.executable.seek(part['p_offset'] + address - start)
                return self.executable.read(size)
        raise ValueError(f'address {address:#x} is outside loadable file ranges')

    def close(self):
        self.executable.close()


class Fixture:
    def __init__(self, engine, host_slot):
        self.engine = engine
        version = engine.version
        self.machine = Uc(UC_ARCH_ARM64, UC_MODE_ARM)
        self.pages = set()
        self.put(BASE + version.initialized_slot, BASE + version.initialized_data)
        self.put(BASE + version.null_slot, BASE + version.null_data)
        self.put(BASE + version.initialized_data, 0, '<B')
        self.put(BASE + version.null_data, 1, '<B')
        self.put(BASE + version.resource_registry, REGISTRY)
        self.put(REGISTRY, 0)
        self.put(VIEWPORT + 0x300, 0, '<I')

        start = version.initializer_write
        self.load_code(start, start + 12)
        self.machine.reg_write(reg.UC_ARM64_REG_X20, 1)
        self.machine.emu_start(BASE + start, BASE + start + 12, count=3)
        assert self.get(BASE + version.initialized_data, '<B') == 1
        assert self.get(BASE + version.null_data, '<B') == 1
        clear_address = self.get(BASE + host_slot)
        self.put(clear_address, 0, '<B')

    def load_code(self, start, stop):
        self.write(BASE + start, self.engine.read(start, stop - start))

    def write(self, address, blob):
        for page in range(address & ~4095, address + len(blob), 4096):
            if page not in self.pages:
                self.machine.mem_map(page, 4096)
                self.pages.add(page)
        self.machine.mem_write(address, blob)

    def put(self, address, value, spec='<Q'):
        self.write(address, pack(spec, value))

    def get(self, address, spec='<Q'):
        size = {'<Q': 8, '<I': 4, '<B': 1}[spec]
        return unpack(spec, self.machine.mem_read(address, size))[0]

    def dispatches_resource_init(self):
        start = self.engine.version.resource_init + 0xC0
        init_block = start + 0x1C
        skip_block = start + 0x54
        self.load_code(start, skip_block + 4)
        self.machine.reg_write(reg.UC_ARM64_REG_X19, VIEWPORT)
        self.machine.reg_write(reg.UC_ARM64_REG_X20, 0)
        event = []

        def check(uc, pc, _, __):
            if pc in (BASE + init_block, BASE + skip_block):
                event.append(pc)
                uc.emu_stop()

        hook = self.machine.hook_add(UC_HOOK_CODE, check)
        self.machine.emu_start(BASE + start, BASE + skip_block + 4, count=16)
        self.machine.hook_del(hook)
        assert self.get(REGISTRY) == VIEWPORT
        assert len(event) == 1
        return event[0] == BASE + init_block

    def initializes_viewport_buffers(self):
        start, end = 0x5C77A88, 0x5C77B14
        self.load_code(start, end + 4)
        for allocator in (0x5C79D90, 0x5C79E20):
            self.write(BASE + allocator, pack('<I', 0xD65F03C0))
        self.machine.reg_write(reg.UC_ARM64_REG_X19, VIEWPORT)
        allocations = []

        def allocate(uc, pc, _, __):
            if pc in (BASE + 0x5C79D90, BASE + 0x5C79E20):
                field = uc.reg_read(reg.UC_ARM64_REG_X0)
                address = BUFFER_SLOTS + len(allocations) * 8
                self.put(address, 0xDEADBEEF)
                self.put(field, address)
                allocations.append(field - VIEWPORT)

        hook = self.machine.hook_add(UC_HOOK_CODE, allocate)
        self.machine.emu_start(BASE + start, BASE + end, count=60)
        self.machine.hook_del(hook)
        assert self.machine.reg_read(reg.UC_ARM64_REG_PC) == BASE + end
        assert allocations == [0x2B8, 0x2C8, 0x2D8]
        assert self.get(VIEWPORT + 0x2C0, '<I') == self.get(VIEWPORT + 0x2D0, '<I') == 1
        assert self.get(self.get(VIEWPORT + 0x2C8)) == 0

    def advances_viewport_frame(self, should_survive):
        start, end = 0x5C76858, 0x5C76888
        self.load_code(start, end + 4)
        self.machine.reg_write(reg.UC_ARM64_REG_X19, VIEWPORT)
        try:
            self.machine.emu_start(BASE + start, BASE + end, count=20)
        except UcError as failure:
            assert not should_survive and failure.errno == UC_ERR_READ_UNMAPPED
            assert self.machine.reg_read(reg.UC_ARM64_REG_PC) == BASE + 0x5C76878
            assert self.machine.reg_read(reg.UC_ARM64_REG_X8) == 0
            assert self.machine.reg_read(reg.UC_ARM64_REG_X9) == 1
            assert self.machine.reg_read(reg.UC_ARM64_REG_X10) == 0
        else:
            assert should_survive and self.machine.reg_read(reg.UC_ARM64_REG_PC) == BASE + end
            assert self.get(VIEWPORT + 0x300, '<I') == 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--old-engine', type=Path, required=True)
    parser.add_argument('--new-engine', type=Path, required=True)
    parser.add_argument('--source', type=Path, default=DEFAULT_SOURCE)
    args = parser.parse_args()
    old_slot, new_slot = source_profile_slots(args.source)
    old = Engine(args.old_engine, OLD)
    new = Engine(args.new_engine, NEW)
    try:
        assert Fixture(old, old_slot).dispatches_resource_init()
        regressed = Fixture(new, NEW.initialized_slot)
        assert not regressed.dispatches_resource_init()
        regressed.advances_viewport_frame(should_survive=False)
        corrected = Fixture(new, new_slot)
        assert corrected.dispatches_resource_init()
        corrected.initializes_viewport_buffers()
        corrected.advances_viewport_frame(should_survive=True)
    finally:
        old.close()
        new.close()
    print('Pinned both binaries and relocation targets, and verified the production profile constants')
    print('11.1 profile reaches the original native resource initialization block')
    print('11.2 v4 profile skips native resource initialization and hits the reported 0x5c76878 fault')
    print('11.2 corrected profile reaches native initialization and survives the same viewport frame access')


if __name__ == '__main__':
    main()
