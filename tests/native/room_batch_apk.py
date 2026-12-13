"""Exercise the packaged bot worker control. Everything outside PeerLink's
ARM64 backend is synthetic. No game files, phone, or connectivity required.
"""
import re
import struct
import sys
from room_media_apk import Room, NORMAL, ENV, IMAGE, JNI, ZipFile, reg, UC_HOOK_CODE

READ, START, RELEASE = [JNI+"LocalBatch_"+call for call in ("read","start","release")]
FAILURE = JNI+"LocalBatch_readFailure"
LIMIT = IMAGE+0xa7edac0
OWNER = IMAGE+0x12000
POOL = IMAGE+0x14000


class Fixture(Room):
    def __init__(self, library):
        super().__init__(library)
        self.walks = 0
        self.ready = True
        self.vm.hook_add(UC_HOOK_CODE, self.headless, begin=self.symbols["peerlink_null_client_rhi_ready"],
                         end=self.symbols["peerlink_null_client_rhi_ready"])
        self.put(ENV+0x1538, self.stub('newString'))
        self.put(ENV+0x15a0, self.stub('newArray'))
        self.put(ENV+0x16a0, self.stub('setArray'))
        self.vm.mem_map(IMAGE+0x6ab8000,0x5000)
        self.vm.mem_map(IMAGE+0xa7ed000,0x1000)
        self.vm.mem_write(IMAGE+0x318,bytes.fromhex('fc7a6e42483eda80872b784c69f7b5e4'))
        self.vm.mem_write(IMAGE+0x6ab85bc,struct.pack('<4I',0xb001e9a8,0x912b0108,0,0xc8dffd14))
        self.vm.mem_write(IMAGE+0x6abc6f4,struct.pack('<I',0x7100045f))
        self.put(LIMIT+8,IMAGE+0x11000)
        self.put(IMAGE+0x11000,OWNER)
        self.put(OWNER,IMAGE+0x9b2a588)
        self.put(OWNER+0x18,8)
        self.put(OWNER+0x48,POOL)
        self.put(POOL,IMAGE+0x11000)
        self.put(POOL+0x10,POOL+0x500)
        self.put(POOL+0x18,POOL+0x580)
        for i in range(8):
            w=POOL+0x800+i*0x100
            self.put(POOL+0x500+16*i,w)
            self.put(w,IMAGE+0x9b2a528)
            self.put(w+0x48,IMAGE+0x11000)
            self.put(w+0x58,POOL)
            self.put(w+0x60,((400+i)<<32)|i)
        self.put(ENV+0x6100,IMAGE)
        self.put(ENV+0x6110,ENV+0x6200)
        self.put(ENV+0x6118,3)
        headers=[(1,4,0,0,0,0x400,0x400,4096),
                 (1,5,0,0x6ab8000,0,0x5000,0x5000,4096),
                 (1,6,0,0xa7ed000,0,0,0x1000,4096)]
        for i,h in enumerate(headers):
            self.vm.mem_write(ENV+0x6200+56*i,struct.pack('<II6Q',*h))

    def headless(self,vm,addr,size,user):
        vm.reg_write(reg.UC_ARM64_REG_X0,int(self.ready))
        vm.reg_write(reg.UC_ARM64_REG_PC,vm.reg_read(reg.UC_ARM64_REG_LR))

    def get(self,p):
        return int.from_bytes(self.vm.mem_read(p,8),'little')

    def external(self,vm,addr,size,user):
        name=self.stubs[addr]
        a,b,c,d,e=[vm.reg_read(reg.UC_ARM64_REG_X0+i) for i in range(5)]
        result=0
        if name=='dl_iterate_phdr':
            self.walks+=1
            vm.reg_write(reg.UC_ARM64_REG_X0,ENV+0x6100)
            vm.reg_write(reg.UC_ARM64_REG_X1,64)
            vm.reg_write(reg.UC_ARM64_REG_X2,b)
            vm.reg_write(reg.UC_ARM64_REG_PC,a)
            return
        if name=='sysconf':
            result=100
        elif name=='newString':
            self.reason=self.text(b)
            result=ENV+0x6700
        elif name=='newArray':
            assert b==5
            result=ENV+0x6600
        elif name=='setArray':
            assert c==0 and d==5
            self.result=struct.unpack('<5Q',vm.mem_read(e,40))
        elif name=='vsnprintf':
            offset=struct.unpack('<i',vm.mem_read(d+24,4))[0]
            arg=self.get(self.get(d+8)+offset)
            txt=(self.text(c)%arg).encode()
            vm.mem_write(a,txt+b'\0')
            result=len(txt)
        elif name=='__open_2':
            result=int(self.text(a).split('/')[-2])
            assert 400<=result<=407
        elif name=='read':
            row=[str(a),'(Thread-%d)'%(a-394),'S']+['0']*32
            row[13]='100'
            row[18]='-20'
            row[21]='3910'
            buf=' '.join(row).encode()
            vm.mem_write(b,buf)
            result=len(buf)
        elif name=='close':
            pass
        elif name=='__memcpy_chk':
            vm.mem_write(a,bytes(vm.mem_read(b,c)))
            result=a
        elif name=='__errno':
            result=ENV+0x6800
        elif name=='strcmp':
            result=int(self.text(a)!=self.text(b))
        elif name in ('strchr','strrchr'):
            s=self.text(a)
            pos=(s.find if name=='strchr' else s.rfind)(chr(b))
            result=0 if pos<0 else a+pos
        elif name=='strtoll':
            s=re.match(r'-?\d+',self.text(a)).group()
            result=int(s)
            self.put(b,a+len(s))
        elif name=='memcmp':
            result=int(vm.mem_read(a,c)!=vm.mem_read(b,c))
        else:
            return super().external(vm,addr,size,user)
        vm.reg_write(reg.UC_ARM64_REG_X0,result)


def run(apk):
    with ZipFile(apk) as z:
        lib=z.read('lib/arm64-v8a/libpeerlinkbackend.so')
    f=Fixture(lib)
    assert f.call(NORMAL)==IMAGE and f.walks==0
    assert not f.call(START,99)
    f.put(OWNER+0x18,0)
    assert not f.call(READ,99) and f.get(LIMIT)==0
    assert f.call(FAILURE) and f.reason=='first_job_pending'
    assert not f.call(START,99)
    f.put(OWNER+0x18,8)
    assert f.call(READ,99) and f.result==(8,8,8,100,800),getattr(f,'result',None)
    assert f.walks==1 and not f.call(START,98) and f.get(LIMIT)==0
    assert f.call(START,99) and f.get(LIMIT)==1 and f.get(OWNER+0x18)==8
    f.put(OWNER+0x18,1)
    assert f.call(READ,99) and f.result==(8,1,8,100,800)
    assert f.call(RELEASE) and f.get(LIMIT)==0 and f.call(RELEASE) and f.walks==1
    for error in ('wrong_build','missing_pool','foreign_setting','wrong_worker','not_headless','changed_layout'):
        f=Fixture(lib)
        assert f.call(NORMAL)==IMAGE
        if error=='wrong_build': f.put(IMAGE+0x318,0)
        if error=='missing_pool': f.put(OWNER+0x48,0)
        if error=='foreign_setting': f.put(LIMIT,4)
        if error=='wrong_worker': f.put(POOL+0x800,0)
        if error=='not_headless': f.ready=False
        if error=='changed_layout': f.put(IMAGE+0x6ab85bc,0)
        pre=f.get(LIMIT)
        assert not f.call(READ,99) and not f.call(START,99) and f.get(LIMIT)==pre,error
        expected={'wrong_build':'image_check','missing_pool':'pool_layout','foreign_setting':'foreign_limit',
                  'wrong_worker':'pool_layout','not_headless':'renderer_pending','changed_layout':'image_check'}
        assert f.call(FAILURE) and f.reason==expected[error],(error,f.reason)
    print('ARM64 packaged entry points passed registration, timing, next-batch limit, restore and six refusals')


if __name__=='__main__':
    run(sys.argv[1])
