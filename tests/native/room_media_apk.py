"""Verify PeerLink's ARM64 room entry point, independent of Android instrumentation.

Run with Python, unicorn 2 and pyelftools. Only our own packaged backend runs.
The Android loader, JNI environment and media library are test doubles.
Pass a signed APK, optionally with --expect-old-bug for the Preview 20 control.
"""
import argparse
import io
from pathlib import Path
import struct
from zipfile import ZipFile

from elftools.elf.elffile import ELFFile
from unicorn import Uc, UC_ARCH_ARM64, UC_MODE_ARM, UC_HOOK_CODE
import unicorn.arm64_const as reg

JNI = 'Java_com_peerlink_app_bot_'
NORMAL = JNI + 'EngineRuntime_nativeLoadUpdatedLab'
LAB = JNI + 'UpdatedEngineStartupPhoneTest_labLoad'
CONTROL = JNI + 'EngineRuntime_nativeBotMedia'
PREFLIGHT = CONTROL + 'Bindings'
BASE, STUB, STOP, ENV, IMAGE = 0x100000, 0x300000, 0x310000, 0x400000, 0x500000

class Room:
    def __init__(self, library, missing=()):
        self.vm = vm = Uc(UC_ARCH_ARM64, UC_MODE_ARM)
        vm.mem_map(BASE, 0x500000)
        self.stubs = {}
        self.missing = missing
        self.lookups = []
        self.threshold = 5.0
        elf = ELFFile(io.BytesIO(library))
        for seg in elf.iter_segments():
            if seg.header.p_type == 'PT_LOAD':
                vm.mem_write(BASE+seg.header.p_vaddr, seg.data())
        table = elf.get_section_by_name('.dynsym')
        self.symbols = {s.name: BASE+s.entry.st_value for s in table.iter_symbols() if s.entry.st_value}
        for sect in ('.rela.dyn','.rela.plt'):
            for r in elf.get_section_by_name(sect).iter_relocations():
                if r.entry.r_info_type == 1027:
                    addr = BASE+r.entry.r_addend
                else:
                    assert r.entry.r_info_type in (1025,1026)
                    name = table.get_symbol(r.entry.r_info_sym).name
                    addr = self.symbols.get(name) or self.stub(name)
                self.put(BASE+r.entry.r_offset,addr)
        vm.reg_write(reg.UC_ARM64_REG_SP, ENV+0xf0000)
        vm.reg_write(reg.UC_ARM64_REG_TPIDR_EL0, ENV+0x5000)
        self.put(ENV, ENV+0x1000)
        self.put(ENV+0x1548,self.stub('GetStringUTFChars'))
        self.put(ENV+0x1550,self.stub('ReleaseStringUTFChars'))
        vm.mem_write(ENV+0x3000,b'bot.so\0')
        vm.hook_add(UC_HOOK_CODE,self.external,begin=STUB,end=STOP-1)

    def put(self, p, x):
        self.vm.mem_write(p,struct.pack('<Q',x))
    def stub(self,name):
        addr=STUB+len(self.stubs)*4
        self.stubs[addr]=name
        self.vm.mem_write(addr,bytes.fromhex('c0035fd6'))  # arm64 return
        return addr
    def text(self,p):
        return self.vm.mem_read(p,128).split(b'\0')[0].decode()
    def external(self,vm,addr,size,unused):
        name=self.stubs[addr]
        a,b,c=[vm.reg_read(reg.UC_ARM64_REG_X0+i) for i in range(3)]
        rv=0
        if name == 'GetStringUTFChars':
            rv=ENV+0x3000
        elif name == 'strlen':
            rv=len(self.text(a))
        elif name == 'memmove' or name == 'memcpy':
            vm.mem_write(a,bytes(vm.mem_read(b,c)))
            rv=a
        elif 'rfindEcm' in name:
            rv=(1<<64)-1  # test file has no directory
        elif name == 'dlopen':
            assert self.text(a)=='bot.so'
            rv=IMAGE+32
        elif name == 'dlsym':
            assert a == IMAGE+32
            key=self.text(b)
            self.lookups.append(key)
            rv=0 if key in self.missing else self.stub(key)
        elif name == 'dladdr':
            self.put(b+8,IMAGE)
            rv=1
        elif name in ('criMana_IsInitialized','criAtomEx_IsInitialized','criMana_GetDecodeSkipFlag','mallopt'):
            rv=1
        elif name == 'criMana_GetDecodeSkipThresholdFactor':
            vm.reg_write(reg.UC_ARM64_REG_S0,struct.unpack('<I',struct.pack('<f',self.threshold))[0])
        elif name == 'criMana_SetDecodeSkipThresholdFactor':
            self.threshold=struct.unpack('<f',struct.pack('<I',vm.reg_read(reg.UC_ARM64_REG_S0)))[0]
        elif name in ('ReleaseStringUTFChars','criAtomExPlayer_EnumeratePlayers') or 'mutex' in name:
            pass
        else:
            raise AssertionError(name)
        vm.reg_write(reg.UC_ARM64_REG_X0,rv)
    def call(self,name,argument=1):
        vm=self.vm
        vm.reg_write(reg.UC_ARM64_REG_X0,ENV)
        vm.reg_write(reg.UC_ARM64_REG_X1,ENV+0x2000)
        vm.reg_write(reg.UC_ARM64_REG_X2,argument)
        vm.reg_write(reg.UC_ARM64_REG_LR,STOP)
        vm.emu_start(self.symbols[name],STOP,count=200000)
        assert vm.reg_read(reg.UC_ARM64_REG_PC)==STOP
        return vm.reg_read(reg.UC_ARM64_REG_W0)

def run(apk,old,preview38=False):
    with ZipFile(apk) as z:
        library=z.read('lib/arm64-v8a/libpeerlinkbackend.so')
    # Inspect the actual ARM64 binary as well as both loader paths. A stale
    # native library must fail even when the UI no longer exposes the option.
    pause = {'criMana_GetAllPauseFlag', 'criMana_SetAllPauseFlag'}
    if not old:
        for name in pause:
            assert (name.encode() in library) == preview38, name
    for entry in [NORMAL,LAB]:
        room=Room(library)
        assert room.call(entry)==IMAGE
        if old and entry==NORMAL:
            assert room.lookups==['JNI_OnLoad'] and room.call(CONTROL)==0xffffffff
            print('Reproduced Preview 20 failure in Create room')
            continue
        if not old:
            assert room.call(PREFLIGHT)==0x40a
        count = 17 if preview38 else 15
        assert len(set(room.lookups)) == count and len(room.lookups) == count
        if not old:
            assert pause.intersection(room.lookups) == (pause if preview38 else set())
            if not preview38:
                # Enter play, leave for a goal, restart, reach halftime and
                # re-enter. No movie API call is allowed on a pitch change.
                for active in (0,1,1,0,1,0,0,1,0):
                    room.call(JNI+'EngineRuntime_nativeSetHiddenPitchPlay',active)
                assert len(room.lookups)==count and room.threshold==5
        assert room.call(CONTROL)==7 and room.threshold==1
        assert room.call(CONTROL,0)==0 and room.threshold==5
        assert room.call(NORMAL)==IMAGE and len(room.lookups)==count
        print(entry, f'passed load, {count-1} bindings, sample, restore, reuse')
    if not old:
        other=Room(library,missing=['criMana_GetDecodeSkipFlag'])
        assert other.call(NORMAL)==IMAGE and other.call(PREFLIGHT)==0x30a
        assert other.call(CONTROL)==2 and other.threshold==5
        legacy=Room(library)
        assert legacy.call(JNI+'EngineRuntime_nativeLoad')==IMAGE
        assert legacy.call(NORMAL)==0 and legacy.call(PREFLIGHT)==0xffffffff
        print('Partial media support and unsupported engine passed')

if __name__ == '__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('apk',type=Path)
    control = parser.add_mutually_exclusive_group()
    control.add_argument('--expect-old-bug',action='store_true')
    control.add_argument('--expect-preview38',action='store_true')
    args=parser.parse_args()
    run(args.apk,args.expect_old_bug,args.expect_preview38)
