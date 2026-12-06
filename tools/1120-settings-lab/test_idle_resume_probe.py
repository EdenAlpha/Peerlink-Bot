import importlib.util
from pathlib import Path
import sys
import types
import unittest
from unittest.mock import patch

sys.modules.setdefault('peerlink_clock_ocr', types.SimpleNamespace(read_clock=lambda _: None))
spec = importlib.util.spec_from_file_location('idle_resume_probe', Path(__file__).with_name('idle_resume_probe.py'))
probe = importlib.util.module_from_spec(spec)
spec.loader.exec_module(probe)
single_spec = importlib.util.spec_from_file_location('one_movement_probe', Path(__file__).with_name('one_movement_probe.py'))
single = importlib.util.module_from_spec(single_spec)
single_spec.loader.exec_module(single)


class IdleResumeGateTest(unittest.TestCase):
    def test_one_movement_window_rejects_bad_or_unrelated_clocks(self):
        self.assertTrue(single.in_test_window((6, 8), 804))
        self.assertFalse(single.in_test_window((13, 24), 506))
        self.assertFalse(single.in_test_window(None, 804))
        self.assertFalse(single.in_test_window((6, 8), 200))

    def rows(self):
        return [dict(valid='1', frame='1759', time_ms=str(1_000_000 + i * 500),
                     wait_mask='2', pending_mask='2') for i in range(19)]

    @patch.object(probe.time, 'time', return_value=1009.0)
    def test_only_sustained_current_wait_qualifies(self, _time):
        rows = self.rows()
        self.assertEqual(probe.stalled(rows), 1759)
        for changed in ('frame', 'wait_mask', 'pending_mask'):
            modified = [row.copy() for row in rows]
            modified[-1][changed] = '0'
            self.assertIsNone(probe.stalled(modified), changed)
        self.assertIsNone(probe.stalled(rows[-8:]))

    @patch.object(probe.time, 'time', return_value=1020.0)
    def test_stale_samples_do_not_qualify(self, _time):
        self.assertIsNone(probe.stalled(self.rows()))


if __name__ == '__main__':
    unittest.main()
