import json
import os
import unittest

from run_gate_observer import filtered_message, read_references


class RunnerTests(unittest.TestCase):
    def test_only_exact_scalar_output_passes(self):
        payload = {"client_version": "6.2.0", "legacy_keyword_equal": False}
        message = {"type": "send", "payload": payload}
        self.assertEqual(filtered_message(message, None, {"6.2.0"}), payload)
        self.assertIsNone(filtered_message(message, b"synthetic", {"6.2.0"}))
        self.assertIsNone(filtered_message(message, None, {"6.1.1"}))
        self.assertIsNone(filtered_message({"type": "send", "payload": {**payload, "raw": "demo"}}, None, {"6.2.0"}))
        self.assertIsNone(filtered_message({"type": "send", "payload": {**payload, "legacy_keyword_equal": 0}}, None, {"6.2.0"}))
        self.assertIsNone(filtered_message({"type": "error", "stack": "synthetic"}, None, {"6.2.0"}))
        unknown = {"client_version": "6.3.0", "legacy_keyword_equal": None}
        self.assertEqual(filtered_message({"type": "send", "payload": unknown}, None, {"6.2.0"}), unknown)
        self.assertIsNone(filtered_message({"type": "send", "payload": unknown}, None, {"6.3.0"}))

    def test_reference_pipe_is_restricted(self):
        sample = {"6.2.0": {"bytes": 4, "sha256": "a" * 64}}
        self.assertEqual(self.read_pipe(json.dumps(sample)), sample)
        self.assertEqual(self.read_pipe("{}"), {})
        for value in (
            json.dumps({"6.3.0": sample["6.2.0"]}),
            json.dumps({"6.2.0": {**sample["6.2.0"], "raw": "demo"}}),
            json.dumps({"6.2.0": {**sample["6.2.0"], "bytes": True}}),
            '{"6.2.0":{},"6.2.0":{}}',
            "a" * 513,
        ):
            with self.assertRaises(ValueError):
                self.read_pipe(value)

    @staticmethod
    def read_pipe(content):
        read_end, write_end = os.pipe()
        with os.fdopen(write_end, "wb") as writer:
            writer.write(content.encode("ascii"))
        return read_references(read_end)


if __name__ == "__main__":
    unittest.main()
