#!/usr/bin/env python3
"""Validate 11.2 startup lock ownership and the proposed single native release.

Executes retained ARM64 instructions. The mutex, Java/native event handoff and
host preflight/publication are fixture models, not Android device execution.
"""
import argparse
from hashlib import file_digest
from pathlib import Path
import re
from struct import pack, unpack

from elftools.elf.elffile import ELFFile
from unicorn import UC_ARCH_ARM64, UC_HOOK_CODE, UC_MODE_ARM, Uc
from unicorn import arm64_const as reg


DEFAULT_SOURCE = Path(__file__).resolve().parents[2] / 'app/src/main/jni/game/null_ui_guard.cpp'
SHA256 = '1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4'
BUILD_ID = 'fc7a6e42483eda80872b784c69f7b5e4'
BASE = 0x7000000000
GET_TID = 0x8E567A0
MUTEX_LOCK = 0x8E56760
MUTEX_UNLOCK = 0x8E56770
GAME_THREAD_ID = 0xA264C90
READY = 0x9D127FC
WINDOW_MUTEX = 0x9D127D4
APP_ACTIVE = 0x9D128A8
SET_ID = 0x28BF9B4
LOCK_PREINIT = 0x28BF76C
ANDROID_UNLOCK = 0x28BEB30
SUSPEND_LOCK = 0x28C1A8C
STOCK_FACTORY = 0x4ABA3E4
OUTER_FACTORY_CALL = 0x4ABD3AC
OUTER_INIT_CALL = 0x4ABD3C0
RETURN = 0x6210000
GAME_TID = 5269
EVENT_TID = 5270
UNLOCK_WORDS = (0x9003A2A8, 0x9003A2A0, 0x911F5000, 0x52800029, 0x391FF109, 0x15965F0B)


def verify_source(path):
    source = re.sub(r'//[^\n]*', '', path.read_text())
    for name, expected in (('kAndroidWindowUnlock1120', ANDROID_UNLOCK),
                           ('kAndroidWindowReady1120', READY),
                           ('kAndroidGameThreadId1120', GAME_THREAD_ID)):
        actual = re.search(rf'constexpr Address {name} = (0x[0-9a-f]+);', source)
        assert actual and int(actual[1], 16) == expected, name

    def body(definition):
        function = re.search(re.escape(definition) + r' \{(.*?)\n\}', source, re.S)
        assert function, definition
        return ' '.join(function[1].split())

    preflight = body('bool verify_updated_window_release()')
    words = re.search(r'constexpr uint32_t original\[\] = \{([^}]+)\}', preflight)
    assert words and tuple(int(word, 16) for word in re.findall(r'0x[0-9a-f]+', words[1])) == UNLOCK_WORDS
    assert 'std::memcmp(reinterpret_cast<const void *>(engine + kAndroidWindowUnlock1120), original, sizeof(original))' in preflight
    assert '*reinterpret_cast<const uint32_t *>(engine + kAndroidGameThreadId1120)' in preflight
    assert 'syscall(SYS_gettid)' in preflight
    assert '*reinterpret_cast<const uint8_t *>(engine + kAndroidWindowReady1120)' in preflight
    assert '!game_thread || caller <= 0 || static_cast<unsigned long>(caller) != game_thread || ready != 0' in preflight
    assert preflight.count('return false;') == 2

    release = body('bool release_updated_android_window()')
    invoke = 'reinterpret_cast<Unlock>(engine + kAndroidWindowUnlock1120)()'
    assert 'using Unlock = int (*)();' in release and release.count(invoke) == 1
    assert 'if (result != 0 || *reinterpret_cast<const uint8_t *>(engine + kAndroidWindowReady1120) != 1)' in release
    assert release.index(invoke) < release.index('return false;') < release.index('ANDROID_WINDOW_RELEASED')

    initializer = body('void initialize_null_for_android(Address instance)')
    checkpoints = (
        'const bool updated = peerlink_engine_version() == PEERLINK_ENGINE_1120;',
        'set_slot(reinterpret_cast<Address>(call))',
        'call(instance); bool profile_matches',
        '(!updated || *reinterpret_cast<uint8_t *>(initialized) == 1)',
        'window_ready = profile_matches && (!updated || verify_updated_window_release())',
        'if (window_ready && install_graphics_guards())',
        '*reinterpret_cast<uint8_t *>(null_flag) = 0;',
        'peerlink::install_fallback_cut_clock(engine);',
        'if (updated && !release_updated_android_window())',
        'applied.store(true, std::memory_order_release)',
    )
    positions = [initializer.index(checkpoint) for checkpoint in checkpoints]
    assert positions == sorted(positions)
    failure = initializer[positions[-2]:positions[-1]]
    assert '*reinterpret_cast<uint8_t *>(null_flag) = 1;' in failure
    assert 'failed.store(true, std::memory_order_release); return;' in failure
    assert initializer.count('release_updated_android_window()') == 1
    assert initializer.count('applied.store(true') == 1


def sign_extend(value, bits):
    high_bit = 1 << (bits - 1)
    return (value ^ high_bit) - high_bit


def branch_target(pc, instruction):
    assert instruction & 0x7C000000 == 0x14000000
    return pc + sign_extend(instruction & 0x3FFFFFF, 26) * 4


def adrp_page(pc, instruction):
    assert instruction & 0x9F000000 == 0x90000000
    immediate = ((instruction >> 5) & 0x7FFFF) << 2 | ((instruction >> 29) & 3)
    return (pc & ~4095) + (sign_extend(immediate, 21) << 12)


class Engine:
    def __init__(self, path):
        self.stream = path.open('rb')
        assert file_digest(self.stream, 'sha256').hexdigest() == SHA256
        self.stream.seek(0)
        self.elf = ELFFile(self.stream)
        assert self.elf['e_machine'] == 'EM_AARCH64'
        notes = self.elf.get_section_by_name('.note.gnu.build-id').iter_notes()
        assert any(note['n_desc'] == BUILD_ID for note in notes)
        self.verified_layout()

    def read(self, address, size):
        for segment in self.elf.iter_segments():
            if segment['p_type'] != 'PT_LOAD':
                continue
            begin, end = segment['p_vaddr'], segment['p_vaddr'] + segment['p_filesz']
            if begin <= address and address + size <= end:
                self.stream.seek(segment['p_offset'] + address - begin)
                return self.stream.read(size)
        raise ValueError(f'unmapped engine file address {address:#x}')

    def words(self, address, count):
        return unpack(f'<{count}I', self.read(address, count * 4))

    def verified_layout(self):
        relocations = self.elf.get_section_by_name('.rela.plt')
        table = self.elf.get_section(relocations['sh_link'])
        imports = {
            relocation['r_offset']: table.get_symbol(relocation['r_info_sym']).name
            for relocation in relocations.iter_relocations()
        }
        for veneer, expected in ((GET_TID, 'gettid'), (MUTEX_LOCK, 'pthread_mutex_lock'),
                                 (MUTEX_UNLOCK, 'pthread_mutex_unlock')):
            page, load = self.words(veneer, 2)
            assert load & 0xFFC00000 == 0xF9400000
            got = adrp_page(veneer, page) + ((load >> 10) & 0xFFF) * 8
            assert imports[got] == expected
        assert self.words(ANDROID_UNLOCK, 6) == UNLOCK_WORDS
        assert branch_target(ANDROID_UNLOCK + 20, UNLOCK_WORDS[-1]) == MUTEX_UNLOCK
        assert branch_target(SET_ID, self.words(SET_ID, 1)[0]) == GET_TID
        assert branch_target(LOCK_PREINIT + 8, self.words(LOCK_PREINIT + 8, 1)[0]) == MUTEX_LOCK
        assert branch_target(OUTER_FACTORY_CALL, self.words(OUTER_FACTORY_CALL, 1)[0]) == STOCK_FACTORY
        assert self.words(OUTER_FACTORY_CALL + 4, 1) == (0xF9079EC0,)
        assert self.words(OUTER_INIT_CALL, 1) == (0xD63F0100,)
        for pc in (0x4ABA5C0, 0x4ABA5DC):
            assert branch_target(pc, self.words(pc, 1)[0]) == ANDROID_UNLOCK
        command_table = self.read(0xC11F62, 15)
        term = 0x28C09C0 + 4 * command_table[1]
        assert term == 0x28C0B64
        assert branch_target(term + 20, self.words(term + 20, 1)[0]) == 0x28C1A58


class Fixture:
    def __init__(self, engine):
        self.engine = engine
        self.uc = Uc(UC_ARCH_ARM64, UC_MODE_ARM)
        self.pages = set()
        self.owner = None
        self.unlock_count = 0
        self.unlock_calls = 0
        self.unlock_result = 0
        self.rollback_rhi_ready = None
        self.graphics_attempted = False
        self.graphics_installed = False
        self.null_flag = 1
        self.failed = False
        self.applied = False
        self.running_tid = GAME_TID
        self.blocked = False
        for address, count in ((SET_ID, 4), (LOCK_PREINIT, 3), (ANDROID_UNLOCK, 6), (SUSPEND_LOCK, 4)):
            self.write(address, engine.read(address, count * 4))
        for address in (GET_TID, MUTEX_LOCK, MUTEX_UNLOCK):
            self.write(address, pack('<I', 0xD65F03C0))
        self.write(READY, b'\0')
        self.write(APP_ACTIVE, b'\1')
        self.write(GAME_THREAD_ID, pack('<I', 0))
        self.uc.hook_add(UC_HOOK_CODE, self.libc)
        self.run(SET_ID, SET_ID + 16)
        assert self.word(GAME_THREAD_ID) == GAME_TID
        self.run(LOCK_PREINIT, LOCK_PREINIT + 12)
        assert self.owner == GAME_TID and self.byte(READY) == 0

    def write(self, offset, blob):
        address = BASE + offset
        for page in range(address & ~4095, address + len(blob), 4096):
            if page not in self.pages:
                self.uc.mem_map(page, 4096)
                self.pages.add(page)
        self.uc.mem_write(address, blob)

    def byte(self, offset):
        return self.uc.mem_read(BASE + offset, 1)[0]

    def word(self, offset):
        return unpack('<I', self.uc.mem_read(BASE + offset, 4))[0]

    def run(self, start, end):
        self.uc.emu_start(BASE + start, BASE + end, count=24)
        if not self.blocked:
            assert self.uc.reg_read(reg.UC_ARM64_REG_PC) == BASE + end

    def libc(self, uc, pc, _, __):
        offset = pc - BASE
        if offset == GET_TID:
            uc.reg_write(reg.UC_ARM64_REG_X0, self.running_tid)
        elif offset == MUTEX_LOCK:
            assert uc.reg_read(reg.UC_ARM64_REG_X0) == BASE + WINDOW_MUTEX
            if self.owner is None:
                self.owner = self.running_tid
            else:
                self.blocked = True
                uc.emu_stop()
        elif offset == MUTEX_UNLOCK:
            assert uc.reg_read(reg.UC_ARM64_REG_X0) == BASE + WINDOW_MUTEX
            assert self.byte(READY) == 1
            assert self.owner == self.running_tid
            self.unlock_calls += 1
            uc.reg_write(reg.UC_ARM64_REG_X0, self.unlock_result)
            if self.unlock_result == 0:
                self.owner = None
                self.unlock_count += 1
            if self.rollback_rhi_ready is not None:
                self.write(READY, bytes([self.rollback_rhi_ready]))

    def complete_headless_setup(self, *, original_rhi_ready=True, graphics_guards_ready=True):
        # This mirrors the source-verified ordering. The initial native RHI
        # stage and patch transaction outcomes are controlled fixture inputs.
        code = self.uc.mem_read(BASE + ANDROID_UNLOCK, 24)
        game_thread = self.word(GAME_THREAD_ID)
        if (not original_rhi_ready or code != pack('<6I', *UNLOCK_WORDS) or
                game_thread == 0 or self.running_tid <= 0 or self.running_tid != game_thread or
                self.byte(READY) != 0):
            self.failed = True
            return False
        self.graphics_attempted = True
        if not graphics_guards_ready:
            self.failed = True
            return False
        self.graphics_installed = True
        self.null_flag = 0
        self.uc.reg_write(reg.UC_ARM64_REG_X30, BASE + RETURN)
        self.run(ANDROID_UNLOCK, RETURN)
        if self.uc.reg_read(reg.UC_ARM64_REG_X0) != 0 or self.byte(READY) != 1:
            self.null_flag = 1
            self.failed = True
            return False
        self.applied = True
        return True

    def event_thread_can_suspend(self):
        self.running_tid = EVENT_TID
        self.uc.reg_write(reg.UC_ARM64_REG_X8, BASE + 0x9D12000)
        self.run(SUSPEND_LOCK, SUSPEND_LOCK + 16)
        assert self.byte(APP_ACTIVE) == 0
        return not self.blocked and self.owner == EVENT_TID


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--engine', type=Path, required=True)
    parser.add_argument('--source', type=Path, default=DEFAULT_SOURCE)
    args = parser.parse_args()
    verify_source(args.source)
    engine = Engine(args.engine)
    try:
        baseline = Fixture(engine)
        assert not baseline.event_thread_can_suspend()
        assert baseline.owner == GAME_TID and baseline.unlock_count == 0
        fixed = Fixture(engine)
        assert fixed.complete_headless_setup()
        assert fixed.applied and fixed.graphics_installed and fixed.null_flag == 0 and not fixed.failed
        assert fixed.unlock_count == fixed.unlock_calls == 1 and fixed.byte(READY) == 1
        assert fixed.event_thread_can_suspend()
        assert not fixed.complete_headless_setup(), 'ready state must prevent a repeated release'
        assert fixed.unlock_count == fixed.unlock_calls == 1
        for name in ('code', 'thread', 'thread-zero', 'syscall', 'native-init', 'rollback', 'ready-byte'):
            fail = Fixture(engine)
            if name == 'code':
                fail.write(ANDROID_UNLOCK, pack('<I', 0xD503201F))
            if name in ('thread', 'syscall'):
                fail.running_tid = EVENT_TID if name == 'thread' else -1
            if name == 'thread-zero':
                fail.write(GAME_THREAD_ID, pack('<I', 0))
            if name == 'ready-byte':
                fail.write(READY, b'\2')
            prior = fail.byte(READY)
            assert not fail.complete_headless_setup(original_rhi_ready=name != 'native-init',
                                                    graphics_guards_ready=name != 'rollback')
            assert fail.unlock_count == fail.unlock_calls == 0
            assert fail.byte(READY) == prior and fail.owner == GAME_TID
            assert fail.graphics_attempted == (name == 'rollback')
            assert fail.failed and not fail.graphics_installed and not fail.applied and fail.null_flag == 1

        denied = Fixture(engine)
        denied.unlock_result = 1  # EPERM: native helper writes ready before libc detects the failure.
        assert not denied.complete_headless_setup()
        assert denied.unlock_calls == 1 and denied.unlock_count == 0 and denied.owner == GAME_TID
        assert denied.byte(READY) == 1 and denied.failed and not denied.applied and denied.null_flag == 1
        assert denied.graphics_installed and not denied.complete_headless_setup()
        assert denied.unlock_calls == 1

        inconsistent = Fixture(engine)
        inconsistent.rollback_rhi_ready = 0
        assert not inconsistent.complete_headless_setup()
        assert inconsistent.unlock_calls == inconsistent.unlock_count == 1 and inconsistent.owner is None
        assert inconsistent.failed and not inconsistent.applied and inconsistent.null_flag == 1
    finally:
        engine.stream.close()
    print('Pinned engine, verified production lifecycle gate/order, and matched native words and PLT imports')
    print('Missing factory release reproduces window lock contention in the original suspend code')
    print('One native release sets readiness and allows the event thread to acquire the original lock')
    print('Repeated setup performs no second unlock. Seven pre-release failure cases avoid a native unlock')
    print('Modeled libc unlock error and unexpected post-release readiness both prevent publication')


if __name__ == '__main__':
    main()
