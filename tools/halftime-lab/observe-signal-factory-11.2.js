'use strict';
// Read-only observation of the pinned game task that can send 0x10500fa.
// It does not create the task, call its methods, or modify match state.
const note='040000001000000003000000474e5500fc7a6e42483eda80872b784c69f7b5e4';
const checks=[
  [0x753d1c0,[0xa9be7bfd,0xf9000bf3,0x910003fd,0x52800700]],
  [0x34c9020,[0xd101c3ff,0xa9057bfd,0xa9064ff4,0x910143fd]],
  [0x419ac7c,[0xa9be7bfd,0xf9000bf3,0x910003fd,0xf9401028]],
];
function verify(mod) {
  const bytes=new Uint8Array(mod.base.add(0x308).readByteArray(note.length/2));
  if (Array.from(bytes,b=>b.toString(16).padStart(2,'0')).join('')!==note)
    throw new Error('Unsupported game build ID');
  for (const [offset,words] of checks)
    for (let i=0;i<words.length;i++)
      if (mod.base.add(offset+4*i).readU32()!==words[i])
        throw new Error('Unsupported engine instruction at '+(offset+4*i).toString(16));
}
let started=false;
function install() {
  if (started) return;
  const mod=Process.findModuleByName('libUE4.so');
  if (!mod) return;
  started=true;
  try {
    verify(mod);
    const base=mod.base;
    for (const [offset] of checks) {
      Interceptor.attach(base.add(offset),{
        onEnter(_) {
          try {
            const m=base.add(0xa7eec10).readPointer();
            if (m.isNull()) return;
            const phase=m.add(0x138).readU8();
            if (phase<17 || phase>24) return;
            send({kind:'half-signal-factory-call',timeMs:Date.now(),phase,
              subphase:m.add(0x139).readU8(),functionOffset:'0x'+offset.toString(16)});
          } catch (_) {}
        }
      });
    }
    send({kind:'half-signal-factory-ready',timeMs:Date.now()});
  } catch (e) { send({kind:'half-signal-factory-rejected',error:String(e)}); }
}
if (typeof module!=='undefined') module.exports={note,checks,verify};
if (typeof Process!=='undefined') { setInterval(install,250); install(); }
