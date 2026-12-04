'use strict';
const assert = require('assert');
const observers = [require('../../tools/halftime-lab/observe-11.2.js'),
  require('../../tools/halftime-lab/observe-subphase-11.2.js'),
  require('../../tools/halftime-lab/observe-producer-11.2.js'),
  require('../../tools/halftime-lab/observe-signal-factory-11.2.js'),
  require('../../tools/halftime-lab/probe-gate-11.2.js'),
  require('../../tools/halftime-lab/probe-signal-11.2.js')];

function image({checks, note}, {badNote = false, badInstruction = false} = {}) {
  const words = new Map();
  for (const [offset, values] of checks)
    values.forEach((value, i) => words.set(offset + 4 * i, value));
  if (badInstruction) words.set(checks[0][0], 0);
  const bytes = Uint8Array.from(Buffer.from(note, 'hex'));
  if (badNote) bytes[0] ^= 1;
  return {base: {add(offset) { return {
    readU32() { assert(words.has(offset)); return words.get(offset); },
    readByteArray(length) { assert.strictEqual(offset, 0x308); assert.strictEqual(length, bytes.length); return bytes.buffer; }
  }; }}};
}
for (const observer of observers) {
  assert.doesNotThrow(() => observer.verify(image(observer)));
  assert.throws(() => observer.verify(image(observer, {badNote: true})), /build ID/);
  assert.throws(() => observer.verify(image(observer, {badInstruction: true})), /engine (code|instruction)/);
}
for (const {allowProcess, shouldProbe, processName} of observers.slice(4)) {
assert(allowProcess('com.peerlink.app.enginetest'));
assert(allowProcess('com.peerlink.app.enginetest:botengine'));
for (const name of ['com.peerlink.app', 'jp.konami.pesam', 'com.peerlink.app.enginetest.evil'])
  assert(!allowProcess(name));
const priorFile = global.File;
let closed = false;
global.File = class {
  constructor(path, mode) { assert.strictEqual(path, '/proc/self/cmdline'); assert.strictEqual(mode, 'r'); }
  readBytes(length) {
    assert.strictEqual(length, 256);
    return Uint8Array.from(Buffer.from('com.peerlink.app.enginetest\0ignored', 'ascii')).buffer;
  }
  close() { closed = true; }
};
try { assert.strictEqual(processName(), 'com.peerlink.app.enginetest'); assert(closed); }
finally { global.File = priorFile; }
const ready = {done:false, postSeen:true, sincePostMs:5000, phase:21, subphase:6, gate:0, sameMatch:true};
assert(shouldProbe(ready));
for (const change of [{done:true}, {postSeen:false}, {sincePostMs:4999}, {phase:17},
  {subphase:5}, {gate:1}, {sameMatch:false}]) assert(!shouldProbe({...ready, ...change}));
}
console.log('Observers and the lab-only gate probe reject unsupported builds; probe guards passed.');
