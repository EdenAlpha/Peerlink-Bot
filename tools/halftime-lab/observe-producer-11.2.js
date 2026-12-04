'use strict';
// Observe one original 0x10500fa producer in the isolated 11.2 lab. The
// game remains responsible for all state changes and network traffic.
const note = '040000001000000003000000474e5500fc7a6e42483eda80872b784c69f7b5e4';
const checks = [
  [0x6c606dc, [0xa9bc7bfd, 0xa9015ff8, 0xa90257f6, 0xa9034ff4]],
  [0x6c6158c, [0xfc1b0fe8, 0xa9017bfd, 0xa9025ff8, 0xa90357f6]],
  [0x6c61818, [0x52801c09, 0x52800348, 0x72a020a9, 0xaa1303e0,
    0x2a080122, 0xaa1403e1, 0xaa1f03e3, 0x2a1f03e4, 0x97fff5d6]],
  [0x6c5ef90, [0xb40000c1, 0xaa0103e0, 0x2a0203e1, 0xaa0303e2]],
];
let started = false;
function verify(mod) {
  const bytes = new Uint8Array(mod.base.add(0x308).readByteArray(note.length / 2));
  if (Array.from(bytes, b => b.toString(16).padStart(2, '0')).join('') !== note)
    throw new Error('Unsupported game build ID');
  for (const [off, words] of checks)
    for (let i = 0; i < words.length; i++)
      if (mod.base.add(off + 4*i).readU32() !== words[i])
        throw new Error('Unsupported engine code at ' + (off + 4*i).toString(16));
}
function install() {
  if (started) return;
  const mod = Process.findModuleByName('libUE4.so');
  if (!mod) return;
  started = true;
  try {
    verify(mod);
    const base = mod.base, last = new Map(), identities = new Map(), dispatchCounts = new Map();
    function currentMatch() { return base.add(0xa7eec10).readPointer(); }
    function phase() { const m = currentMatch(); return m.isNull() ? -1 : m.add(0x138).readU8(); }
    function objectId(p) {
      const k=p.toString();
      if (!identities.has(k)) identities.set(k, identities.size+1);
      return identities.get(k);
    }
    function report(kind, sample) {
      const now=Date.now(), key=kind+':'+sample.object;
      const normalized=JSON.stringify(sample), old=last.get(key);
      if (!old || old.sample!==normalized || now-old.timeMs>=15000) {
        send({kind, timeMs:now, ...sample});
        last.set(key,{sample:normalized,timeMs:now});
      }
    }
    Interceptor.attach(base.add(0x6c606dc), {
      onEnter(args) {
        try {
          const p=phase(), selector=args[1].toInt32();
          if (p<17 || p>24 || selector<0 || selector>108 || args[0].isNull() ||
              (p!==21 && selector!==7)) return;
          const object=objectId(args[0]), key=object+':'+p+':'+selector;
          const n=(dispatchCounts.get(key)||0)+1; dispatchCounts.set(key,n);
          if (n<=3 || n%300===0)
            send({kind:'half-producer-dispatch', timeMs:Date.now(), phase:p, object, selector,
              mode:args[2].toInt32() & 1, destinationPresent:!args[3].isNull(), occurrence:n});
        } catch (_) {}
      }
    });
    Interceptor.attach(base.add(0x6c6158c), {
      onEnter(args) {
        try {
          const p=phase();
          if (p<17 || p>24 || args[0].isNull()) return;
          this.object=args[0]; this.phase=p; this.id=objectId(args[0]);
          this.mode=args[1].toInt32() & 1;
          this.destinationPresent=!args[2].isNull();
          this.before=args[0].add(0x86).readU8();
        } catch (_) {}
      },
      onLeave(result) {
        try {
          if (!this.object) return;
          report('half-producer', {phase:this.phase, object:this.id, mode:this.mode,
            before:this.before, after:this.object.add(0x86).readU8(),
            flag:this.object.add(4).readU8(), flag1fae:this.object.add(0x1fae).readU8(),
            destinationPresent:this.destinationPresent, result:result.toInt32() & 1});
        } catch (_) {}
      }
    });
    Interceptor.attach(base.add(0x6c5ef90), {
      onEnter(args) {
        try {
          const p=phase(), event=args[2].toUInt32();
          if (p<17 || p>24 || event!==0x10500fa) return;
          const inside=this.returnAddress.compare(base)>=0 && this.returnAddress.compare(base.add(mod.size))<0;
          send({kind:'half-producer-send', timeMs:Date.now(), phase:p,
            caller:inside?this.returnAddress.sub(base).toString():'outside-engine',
            destinationPresent:!args[1].isNull()});
        } catch (_) {}
      }
    });
    send({kind:'producer-observer-ready', timeMs:Date.now()});
  } catch (e) { send({kind:'producer-observer-rejected', error:String(e)}); }
}
if (typeof module !== 'undefined') module.exports = {note, checks, verify};
if (typeof Process !== 'undefined') { setInterval(install,250); install(); }
