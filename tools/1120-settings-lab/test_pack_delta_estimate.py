import importlib.util
from pathlib import Path
import random
import re
import subprocess
import tempfile
import unittest

HERE = Path(__file__).parent

def load(name):
    spec = importlib.util.spec_from_file_location(name, HERE / (name + '.py'))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module

indexer = load('index_pack_blocks')
sampler = load('sample_pack_windows')

class PackDeltaEstimateTest(unittest.TestCase):
    def test_reuses_shifted_matching_blocks_but_rejects_changed_data(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            estimate, compare = root / 'estimate', root / 'compare'
            for source, binary in [('estimate_pack_delta.cpp', estimate), ('compare_pack_samples.cpp', compare)]:
                subprocess.run(['g++', '-O2', '-std=c++17', str(HERE / source), '-lcrypto', '-o', str(binary)], check=True)
            rng = random.Random(18)
            old = rng.randbytes(16 * 65536)
            updated = bytearray(rng.randbytes(777) + old + rng.randbytes(222))
            updated[777 + 5 * 65536 + 100] ^= 1
            old_path, new_path = root / 'old', root / 'new'
            index_path, sample_path = root / 'index', root / 'samples'
            old_path.write_bytes(old); new_path.write_bytes(updated)
            self.assertEqual(indexer.main(old_path, index_path), 16)
            result = subprocess.check_output([estimate, new_path, index_path], text=True)
            self.assertIn('copied_blocks=15', result)
            self.assertIn('copied_bytes=983040', result)
            self.assertEqual(sampler.main(new_path, sample_path), 2048)
            result = subprocess.check_output([compare, old_path, sample_path], text=True)
            matches = int(re.search(r'exact_4KiB_matches=(\d+)', result).group(1))
            self.assertGreater(matches, 1900)
            self.assertLess(matches, 2048)

if __name__ == '__main__':
    unittest.main()
