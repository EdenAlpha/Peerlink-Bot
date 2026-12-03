'use strict';

const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const { createObservation, imageChecks, verifyImage } = require('./gate_observer.js');

const sha256 = value => crypto.createHash('sha256').update(Buffer.from(value)).digest('hex');
const older = Buffer.from('synthetic-older');
const newer = Buffer.from('synthetic-newer');
const references = {
    '6.1.1': { bytes: older.length, sha256: sha256(older) },
    '6.2.0': { bytes: newer.length, sha256: sha256(newer) },
};

function reader(value) {
    const bytes = Buffer.concat([Buffer.from(value), Buffer.from([0])]);
    return offset => bytes.readUInt8(offset);
}

const sample = createObservation(references, sha256);
assert.equal(sample.version(1, 'frame-a', reader('6.2.0')), null);
sample.keyword(1, 'frame-a', reader(newer));
assert.equal(sample.version(2, 'frame-a', reader('6.2.0')), null);
assert.equal(sample.version(1, 'frame-b', reader('6.2.0')), null);
assert.deepEqual(sample.version(1, 'frame-a', reader('6.2.0')),
    { client_version: '6.2.0', legacy_keyword_equal: true });
sample.keyword(1, 'frame-a', reader(older));
assert.equal(sample.version(1, 'frame-a', reader('6.1.1')), null);

for (const value of [older, Buffer.from('short'), Buffer.alloc(40, 0x66)]) {
    const invalid = createObservation(references, sha256);
    invalid.keyword(1, 'frame-a', reader(value));
    assert.deepEqual(invalid.version(1, 'frame-a', reader('6.2.0')),
        { client_version: '6.2.0', legacy_keyword_equal: false });
}
for (const version of ['profile', '6.2.0-extra', '111.222.3333']) {
    const invalid = createObservation(references, sha256);
    invalid.keyword(1, 'frame-a', reader(newer));
    assert.equal(invalid.version(1, 'frame-a', reader(version)), null);
    assert.equal(invalid.version(1, 'frame-a', reader('6.2.0')), null);
}
for (const version of ['6.3.0', '06.2.0']) {
    const unknown = createObservation(references, sha256);
    unknown.keyword(1, 'frame-a', reader(newer));
    assert.deepEqual(unknown.version(1, 'frame-a', reader(version)),
        { client_version: version, legacy_keyword_equal: null });
}
const versionOnly = createObservation({}, () => assert.fail());
versionOnly.keyword(1, 'frame-a', () => assert.fail());
assert.deepEqual(versionOnly.version(1, 'frame-a', reader('6.2.0')),
    { client_version: '6.2.0', legacy_keyword_equal: null });
assert.throws(() => createObservation({ '6.2.0': { bytes: 2, sha256: 'bad', raw: 'x' } }, sha256));
assert.throws(() => createObservation({ '6.3.0': references['6.2.0'] }, sha256));

const descriptor = fs.openSync(process.argv[2], 'r');
try {
    function fromFile(address, count) {
        const output = Buffer.alloc(count);
        // On the pinned ELF, the GNU note has matching VA/file offset and
        // the executable PT_LOAD has VA minus file offset equal to 0x4000.
        const offset = address === 0x308 ? address : address - 0x4000;
        if (fs.readSync(descriptor, output, 0, count, offset) !== count) throw new Error();
        return output;
    }
    assert.equal(verifyImage(fromFile), true);
    for (const [changed] of imageChecks) {
        assert.equal(verifyImage((address, count) => {
            const bytes = fromFile(address, count);
            if (address === changed) bytes[bytes.length - 1] ^= 1;
            return bytes;
        }), false);
    }
} finally {
    fs.closeSync(descriptor);
}
