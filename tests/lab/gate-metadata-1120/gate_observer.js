'use strict';

const supportedVersions = new Set(['6.1.1', '6.2.0']);
const versionFormat = /^[0-9]{1,3}(?:\.[0-9]{1,3}){2}$/;
const maxKeywordBytes = 128;
const buildNote = '040000001000000003000000474e5500fc7a6e42483eda80872b784c69f7b5e4';
const keywordReturn = 0x770d84c;
const versionReturn = 0x78eb804;
const loginCallerReturn = 0x78eb770;
const convertString = 0x30167a0;

const imageChecks = [
    [0x308, buildNote],
    [0x770d6c0, 'ff4301d1fd7b02a9f51b00f9f44f04a9fd83009155d03bd50ae40491'],
    [0x770d830, '68a247396aa6079169fe40f9e00300911f0100724101899ad623e496219dfcb021e42791e00314aa2528e496e1030091041de496'],
    [0x78eb734, 'ff4302d1fd7b05a9f85f06a9f65707a9f44f08a9fd43019157d03bd513c00391f40300aae81640f9e00313aaa8831ff803afdc96e00314aad587f897'],
    [0x78eb7e8, '88c248398ac60891892241f9a08300d11f0100724101899ae8abdc96c198fcb021a02591e00313aa37b0dc96a18300d116a5dc96'],
    [convertString, 'fd7bbda9f65701a9f44f02a9fd0300910910407988208052f40300aa1f0800f9f30301aa291917122801082a08100079e00301aa13007995f50300aaa0060011d8007995b57e4092e10313aae20315aaf60300aaffff7895df6a3538960200f9f44f42a9f65741a9fd7bc3a8c0035fd6'],
];

function verifyImage(read) {
    return imageChecks.every(([address, expected]) => {
        const actual = new Uint8Array(read(address, expected.length / 2));
        return actual.length * 2 === expected.length && actual.every((byte, index) =>
            byte === Number.parseInt(expected.slice(index * 2, index * 2 + 2), 16));
    });
}

function checkedReferences(references) {
    if (references === null || typeof references !== 'object' || Array.isArray(references))
        throw new Error();
    const entries = Object.entries(references);
    if (entries.length > supportedVersions.size) throw new Error();
    return new Map(entries.map(([version, reference]) => {
        if (!supportedVersions.has(version) || reference === null || typeof reference !== 'object' ||
            Object.keys(reference).sort().join(',') !== 'bytes,sha256' ||
            !Number.isInteger(reference.bytes) || reference.bytes < 1 || reference.bytes > maxKeywordBytes ||
            typeof reference.sha256 !== 'string' || !/^[a-f0-9]{64}$/.test(reference.sha256)) throw new Error();
        return [version, reference];
    }));
}

function readVersion(readByte) {
    let version = '';
    for (let offset = 0; offset < 12; offset++) {
        const byte = readByte(offset);
        if (byte === 0) return versionFormat.test(version) ? version : null;
        if (byte !== 46 && (byte < 48 || byte > 57)) return null;
        version += String.fromCharCode(byte);
    }
    return null;
}

function keywordFingerprint(readByte, longest, digest) {
    const scratch = new Uint8Array(longest);
    try {
        for (let offset = 0; offset <= longest; offset++) {
            const byte = readByte(offset);
            if (byte === 0) {
                const bytes = scratch.slice(0, offset);
                try { return { bytes: offset, sha256: digest(bytes.buffer) }; }
                finally { bytes.fill(0); }
            }
            if (offset === longest) break;
            scratch[offset] = byte;
        }
        return null;
    } finally {
        scratch.fill(0);
    }
}

function createObservation(input, digest) {
    const references = checkedReferences(input);
    const longest = Math.max(0, ...Array.from(references.values(), reference => reference.bytes));
    let pending = null;
    let finished = false;
    return {
        keyword(thread, frame, readByte) {
            if (finished) return;
            pending = null;
            const comparison = longest === 0 ? null : keywordFingerprint(readByte, longest, digest);
            pending = { thread, frame, comparison };
        },
        version(thread, frame, readByte) {
            if (finished || pending === null || pending.thread !== thread || pending.frame !== frame) return null;
            const { comparison } = pending;
            pending = null;
            const version = readVersion(readByte);
            if (version === null) return null;
            const reference = references.get(version);
            finished = true;
            return {
                client_version: version,
                legacy_keyword_equal: reference === undefined ? null :
                    comparison !== null && comparison.bytes === reference.bytes &&
                    comparison.sha256 === reference.sha256,
            };
        },
    };
}

if (typeof rpc !== 'undefined') {
    let listener = null;
    let started = false;
    rpc.exports = {
        start(references) {
            if (started || Process.arch !== 'arm64') return false;
            started = true;
            try {
                const engine = Process.getModuleByName('libUE4.so');
                if (!verifyImage((address, count) => {
                    if (address + count > engine.size) throw new Error();
                    return engine.base.add(address).readByteArray(count);
                })) return false;
                const compare = createObservation(references, block => Checksum.compute('sha256', block));
                const keywordSite = engine.base.add(keywordReturn);
                const versionSite = engine.base.add(versionReturn);
                const loginSite = engine.base.add(loginCallerReturn);
                // Observe the entry of the original conversion function. Frida relocates
                // its checked prologue and executes it after this callback.
                listener = Interceptor.attach(engine.base.add(convertString), {
                    onEnter(args) {
                        const fromKeyword = this.returnAddress.equals(keywordSite);
                        const fromVersion = this.returnAddress.equals(versionSite);
                        if (!fromKeyword && !fromVersion) return;
                        try {
                            const frame = this.context.fp;
                            if (fromKeyword) {
                                if (!frame.add(8).readPointer().equals(loginSite)) return;
                                compare.keyword(this.threadId, frame.readPointer().toString(),
                                    offset => args[1].add(offset).readU8());
                                return;
                            }
                            const result = compare.version(this.threadId, frame.toString(),
                                offset => args[1].add(offset).readU8());
                            if (result !== null) setImmediate(() => {
                                listener?.detach();
                                listener = null;
                                send(result);
                            });
                        } catch (_) {
                            // An incomplete observation yields no record.
                        }
                    },
                });
                Interceptor.flush();
                return true;
            } catch (_) {
                listener?.detach();
                listener = null;
                return false;
            }
        },
    };
}

if (typeof module !== 'undefined') module.exports = { createObservation, imageChecks, verifyImage };
