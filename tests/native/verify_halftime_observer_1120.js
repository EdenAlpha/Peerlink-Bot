'use strict';
const assert = require('assert');
const {checks, note, verify} = require('../../tools/halftime-lab/observe-11.2.js');

function image({badNote = false, badInstruction = false} = {}) {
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
assert.doesNotThrow(() => verify(image()));
assert.throws(() => verify(image({badNote: true})), /build ID/);
assert.throws(() => verify(image({badInstruction: true})), /engine code/);
console.log('Observer rejects incorrect build IDs and instruction signatures.');
