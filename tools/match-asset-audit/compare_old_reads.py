#!/usr/bin/env python3
"""Compare old observed read ranges with chunk IDs in the new indexes.

Research only: the old trace is partial and different game content may be
needed. The result is not a complete or safe asset-removal list.
"""
import argparse
from bisect import bisect_right
from collections import defaultdict
import hashlib
import json
from pathlib import Path
import zipfile

import asset_audit as audit

OLD_ENGINE = '2cea0c85344d7d7f295aea1c2353621f02db78dbccd888a0a21a0508ac330659'


def old_selected_ids(chunks, blocks, ranges, file_bytes):
    starts = [entry[0] for entry in ranges]
    for i, (start, end) in enumerate(ranges):
        if not (0 <= start < end <= file_bytes) or (i and start < ranges[i-1][1]):
            raise ValueError('invalid or overlapping observed ranges')
    observed = []
    for offset, size in blocks:
        idx = bisect_right(starts, offset+size-1)-1
        observed.append(idx >= 0 and ranges[idx][1] > offset)
    return {ident for ident, first, last in chunks if any(observed[first:last+1])}


def new_indexes(archive_path, manifest):
    by_id = defaultdict(list)
    by_pack = {}
    with zipfile.ZipFile(archive_path) as z:
        if len(z.namelist()) != len(set(z.namelist())):
            raise ValueError('duplicate archive entries')
        for name in sorted(x for x in manifest if x.endswith('.utoc')):
            if z.getinfo(name).file_size != manifest[name][0]:
                raise ValueError('new index length differs from manifest')
            content = z.read(name)
            if (len(content), hashlib.sha256(content).hexdigest()) != manifest[name]:
                raise ValueError('new index differs from manifest')
            stem = name[:-5]
            data_name = stem+'.ucas'
            if z.getinfo(data_name).file_size != manifest[data_name][0]:
                raise ValueError('new container size differs from manifest')
            chunks, blocks = audit.parse_index(content, manifest[data_name][0])
            by_pack[stem] = blocks
            for ident, first, last in chunks:
                by_id[ident].append((stem, first, last))
    if not by_id:
        raise ValueError('new indexes are empty')
    return by_id, by_pack


def compare(selected, by_id, by_pack):
    missing = {ident for ident in selected if ident not in by_id}
    chosen = defaultdict(set)
    for ident in selected-missing:
        for stem, first, last in by_id[ident]:
            chosen[stem].update(range(first,last+1))
    sizes = {stem: sum(by_pack[stem][idx][1] for idx in blocks)
             for stem, blocks in sorted(chosen.items())}
    return {'selectedOldChunkIds': len(selected), 'foundInNewIndexes': len(selected)-len(missing),
            'notFoundInNewIndexes': len(missing), 'candidateCompressedBlockBytes': sum(sizes.values()),
            'candidateBytesByPack': sizes}


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--old-manifest', type=Path, required=True)
    p.add_argument('--old-profile', type=Path, required=True)
    p.add_argument('--old-index-dir', type=Path, required=True)
    p.add_argument('--new-manifest', type=Path, required=True)
    p.add_argument('--new-archive', type=Path, required=True)
    p.add_argument('--output', type=Path, required=True)
    p.add_argument('--role', choices=['A', 'B'], default='A')
    args = p.parse_args()
    old = audit.read_manifest(args.old_manifest)
    new = audit.read_manifest(args.new_manifest)
    profile = json.loads(args.old_profile.read_text())
    if profile.get('engineSha256') != OLD_ENGINE:
        raise ValueError('unsupported old engine profile')
    files = profile['profiles'][args.role]['files']
    traces = {entry['name']: entry for entry in files if entry['name'].endswith('.ucas')}
    if len(traces) != sum(entry['name'].endswith('.ucas') for entry in files):
        raise ValueError('duplicate old profile entries')
    selected = set()
    indexes = sorted(args.old_index_dir.glob('*.utoc'))
    if not indexes:
        raise ValueError('no old indexes provided')
    traced_bytes = 0
    for path in indexes:
        name = path.name
        trace_name = name[:-5]+'.ucas'
        trace = traces[trace_name]
        data = path.read_bytes()
        if (len(data), hashlib.sha256(data).hexdigest()) != old[name]:
            raise ValueError('old index differs from manifest')
        if (trace['bytes'], trace['sha256']) != old[trace_name] or trace['unknownReadCount']:
            raise ValueError('unverified old trace metadata')
        ranges = trace['ranges']
        if sum(end-start for start,end in ranges) != trace['keptBytes']:
            raise ValueError('old trace byte count differs')
        chunks, blocks = audit.parse_index(data, trace['bytes'])
        selected.update(old_selected_ids(chunks, blocks, ranges, trace['bytes']))
        traced_bytes += trace['keptBytes']
    by_id, by_pack = new_indexes(args.new_archive, new)
    result = compare(selected, by_id, by_pack)
    result.update({'oldIndexesAvailable': len(indexes), 'oldPacksInTrace': len(traces),
                   'oldObservedRangeBytesInAvailableIndexes': traced_bytes,
                   'scope': 'Old partial-match ranges mapped by chunk ID only; '
                            'not a current read trace, safe removal list or proven dependency set.'})
    with args.output.open('x', encoding='utf-8') as f:
        json.dump(result, f, indent=2)
        f.write('\n')
    print(f"Compared {len(indexes)} of {len(traces)} old pack indexes: "
          f"{result['foundInNewIndexes']}/{result['selectedOldChunkIds']} observed IDs "
          "were found in the new indexes. This is not a safe asset set.")


if __name__ == '__main__':
    main()
