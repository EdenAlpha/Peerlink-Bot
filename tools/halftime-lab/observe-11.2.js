'use strict';

// Passive observations for the pinned 11.2 lab only. It never writes game
// state or injects input. Offsets refer to the exact verified build ID below.
const checks = [
  [0x6bcb7e8, [0xa9ba7bfd, 0xf9000bfb, 0xa90267fa, 0xa9035ff8]],
  [0x6ac760c, [0x3944e400, 0xd65f03c0]],
  [0x6bcbb28, [0x91405a68, 0xf9400300, 0x91269114, 0xb40000c0]],
  [0x6bcbb4c, [0x39400288, 0x340021c8]],
  [0x6be1098, [0xa9bf7bfd, 0x910003fd, 0x528d3488, 0x39452c09,
    0x72a00028, 0x5280002a, 0x3828680a]],
  [0x753d240, [0xa9bf7bfd, 0x910003fd, 0x2a1f03e0, 0x943c90fc,
    0x52801f41, 0xaa1f03e2, 0x72a020a1, 0x943c91f7]],
  [0x6ac768c, [0xd101c3ff, 0xa9047bfd, 0xf9002bf5, 0xa9064ff4]],
  [0x6bd5370, [0xa9ba7bfd, 0xa9016ffc, 0xa90267fa, 0xa9035ff8]],
  [0x6bd0650, [0x91002000, 0xd65f03c0]],
  [0x6a49dd4, [0xa9bd7bfd, 0xf9000bf5, 0xa9024ff4, 0x910003fd]],
  [0x6b98970, [0xb9426008, 0x7100111f, 0x1a9f17e0, 0xd65f03c0]],
  [0x6a2b144, [0xb001ee08, 0xb9469108, 0x121f7908, 0x7100091f]],
];
const note = '040000001000000003000000474e5500fc7a6e42483eda80872b784c69f7b5e4';
let started = false;

function verify(module) {
  const bytes = new Uint8Array(module.base.add(0x308).readByteArray(note.length / 2));
  const hex = Array.from(bytes, b => b.toString(16).padStart(2, '0')).join('');
  if (hex !== note) throw new Error('Unsupported game build ID');
  for (const [offset, words] of checks) {
    for (let i = 0; i < words.length; i++) {
      if (module.base.add(offset + 4 * i).readU32() !== words[i])
        throw new Error('Unsupported engine code at ' + (offset + 4 * i).toString(16));
    }
  }
}

function install() {
  if (started) return;
  const mod = Process.findModuleByName('libUE4.so');
  if (!mod) return;
  started = true;
  try {
    verify(mod);
    const base = mod.base;
    const counts = new Map();
    let previous = '', heartbeat = 0;
    function match() { return base.add(0xa7eec10).readPointer(); }
    function inspect(m) {
      return {
        phase: m.add(0x138).readU8(), subphase: m.add(0x139).readU8(),
        mode: m.add(0x13c).readU8(), flag14e: m.add(0x14e).readU8(),
        flag159: m.add(0x159).readU8(),
        flag15a: m.add(0x15a).readU8(), flag2d2: m.add(0x2d2).readU8(),
        flag2d9: m.add(0x2d9).readU8(), gate: m.add(0x169a4).readU8(),
        counter: m.add(0x2d4).readU32(), actorPresent: !m.add(0x189f0).readPointer().isNull()
      };
    }
    function report(m, source) {
      const state = inspect(m);
      if (state.phase !== 21) return;
      const key = JSON.stringify([state.subphase, state.mode, state.flag14e, state.flag159, state.flag15a,
        state.flag2d2, state.flag2d9, state.gate, state.actorPresent]);
      const now = Date.now();
      if (key !== previous || now - heartbeat >= 15000) {
        send({kind: 'half-step', source, timeMs: now, ...state});
        previous = key;
        heartbeat = now;
      }
    }
    Interceptor.attach(base.add(0x6bcb7e8), {
      onEnter(args) {
        try {
          const m = match();
          if (!m.isNull() && args[0].equals(m) && m.add(0x138).readU8() === 21) {
            this.match = m;
            report(m, 'enter');
          }
        } catch (_) {}
      },
      onLeave(_) {
        try { if (this.match) report(this.match, 'leave'); } catch (_) {}
      }
    });
    Interceptor.attach(base.add(0x6ac768c), {
      onEnter(args) {
        try {
          const m = match();
          if (m.isNull() || !args[0].equals(m)) return;
          this.match = m;
          this.before = m.add(0x138).readU8();
          this.requested = args[1].toInt32() & 255;
        } catch (_) {}
      },
      onLeave(_) {
        try {
          if (!this.match || (this.before !== 21 && this.requested !== 21)) return;
          send({kind: 'half-phase', timeMs: Date.now(), before: this.before,
            requested: this.requested, after: this.match.add(0x138).readU8()});
        } catch (_) {}
      }
    });
    Interceptor.attach(base.add(0x6be1098), {
      onEnter(args) {
        try {
          const m = match();
          if (m.isNull() || !args[0].equals(m) || m.add(0x138).readU8() !== 21) return;
          this.match = m;
          this.before = m.add(0x169a4).readU8();
        } catch (_) {}
      },
      onLeave(_) {
        try {
          if (!this.match) return;
          send({kind: 'half-gate-update', timeMs: Date.now(), before: this.before,
            after: this.match.add(0x169a4).readU8(), subphase: this.match.add(0x139).readU8()});
        } catch (_) {}
      }
    });
    // This is one original sender of 0x10500fa, not necessarily the only
    // one, and its invocation is not itself proof of successful delivery.
    Interceptor.attach(base.add(0x753d240), {
      onEnter(_) {
        try {
          const m = match();
          if (m.isNull()) return;
          const phase = m.add(0x138).readU8();
          if (phase >= 17 && phase <= 23)
            send({kind: 'half-signal-sender', timeMs: Date.now(), phase,
              subphase: m.add(0x139).readU8()});
        } catch (_) {}
      }
    });
    Interceptor.attach(base.add(0x6bd5370), {
      onEnter(args) {
        try {
          const m = match();
          if (m.isNull() || !args[0].equals(m) || args[2].isNull() ||
              m.add(0x138).readU8() !== 21) return;
          const event = args[2].readU32();
          const nested = event === 0x1060001 ? args[2].add(8).readU32() : null;
          if ((event < 0x1050000 || event > 0x10501ff) &&
              !(event === 0x1060001 && nested >= 0x1050000 && nested <= 0x10501ff)) return;
          const key = event + ':' + nested;
          const n = (counts.get(key) || 0) + 1;
          counts.set(key, n);
          if (n <= 4 || n % 300 === 0)
            send({kind: 'half-event', timeMs: Date.now(), event, nested,
              occurrence: n, subphase: m.add(0x139).readU8()});
        } catch (_) {}
      }
    });
    // The gate is only one of several checks. Attach these additional
    // observers only during halftime, and keep only the original calls
    // from the pinned halftime handler to limit work and avoid attribution
    // to unrelated callers. Never call these helpers from the observer.
    let checksArmed = false;
    const checkLast = new Map();
    function armBreakChecks() {
      if (checksArmed) return;
      try {
        const m = match();
        if (m.isNull() || m.add(0x138).readU8() !== 21) return;
        checksArmed = true;
        const cases = [
          [0x6b98970, [0x6bcb97c]],
          [0x6a49dd4, [0x6bcb998, 0x6bcbb6c]],
          [0x6a2b144, [0x6bcbda8]],
        ];
        for (const [offset, callers] of cases) {
          Interceptor.attach(base.add(offset), {
            onEnter(_) {
              try {
                if (this.returnAddress.compare(base) < 0 ||
                    this.returnAddress.compare(base.add(mod.size)) >= 0) return;
                const c = this.returnAddress.sub(base).toUInt32();
                if (callers.includes(c)) this.halfCaller = c;
              } catch (_) {}
            },
            onLeave(result) {
              try {
                if (this.halfCaller === undefined) return;
                const m = match();
                if (m.isNull() || m.add(0x138).readU8() !== 21) return;
                const value = result.toInt32() & 1;
                const now = Date.now(), prior = checkLast.get(this.halfCaller);
                if (!prior || prior.value !== value || now - prior.timeMs >= 15000) {
                  send({kind: 'half-check', timeMs: now, caller: this.halfCaller,
                    result: value, subphase: m.add(0x139).readU8()});
                  checkLast.set(this.halfCaller, {value, timeMs: now});
                }
              } catch (_) {}
            }
          });
        }
        send({kind: 'half-checks-armed', timeMs: Date.now()});
      } catch (e) { send({kind: 'half-checks-error', error: String(e)}); }
    }
    setInterval(armBreakChecks, 250);
    send({kind: 'observer-ready', timeMs: Date.now()});
  } catch (e) {
    send({kind: 'observer-rejected', error: String(e)});
  }
}
if (typeof module !== 'undefined') module.exports = {checks, note, verify};
if (typeof Process !== 'undefined') {
  setInterval(install, 250);
  install();
}
