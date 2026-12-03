'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');

const script = fs.readFileSync(path.join(__dirname, 'stock-squad-shape-1120.js'), 'utf8');
const binary = process.argv[2];
if (!binary) throw new Error('Pass the locally supplied eFootball 11.2.0 ARM64 libUE4.so path');
const file = fs.openSync(binary, 'r');
const note = Buffer.alloc(32);
const prologue = Buffer.alloc(32);
assert.equal(fs.readSync(file, note, 0, note.length, 0x308), note.length);
assert.equal(fs.readSync(file, prologue, 0, prologue.length, 0x78ce54c - 0x4000), prologue.length);
fs.closeSync(file);

const command = 0x10000;
const selected = 0x12000;
const roster = 0x13000;
const parameters = 0x17000;
const statusBuffer = 0x1f000;

function lab(options = {}) {
    const stockNote = Buffer.from(note);
    const stockPrologue = Buffer.from(prologue);
    if (options.wrongBuild) stockNote[16] ^= 1;
    if (options.wrongCode) stockPrologue[0] ^= 1;
    const memory = Buffer.alloc(0x10000);
    const segments = [[0x308, stockNote], [0x78ce54c, stockPrologue], [0x10000, memory]];
    const events = [];
    let hook;

    class Address {
        constructor(value) { this.value = value; }
        add(offset) { return new Address(this.value + offset); }
        sub(other) { return new Address(this.value - other.value); }
        isNull() { return this.value === 0; }
        compare(other) { return Math.sign(this.value - other.value); }
        toUInt32() { return this.value >>> 0; }
        data(length) {
            const entry = segments.find(([start, data]) => this.value >= start && this.value + length <= start + data.length);
            if (!entry) throw new Error('sensitive test sentinel: 0xABCDEF');
            const [start, data] = entry;
            return data.subarray(this.value - start, this.value - start + length);
        }
        readByteArray(length) { return Uint8Array.from(this.data(length)).buffer; }
        readU8() { return this.data(1).readUInt8(); }
        readU32() { return this.data(4).readUInt32LE(); }
        readU64() {
            const value = this.data(8).readBigUInt64LE();
            return { toString: radix => value.toString(radix), toNumber: () => Number(value) };
        }
        readPointer() { return new Address(this.readU64().toNumber()); }
    }

    function write32(address, value) { memory.writeUInt32LE(value, address - command); }
    function write64(address, value) { memory.writeBigUInt64LE(BigInt(value), address - command); }
    function vector(at, begin, end) { write64(at, begin); write64(at + 8, end); }
    function status(value, long = false) {
        const bytes = Buffer.from(value);
        if (long) {
            memory[0x208] = 1;
            write64(command + 0x210, bytes.length);
            write64(command + 0x218, statusBuffer);
            bytes.copy(memory, statusBuffer - command);
        } else {
            memory[0x208] = bytes.length * 2;
            bytes.copy(memory, 0x209);
        }
    }

    vector(command + 0x9c8, selected, selected + 11 * 0x18);
    vector(command + 0xa90, roster, roster + 12 * 0x148);
    const id = index => 0x76543210 + index;
    const serial = index => 0x102030405060708n + BigInt(index);
    for (let index = 0; index < 12; index++) {
        if (index < 11) {
            write64(selected + index * 0x18, id(index));
            write64(selected + index * 0x18 + 8, serial(index));
        }
        write64(roster + index * 0x148, id(index));
        write64(roster + index * 0x148 + 8, serial(index));
        const bank = parameters + index * 600;
        vector(roster + index * 0x148 + 0x98, bank, bank + (index < 11 ? 149 : 147) * 4);
        write32(bank + 144 * 4, 1);
        write32(bank + 148 * 4, 1023);
    }
    status('NOERR');
    vm.runInNewContext(script, {
        Process: {
            arch: options.arch || 'arm64',
            attachModuleObserver(callbacks) {
                callbacks.onAdded({name: 'libOther.so', base: new Address(0), size: 0xa800000});
                callbacks.onAdded({name: 'libUE4.so', base: new Address(0), size: 0xa800000});
            },
        },
        Interceptor: {
            attach(address, callbacks) {
                assert.equal(address.value, 0x78ce54c);
                hook = callbacks;
            },
        },
        send(value) { events.push(JSON.parse(JSON.stringify(value))); },
    });
    function event(code = 1) {
        assert.ok(hook);
        const context = {};
        hook.onEnter.call(context, [new Address(command)]);
        hook.onLeave.call(context, { toInt32: () => code });
        return events.at(-1);
    }
    return { events, hook, write32, write64, vector, status, event };
}

for (const options of [{wrongBuild: true}, {wrongCode: true}, {arch: 'x64'}]) {
    const fixture = lab(options);
    assert.equal(fixture.hook, undefined);
    assert.deepEqual(fixture.events, [{event: 'unsupported_engine'}]);
}

const fixture = lab();
assert.deepEqual(fixture.events, [{event: 'observer_ready'}]);
assert.deepEqual(fixture.event(0), {event: 'parser_status', status: 'failed'});
fixture.status('ERR_NOT_ENOUGH_PLAYER_IN_SQUAD', true);
assert.deepEqual(fixture.event(), {event: 'parser_status', status: 'squad_unavailable'});
fixture.status('private-account-string');
assert.deepEqual(fixture.event(), {event: 'parser_status', status: 'other'});
fixture.status('NOERR');
assert.deepEqual(fixture.event(), {
    event: 'squad_shape', selected: 11, roster: 12,
    invalidSelected: 0, duplicateSelected: 0, missingRoster: 0, duplicateRoster: 0,
    valid: 11, wrongCount: 0, outOfBounds: 0, unreadableBank: 0,
});
const before = fixture.events.length;
fixture.event();
assert.equal(fixture.events.length, before);

const bad = lab();
bad.vector(roster + 0x98, parameters, parameters + 147 * 4);
bad.write32(parameters + 600 + 145 * 4, 2);
bad.vector(roster + 2 * 0x148 + 0x98, 0x222220, 0x222220 + 149 * 4);
bad.write32(selected + 3 * 0x18 + 4, 0xf00d);
bad.write64(selected + 4 * 0x18 + 8, 0xffffffffffffffffn);
bad.write32(selected + 5 * 0x18, 0xdeadbeef);
const malformed = bad.event();
assert.equal(malformed.valid, 5);
assert.equal(malformed.wrongCount, 1);
assert.equal(malformed.outOfBounds, 1);
assert.equal(malformed.unreadableBank, 1);
assert.equal(malformed.invalidSelected, 2);
assert.equal(malformed.missingRoster, 1);

const broken = lab();
broken.vector(command + 0x9c8, selected, selected - 1);
assert.deepEqual(broken.event(), {event: 'unreadable_response'});
for (const captured of [fixture.events, bad.events, broken.events]) {
    assert.doesNotMatch(JSON.stringify(captured), /ABCDEF|private-account-string|76543210|102030405060708|909498892/);
}

console.log('Signed fingerprint, count and width checks, sanitization, and one-result guard passed');
