'use strict';
// A second passive observer for original subphase setter calls. It does not
// change the match, inject an input, or invoke any game function.
const note = '040000001000000003000000474e5500fc7a6e42483eda80872b784c69f7b5e4';
const checks = [
  [0x6ac7500, [0xd101c3ff, 0xa9047bfd, 0xf9002bf5, 0xa9064ff4]],
  [0x6ac756c, [0x12001e80, 0x3904e674]],
];
let started = false;
function verify(mod) {
  const bytes = new Uint8Array(mod.base.add(0x308).readByteArray(note.length / 2));
  if (Array.from(bytes, b => b.toString(16).padStart(2, '0')).join('') !== note)
    throw new Error('Unsupported game build ID');
  for (const [off, words] of checks)
    for (let i = 0; i < words.length; i++)
      if (mod.base.add(off + 4 * i).readU32() !== words[i])
        throw new Error('Unsupported engine code at ' + (off + 4 * i).toString(16));
}
function install() {
  if (started) return;
  const mod = Process.findModuleByName('libUE4.so');
  if (!mod) return;
  started = true;
  try {
    verify(mod);
    const base = mod.base, counts = new Map();
    Interceptor.attach(base.add(0x6ac7500), {
      onEnter(args) {
        try {
          const match = base.add(0xa7eec10).readPointer();
          if (match.isNull() || !args[0].equals(match)) return;
          const phase = match.add(0x138).readU8();
          if (phase < 21 || phase > 24) return;
          this.match = match; this.phase = phase;
          this.before = match.add(0x139).readU8();
          this.requested = args[1].toInt32() & 255;
          this.caller = this.returnAddress.compare(base) >= 0 &&
            this.returnAddress.compare(base.add(mod.size)) < 0
            ? this.returnAddress.sub(base).toString() : 'outside-engine';
        } catch (_) {}
      },
      onLeave(_) {
        try {
          if (!this.match) return;
          const after = this.match.add(0x139).readU8();
          const key = [this.phase, this.before, this.requested, after, this.caller].join(':');
          const n = (counts.get(key) || 0) + 1; counts.set(key, n);
          if (this.before !== after || n <= 4 || n % 300 === 0)
            send({kind: 'half-subphase', timeMs: Date.now(), phase: this.phase,
              before: this.before, requested: this.requested, after, caller: this.caller, occurrence: n});
        } catch (_) {}
      }
    });
    send({kind: 'subphase-observer-ready', timeMs: Date.now()});
  } catch (e) { send({kind: 'subphase-observer-rejected', error: String(e)}); }
}
if (typeof module !== 'undefined') module.exports = {note, checks, verify};
if (typeof Process !== 'undefined') { setInterval(install, 250); install(); }
