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
        elif name == 'memset':
            vm.mem_write(a,bytes([b&255])*c)
            rv=a
        elif name in ('ReleaseStringUTFChars','criAtomExPlayer_EnumeratePlayers',
                      'criAtomEx_EnumerateVoiceInfos') or 'mutex' in name:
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

class Mixer(Room):
    """Run the backend's real callback with borrowed mock voice details."""
    def __init__(self, library):
        super().__init__(library)
        self.next_voice = self.stub('nextTestVoice')
        self.volume = [.75, 0., 1.]
        self.mode = [0, 0, 0]
        self.elapsed = [2500, 1300, 50]
        self.writes = [0, 0, 0]

    def external(self, vm, addr, size, unused):
        name = self.stubs[addr]
        a,b,c = [vm.reg_read(reg.UC_ARM64_REG_X0+i) for i in range(3)]
        rv = 1
        if name in ('criAtomEx_EnumerateVoiceInfos', 'nextTestVoice'):
            if name == 'criAtomEx_EnumerateVoiceInfos':
                self.callback, self.context = a,b
                self.resume = vm.reg_read(reg.UC_ARM64_REG_LR)
                self.playbacks = iter([0xffffffff, 0, 0, 2, 1])
            playback = next(self.playbacks, None)
            if playback is None:
                vm.reg_write(reg.UC_ARM64_REG_PC, self.resume)
            else:
                detail = ENV+0x7000
                self.put(detail, playback | (0xdddddddd << 32))
                vm.reg_write(reg.UC_ARM64_REG_X0, self.context)
                vm.reg_write(reg.UC_ARM64_REG_X1, detail)
                vm.reg_write(reg.UC_ARM64_REG_LR, self.next_voice)
                vm.reg_write(reg.UC_ARM64_REG_PC, self.callback)
            return
        if name == 'criAtomExPlayback_GetStatus':
            rv = 2
        elif name == 'criAtomExPlayback_GetTime':
            rv = self.elapsed[a]
        elif name == 'criAtomExPlayback_GetAtomPlayer':
            rv = int(self.mode[a] != 2 or self.volume[a] != 0.)
        elif name == 'criAtomExPlayback_GetParameterFloat32':
            assert b == 0
            vm.mem_write(c, struct.pack('<f',self.volume[a]))
        elif name == 'criAtomExPlayback_GetParameterUint32':
            assert b == 32
            vm.mem_write(c, struct.pack('<I',self.mode[a]))
        elif name == 'criAtomExPlayback_SetSilentMode':
            self.mode[a] = b
        elif name == 'criAtomExPlayback_SetVolume':
            self.writes[a] += 1
            self.volume[a] = struct.unpack('<f',struct.pack('<I',vm.reg_read(reg.UC_ARM64_REG_S0)))[0]
        else:
            return super().external(vm,addr,size,unused)
        vm.reg_write(reg.UC_ARM64_REG_X0,rv)

def run(apk,old):
    with ZipFile(apk) as z:
        library=z.read('lib/arm64-v8a/libpeerlinkbackend.so')
    for entry in [NORMAL,LAB]:
        room=Room(library)
        assert room.call(entry)==IMAGE
        if old and entry==NORMAL:
            assert room.lookups==['JNI_OnLoad'] and room.call(CONTROL)==0xffffffff
            print('Reproduced Preview 20 failure in Create room')
            continue
        if not old:
            assert room.call(PREFLIGHT)==0x10409
        count = 15 if old else 14
        assert len(set(room.lookups))==count and len(room.lookups)==count
        assert room.call(CONTROL)==7 and room.threshold==1
        assert room.call(CONTROL,0)==0 and room.threshold==5
        assert room.call(NORMAL)==IMAGE and len(room.lookups)==count
        print(entry, 'passed load, sample, restore, reuse')
    if not old:
        other=Room(library,missing=['criMana_GetDecodeSkipFlag'])
        assert other.call(NORMAL)==IMAGE and other.call(PREFLIGHT)==0x10309
        assert other.call(CONTROL)==2 and other.threshold==5
        fallback=Room(library,missing=['criAtomEx_EnumerateVoiceInfos'])
        assert fallback.call(NORMAL)==IMAGE and fallback.call(PREFLIGHT)==0x40a
        assert fallback.call(CONTROL)==7 and fallback.call(CONTROL,0)==0
        mixer=Mixer(library)
        assert mixer.call(NORMAL)==IMAGE and mixer.call(PREFLIGHT)==0x10409
        assert 'criAtomExPlayer_GetLastPlaybackId' not in mixer.lookups
        initial=mixer.call(CONTROL)
        assert initial == (3<<24 | 2<<8 | 1<<3 | 7)
        assert mixer.mode==[2,2,0] and mixer.volume==[0.,0.,1.]
        mixer.elapsed=[3500,2300,1050]
        assert mixer.call(CONTROL)==(initial | 2<<16)
        assert mixer.call(CONTROL,0)==0 and mixer.threshold==5
        assert mixer.mode==[0,0,0] and mixer.volume==[.75,0.,1.] and mixer.writes==[2,0,0]
        print('ARM64 voice callback, duplicate, short sound, two clock advances and restore passed')
        legacy=Room(library)
        assert legacy.call(JNI+'EngineRuntime_nativeLoad')==IMAGE
        assert legacy.call(NORMAL)==0 and legacy.call(PREFLIGHT)==0xffffffff
        print('Partial media support and unsupported engine passed')

if __name__ == '__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('apk',type=Path)
    parser.add_argument('--expect-old-bug',action='store_true')
    args=parser.parse_args()
    run(args.apk,args.expect_old_bug)
