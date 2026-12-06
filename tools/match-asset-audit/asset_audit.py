#!/usr/bin/env python3
"""Name explicit 11.2 engine asset references in the verified IoStore indexes.

This is an offline research tool, not a package builder. A name match does not
mean the asset was loaded, is necessary, or is safe to remove.
"""
import argparse
from collections import defaultdict
import hashlib
import json
from pathlib import Path
import re
import struct
import subprocess
import zipfile

import cityhash

ENGINE_SHA256 = '1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4'
MAGIC = b'-==--==--==--==-'
PACK_NAME = re.compile(r'pc[0-9]{4}_mobile_and\.(pak|utoc|ucas)')
ASSET_PATH = re.compile(r'/Game/[A-Za-z0-9_/.+\-]+', re.IGNORECASE)


def fingerprint(path):
    with Path(path).open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()


def read_manifest(path):
    packs = {}
    for line in Path(path).read_text().splitlines():
        if not line or line.startswith('#'):
            continue
        name, length, digest = line.split('\t')
        if not PACK_NAME.fullmatch(name) or name in packs or not re.fullmatch(r'[0-9a-f]{64}', digest):
            raise ValueError('invalid or duplicate manifest entry')
        length = int(length)
        if not 0 < length <= 1_000_000_000:
            raise ValueError('invalid manifest length')
        packs[name] = (length, digest)
    if not packs:
        raise ValueError('empty manifest')
    return packs


def parse_index(data, data_bytes):
    """Read the unencrypted chunk tables; do not decrypt the directory index.

    The 11.2 containers are UE IoStore version 2. See FIoStoreTocResource,
    FIoOffsetAndLength and FIoStoreTocCompressedBlockEntry in CUE4Parse.
    """
    if len(data) < 144 or data[:16] != MAGIC or data[16] != 2:
        raise ValueError('unsupported IoStore index')
    header, count, nblocks, entry_size, methods, _, block_size = struct.unpack_from('<7I', data, 20)
    if header != 144 or entry_size != 12 or block_size != 65536 or not data[80] & 2:
        raise ValueError('unexpected IoStore index layout')
    if count > 1_000_000 or nblocks > 2_000_000 or header + count*22 + nblocks*12 > len(data):
        raise ValueError('truncated or oversized IoStore tables')
    ids = [bytes(data[header+i*12:header+(i+1)*12]) for i in range(count)]
    if len(set(ids)) != count:
        raise ValueError('duplicate chunk IDs in one pack')
    chunks = []
    start = header + count*12
    for i, ident in enumerate(ids):
        entry = data[start+i*10:start+(i+1)*10]
        offset, length = int.from_bytes(entry[:5], 'big'), int.from_bytes(entry[5:], 'big')
        if not length or (offset+length-1)//block_size >= nblocks:
            raise ValueError('invalid logical extent')
        chunks.append((ident, offset//block_size, (offset+length-1)//block_size))
    blocks = []
    start = header + count*22
    for i in range(nblocks):
        entry = data[start+i*12:start+(i+1)*12]
        offset = int.from_bytes(entry[:5], 'little')
        compressed = int.from_bytes(entry[5:8], 'little')
        raw = int.from_bytes(entry[8:11], 'little')
        stored = (compressed+15) & ~15
        if not (0 < compressed <= block_size and 0 < raw <= block_size and
                entry[11] <= methods and offset+stored <= data_bytes):
            raise ValueError('invalid compressed-block extent')
        blocks.append((offset, stored))
    return chunks, blocks


def read_archive_indexes(archive_path, packs):
    lookup = defaultdict(list)
    blocks_by_pack = {}
    with zipfile.ZipFile(archive_path) as archive:
        names = archive.namelist()
        if len(names) != len(set(names)):
            raise ValueError('duplicate archive entries')
        for name in sorted(x for x in packs if x.endswith('.utoc')):
            data_name = name[:-5]+'.ucas'
            if data_name not in packs:
                raise ValueError('missing companion manifest entry')
            info = archive.getinfo(name)
            if info.file_size != packs[name][0] or archive.getinfo(data_name).file_size != packs[data_name][0]:
                raise ValueError('archive entry length differs from manifest')
            data = archive.read(name)
            if hashlib.sha256(data).hexdigest() != packs[name][1]:
                raise ValueError('index hash differs from manifest')
            chunks, blocks = parse_index(data, packs[data_name][0])
            stem = name[:-5]
            blocks_by_pack[stem] = blocks
            for ident, first, last in chunks:
                lookup[ident[:8]].append((stem, first, last, ident[-1]))
    if not lookup:
        raise ValueError('archive has no indexes')
    return lookup, blocks_by_pack


def engine_paths(engine):
    paths = set()
    for args in (['strings', '-el', str(engine)], ['strings', '-a', str(engine)]):
        with subprocess.Popen(args, stdout=subprocess.PIPE, text=True, errors='replace') as proc:
            for line in proc.stdout:
                for candidate in ASSET_PATH.findall(line):
                    path = candidate.split('.', 1)[0].rstrip('/')
                    if len(path) > len('/Game/'):
                        paths.add(path)
            if proc.wait() != 0:
                raise RuntimeError('strings tool failed')
    return paths


def package_id(path):
    # Unreal's FPackageId uses the lowercase package path encoded as UTF-16LE.
    return cityhash.CityHash64(path.lower().encode('utf-16le')).to_bytes(8, 'little')


def match_paths(paths, lookup, blocks_by_pack):
    matches = []
    block_sets = defaultdict(set)
    for path in sorted(paths, key=str.lower):
        records = lookup.get(package_id(path))
        if not records:
            continue
        for stem, first, last, _ in records:
            block_sets[stem].update(range(first, last+1))
        matches.append({'path': path, 'packs': sorted(set(r[0] for r in records))})
    stored = sum(sum(blocks_by_pack[stem][i][1] for i in indexes)
                 for stem, indexes in block_sets.items())
    return matches, stored


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--engine', type=Path, required=True)
    parser.add_argument('--archive', type=Path, required=True)
    parser.add_argument('--manifest', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    if fingerprint(args.engine) != ENGINE_SHA256:
        raise ValueError('unsupported engine hash')
    packs = read_manifest(args.manifest)
    lookup, blocks = read_archive_indexes(args.archive, packs)
    paths = engine_paths(args.engine)
    matches, stored = match_paths(paths, lookup, blocks)
    summary = {'binaryPackagePaths': len(paths), 'matchedNames': len(matches),
               'indexedPackageIds': len(lookup), 'matchingBlockBytes': stored,
               'scope': 'Static name matches only; not proof of live reads, necessity, '
                        'dependency completeness, or suitability for a smaller APK.',
               'archiveVerification': 'Index hashes against the supplied manifest and companion lengths checked; '
                                      'asset contents are not verified by this tool.',
               'matches': matches}
    with args.output.open('x', encoding='utf-8') as out:
        json.dump(summary, out, indent=2)
        out.write('\n')
    print(f"Matched {len(matches)} explicit engine paths against {len(lookup)} indexed IDs; "
          "a match is not proof of necessity.")


if __name__ == '__main__':
    main()
