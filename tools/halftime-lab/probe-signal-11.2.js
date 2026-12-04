'use strict';

// Controlled, non-production experiment for the disposable enginetest pair.
// This deliberately calls one original event sender once, after the natural
// halftime time-up and post events. It is NOT a gameplay fix or an observer.
// This injects an event and does not prove that the game normally sends it
// at this time, or that doing so is safe for an unmodified opponent.
const note = '040000001000000003000000474e5500fc7a6e42483eda80872b784c69f7b5e4';
const checks = [
  [0x6bcb7e8, [0xa9ba7bfd, 0xf9000bfb, 0xa90267fa, 0xa9035ff8]],
  [0x6be1098, [0xa9bf7bfd, 0x910003fd, 0x528d3488, 0x39452c09,
    0x72a00028, 0x5280002a, 0x3828680a]],
  [0x6bd5370, [0xa9ba7bfd, 0xa9016ffc, 0xa90267fa, 0xa9035ff8]],
  [0x6ac768c, [0xd101c3ff, 0xa9047bfd, 0xf9002bf5, 0xa9064ff4]],
  [0x753d240, [0xa9bf7bfd, 0x910003fd, 0x2a1f03e0, 0x943c90fc,
    0x52801f41, 0xaa1f03e2, 0x72a020a1, 0x943c91f7]],
];

function allowProcess(name) {
  return name === 'com.peerlink.app.enginetest' ||
    name === 'com.peerlink.app.enginetest:botengine';
}
function shouldProbe(s) {
  return !s.done && s.postSeen && s.sincePostMs >= 5000 &&
    s.phase === 21 && s.subphase === 6 && s.gate === 0 && s.sameMatch;
}
function processName() {
  // /proc files report a zero length to stat; request bytes explicitly rather
  // than using readText() without a size, which can return an empty string.
  const file = new File('/proc/self/cmdline', 'r');
  try {
    const bytes = new Uint8Array(file.readBytes(256));
    let name = '';
    for (const byte of bytes) { if (byte === 0) break; name += String.fromCharCode(byte); }
    return name;
  } finally { file.close(); }
}
function verify(mod) {
  const bytes = new Uint8Array(mod.base.add(0x308).readByteArray(note.length / 2));
  const actual = Array.from(bytes, b => b.toString(16).padStart(2, '0')).join('');
  if (actual !== note) throw new Error('Unsupported game build ID');
  for (const [offset, words] of checks)
    for (let i = 0; i < words.length; i++)
      if (mod.base.add(offset + 4*i).readU32() !== words[i])
        throw new Error('Unsupported engine instruction at ' + (offset + 4*i).toString(16));
}

let started = false;
function install() {
  if (started) return;
  const mod = Process.findModuleByName('libUE4.so');
  if (!mod) return;
  started = true;
  try {
    const cmdline = processName();
    if (!allowProcess(cmdline)) throw new Error('Only disposable enginetest processes are allowed (name length ' + cmdline.length + ')');
    verify(mod);
    const base = mod.base;
    const signalSender = new NativeFunction(base.add(0x753d240), 'int', []);
    let postAt = 0, done = false, lastState = '', lastReport = 0;
    function match() { return base.add(0xa7eec10).readPointer(); }
    Interceptor.attach(base.add(0x6ac768c), {
      onEnter(args) {
        try {
          const m = match();
          if (m.isNull() || !args[0].equals(m)) return;
          this.m = m; this.before = m.add(0x138).readU8();
          this.requested = args[1].toInt32() & 255;
        } catch (_) {}
      },
      onLeave(_) {
        try {
          if (this.m && (this.before === 21 || this.requested === 21))
            send({kind:'gate-probe-phase', timeMs:Date.now(), before:this.before,
              requested:this.requested, after:this.m.add(0x138).readU8()});
        } catch (_) {}
      }
    });
    Interceptor.attach(base.add(0x6be1098), {
      onEnter(args) {
        try {
          const m = match();
          if (!m.isNull() && args[0].equals(m) && m.add(0x138).readU8() === 21) {
            this.m=m; this.before=m.add(0x169a4).readU8();
          }
        } catch (_) {}
      },
      onLeave(_) {
        try { if (this.m) send({kind:'gate-probe-setter-observed', timeMs:Date.now(),
          before:this.before, after:this.m.add(0x169a4).readU8()}); } catch (_) {}
      }
    });
    Interceptor.attach(base.add(0x6bd5370), {
      onEnter(args) {
        try {
          const m = match();
          if (m.isNull() || !args[0].equals(m) || args[2].isNull() ||
              m.add(0x138).readU8() !== 21) return;
          const event=args[2].readU32();
          const nested=event===0x1060001 ? args[2].add(8).readU32() : 0;
          if (event===0x1050038 && !postAt) {
            postAt=Date.now();
            send({kind:'gate-probe-post-observed',timeMs:postAt});
          }
          if (event===0x10500fa || nested===0x10500fa)
            send({kind:'gate-probe-signal-observed',timeMs:Date.now(),event,nested});
        } catch (_) {}
      }
    });
    // The original phase handler runs on the game's own thread. This injects
    // the chosen event once after the observed post event, in the lab only.
    Interceptor.attach(base.add(0x6bcb7e8), {
      onEnter(args) {
        try {
          const m = match();
          if (m.isNull()) return;
          const now = Date.now();
          const state = {done, postSeen:postAt !== 0, sincePostMs:now-postAt,
            phase:m.add(0x138).readU8(), subphase:m.add(0x139).readU8(),
            gate:m.add(0x169a4).readU8(), sameMatch:args[0].equals(m)};
          if (state.phase === 21 && state.sameMatch) {
            const key = [state.phase,state.subphase,state.gate,state.postSeen,state.done].join(':');
            if (key !== lastState || now-lastReport >= 15000) {
              send({kind:'gate-probe-state', timeMs:now, phase:state.phase,
                subphase:state.subphase, gate:state.gate, postSeen:state.postSeen, done:state.done});
              lastState=key; lastReport=now;
            }
          }
          if (!shouldProbe(state)) return;
          done = true;
          const result = signalSender();
          send({kind:'gate-probe-signal-injected', timeMs:now, sincePostMs:state.sincePostMs,
            before:state.gate, after:m.add(0x169a4).readU8(), result});
        } catch (e) { send({kind:'gate-probe-error', error:String(e)}); }
      }
    });
    send({kind:'gate-probe-ready', timeMs:Date.now(), controlledMutation:true});
  } catch (e) { send({kind:'gate-probe-rejected', error:String(e)}); }
}
if (typeof module !== 'undefined') module.exports = {note, checks, verify, allowProcess, shouldProbe, processName};
if (typeof Process !== 'undefined') { setInterval(install,250); install(); }
