import csv
import importlib.util
from pathlib import Path
import tempfile
import unittest


spec = importlib.util.spec_from_file_location(
    "summarize_wire_window", Path(__file__).with_name("summarize_wire_window.py")
)
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


class SummarizeWireWindowTest(unittest.TestCase):
    def test_pairs_forwarded_packet_and_reports_unmatched_receive(self):
        columns = ["ts_ms", "elapsed_ns", "point", "route", "payload_len", "payload_hex", "rx_ns"]
        rows = [
            [1000, 1_000_000, "GAME_RX", "host", 1, "aa", 1_000_000],
            [1002, 3_000_000, "ENGINE_TX", "host", 1, "aa", 1_000_000],
            [1003, 4_000_000, "GAME_RX", "host", 1, "bb", 4_000_000],
            # Same receipt but different bytes are not evidence of forwarding.
            [1004, 5_000_000, "ENGINE_TX", "host", 1, "cc", 4_000_000],
            [900, 500_000, "GAME_RX", "host", 1, "dd", 500_000],
        ]
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "capture.csv"
            with path.open("w", newline="", encoding="utf-8") as out:
                out.write("# synthetic capture\n")
                writer = csv.writer(out)
                writer.writerow(columns)
                writer.writerows(rows)
            actual = module.summarize(path, 1000, 2000)["directions"]["game_to_bot"]
        self.assertEqual(actual["received"], 2)
        self.assertEqual(actual["paired_local_sends"], 1)
        self.assertEqual(actual["without_captured_send"], 1)
        self.assertEqual(actual["max_forward_ms"], 2.0)


if __name__ == "__main__":
    unittest.main()
