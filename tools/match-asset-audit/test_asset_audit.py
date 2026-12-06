import importlib.util
import hashlib
from pathlib import Path
import struct
import tempfile
import unittest
import zipfile

HERE = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location('asset_audit', HERE / 'asset_audit.py')
audit = importlib.util.module_from_spec(spec)
spec.loader.exec_module(audit)
import compare_old_reads as compare


def fixture():
    header, count, nblocks = 144, 2, 2
    data = bytearray(header + count*22 + nblocks*12)
    data[:16] = audit.MAGIC
    data[16] = 2
    struct.pack_into('<7I', data, 20, header, count, nblocks, 12, 1, 32, 65536)
    data[80] = 2
    ids = [audit.package_id('/Game/Foo/One') + b'\x00\x00\x00\x02',
           audit.package_id('/Game/Foo/Two') + b'\x00\x00\x00\x02']
    for i, ident in enumerate(ids):
        data[header+i*12:header+(i+1)*12] = ident
    start = header + count*12
    for i, (offset, length) in enumerate(((0, 100), (65536, 80))):
        data[start+i*10:start+(i+1)*10] = offset.to_bytes(5, 'big') + length.to_bytes(5, 'big')
    start = header + count*22
    for i, (offset, raw) in enumerate(((0, 100), (32, 80))):
        data[start+i*12:start+(i+1)*12] = (
            offset.to_bytes(5, 'little') + (32).to_bytes(3, 'little') +
            raw.to_bytes(3, 'little') + b'\x01')
    return data


class IndexAuditTest(unittest.TestCase):
    def test_real_engine_path_has_expected_id(self):
        path = '/Game/Assets/menuSystem/AssetReference/FlowTable/DT_PreloadingInMatch'
        self.assertEqual('07a3e0410105b9a6', audit.package_id(path).hex())
        self.assertEqual(audit.package_id(path), audit.package_id(path.upper()))

    def test_chunk_tables_and_named_match(self):
        chunks, blocks = audit.parse_index(fixture(), 64)
        self.assertEqual([(0, 32), (32, 32)], blocks)
        self.assertEqual([(0, 0), (1, 1)], [(c[1], c[2]) for c in chunks])
        lookup = {chunks[0][0][:8]: [('pc0000', 0, 0, 2)],
                  chunks[1][0][:8]: [('pc0000', 1, 1, 2)]}
        matches, size = audit.match_paths(['/Game/Foo/One', '/Game/Foo/Absent'], lookup, {'pc0000': blocks})
        self.assertEqual([{'path': '/Game/Foo/One', 'packs': ['pc0000']}], matches)
        self.assertEqual(32, size)

    def test_duplicate_block_not_counted_twice(self):
        ident = audit.package_id('/Game/Foo/One')
        lookup = {ident: [('pc0000', 0, 0, 2), ('pc0000', 0, 0, 3)]}
        matches, size = audit.match_paths(['/Game/Foo/One'], lookup, {'pc0000': [(0, 32)]})
        self.assertEqual(1, len(matches))
        self.assertEqual(32, size)

    def test_rejects_bad_header_truncation_and_bounds(self):
        good = fixture()
        for bad in (bytearray(good[:-1]), bytearray(good)):
            if len(bad) == len(good): bad[0] = 0
            with self.assertRaises(ValueError):
                audit.parse_index(bad, 64)
        with self.assertRaises(ValueError):
            audit.parse_index(good, 63)

    def test_rejects_index_with_wrong_content_despite_matching_length(self):
        name = 'pc0000_mobile_and.utoc'
        data_name = 'pc0000_mobile_and.ucas'
        good = bytes(fixture())
        expected = {name: (len(good), hashlib.sha256(good).hexdigest()),
                    data_name: (64, hashlib.sha256(b'x'*64).hexdigest())}
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'assets.zip'
            with zipfile.ZipFile(path, 'w') as z:
                bad = bytearray(good)
                bad[-1] ^= 1
                z.writestr(name, bad)
                z.writestr(data_name, b'x'*64)
            with self.assertRaisesRegex(ValueError, 'index hash'):
                audit.read_archive_indexes(path, expected)

    def test_old_read_intersection_and_mapping(self):
        chunks, blocks = audit.parse_index(fixture(), 64)
        selected = compare.old_selected_ids(chunks, blocks, [[0, 32]], 64)
        self.assertEqual({chunks[0][0]}, selected)
        self.assertEqual({c[0] for c in chunks}, compare.old_selected_ids(chunks, blocks, [[28, 36]], 64))
        with self.assertRaises(ValueError):
            compare.old_selected_ids(chunks, blocks, [[1, 40], [30, 60]], 64)
        mapped = compare.compare(selected | {b'missing'}, {chunks[0][0]: [('pc0000', 0, 0)]},
                                 {'pc0000': blocks})
        self.assertEqual(2, mapped['selectedOldChunkIds'])
        self.assertEqual(1, mapped['foundInNewIndexes'])
        self.assertEqual(1, mapped['notFoundInNewIndexes'])
        self.assertEqual(32, mapped['candidateCompressedBlockBytes'])


if __name__ == '__main__':
    unittest.main()
