'use strict';

// Read-only observer for one parsed squad response in the disposable lab.
const parserRva = 0x78ce54c;
const gnuNote = '040000001000000003000000474e5500fc7a6e42483eda80872b784c69f7b5e4';
const parserPrologue = 'fd7bbaa9fc6f01a9fa6702a9f85f03a9f65704a9f44f05a9fd030091ff0308d1';
const parameterCount = 149;
const parameterLimits = [
    15, 3, 3, 3, 3, 3, 3, 3, 3,
    3, 3, 3, 3, 3, 127, 127, 127, 127,
    127, 127, 127, 127, 127, 127, 127, 127, 127,
    127, 127, 127, 127, 127, 127, 3, 127, 127,
    127, 127, 127, 127, 127, 3, 3, 1, 1,
    3, 63, 255, 255, 7, 3, 3, 7, 15,
    7, 15, 31, 7, 15, 511, 127, 63, 63,
].concat(Array(83).fill(1), [1023, 1023, 1023]);

function bytesMatch(address, hex) {
    const bytes = new Uint8Array(address.readByteArray(hex.length / 2));
    return bytes.length * 2 === hex.length && bytes.every(
        (byte, index) => byte === Number.parseInt(hex.slice(index * 2, index * 2 + 2), 16));
}

function responseStatus(field) {
    const header = field.readU8();
    const isLong = (header & 1) !== 0;
    const size = isLong ? field.add(8).readU64().toNumber() : header >>> 1;
    if (size === 0) return 'empty';
    const data = isLong ? field.add(16).readPointer() : field.add(1);
    if (size === 5 && bytesMatch(data, '4e4f455252')) return 'noerr';
    if (size === 30 && bytesMatch(data, '4552525f4e4f545f454e4f5547485f504c415945525f494e5f5351554144'))
        return 'squad_unavailable';
    return 'other';
}

function checkedVector(header, stride, max) {
    const begin = header.readPointer();
    const end = header.add(8).readPointer();
    if (begin.isNull() || end.isNull()) {
        if (begin.isNull() && end.isNull()) return { begin, count: 0 };
        throw new Error();
    }
    if (end.compare(begin) < 0 || end.compare(begin.add(max * stride)) > 0) throw new Error();
    const size = end.sub(begin).toUInt32();
    if (size % stride !== 0) throw new Error();
    return { begin, count: size / stride };
}

// The stock parser stores a u64 card number and a u64 serial. PeerLink's
// private DTO accepts a uint32 card number and a positive signed serial.
// Keep both parts local to this single response.
function identityKey(row) {
    const id = row.readU32();
    const serial = row.add(8).readU64().toString(16);
    if (id === 0 || row.add(4).readU32() !== 0 || serial === '0' ||
        (serial.length === 16 && serial[0] >= '8')) return null;
    return id + '/' + serial;
}

function parameterShape(row) {
    try {
        const vector = checkedVector(row.add(0x98), 4, 256);
        if (vector.count !== parameterCount) return 'wrongCount';
        const values = new DataView(vector.begin.readByteArray(parameterCount * 4));
        for (let slot = 0; slot < parameterCount; slot++) {
            if (values.getUint32(slot * 4, true) > parameterLimits[slot]) return 'outOfBounds';
        }
        return 'valid';
    } catch (_) {
        return 'unreadableBank';
    }
}

function summarize(command) {
    // The response's selected records and top-level roster have different
    // strides. The common first two u64 values identify the same card.
    const selected = checkedVector(command.add(0x9c8), 0x18, 40);
    const roster = checkedVector(command.add(0xa90), 0x148, 4096);
    const wanted = new Map();
    const totals = {
        selected: selected.count,
        roster: roster.count,
        invalidSelected: 0,
        duplicateSelected: 0,
        missingRoster: 0,
        duplicateRoster: 0,
        valid: 0,
        wrongCount: 0,
        outOfBounds: 0,
        unreadableBank: 0,
    };
    for (let index = 0; index < selected.count; index++) {
        const key = identityKey(selected.begin.add(index * 0x18));
        if (key === null) totals.invalidSelected++;
        else if (wanted.has(key)) totals.duplicateSelected++;
        else wanted.set(key, { matches: 0, row: null });
    }
    for (let index = 0; index < roster.count; index++) {
        const row = roster.begin.add(index * 0x148);
        const match = wanted.get(identityKey(row));
        if (match !== undefined) {
            match.matches++;
            match.row = row;
        }
    }
    for (const match of wanted.values()) {
        if (match.matches === 0) totals.missingRoster++;
        else if (match.matches > 1) totals.duplicateRoster++;
        else totals[parameterShape(match.row)]++;
    }
    return totals;
}

let attempted = false;
let finished = false;
let parserListener = null;
const moduleObserver = Process.attachModuleObserver({
    onAdded(module) {
        if (module.name !== 'libUE4.so' || attempted) return;
        attempted = true;
        try {
            if (Process.arch !== 'arm64' || parameterLimits.length !== parameterCount ||
                module.size < parserRva + parserPrologue.length / 2 ||
                !bytesMatch(module.base.add(0x308), gnuNote) ||
                !bytesMatch(module.base.add(parserRva), parserPrologue)) {
                send({ event: 'unsupported_engine' });
                return;
            }
            parserListener = Interceptor.attach(module.base.add(parserRva), {
                onEnter(args) { this.command = args[0]; },
                onLeave(result) {
                    if (finished) return;
                    try {
                        if (result.toInt32() !== 1) {
                            send({ event: 'parser_status', status: 'failed' });
                            return;
                        }
                        // The parser return value is separate from the server's result.
                        const status = responseStatus(this.command.add(0x208));
                        if (status !== 'noerr') {
                            send({ event: 'parser_status', status });
                            return;
                        }
                        finished = true;
                        send({ event: 'squad_shape', ...summarize(this.command) });
                    } catch (_) {
                        finished = true;
                        send({ event: 'unreadable_response' });
                    }
                },
            });
            send({ event: 'observer_ready' });
        } catch (_) {
            send({ event: 'observer_failed' });
        }
    },
});
