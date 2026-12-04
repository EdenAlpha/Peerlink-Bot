'use strict';
const assert = require('assert');
const observers = [require('../../tools/halftime-lab/observe-11.2.js'),
  require('../../tools/halftime-lab/observe-subphase-11.2.js'),
  require('../../tools/halftime-lab/observe-producer-11.2.js')];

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
  assert.throws(() => observer.verify(image(observer, {badInstruction: true})), /engine code/);
}
console.log('Observers reject incorrect build IDs and instruction signatures.');
