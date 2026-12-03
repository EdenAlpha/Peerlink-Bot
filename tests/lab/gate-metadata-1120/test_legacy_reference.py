import hashlib
import os
import subprocess
import unittest
from pathlib import Path

from run_gate_observer import read_references
from run_with_legacy_reference import VERSIONS, fingerprint, reference_pipe


class LegacyReferenceTests(unittest.TestCase):
    def test_synthetic_xor_latin1_utf8_and_nul(self):
        template = bytes([0x77, 0xC7, 0x32, 0x7A])
        encoded = b"A\xc3\xa9"
        self.assertEqual(fingerprint(template, "6.2.0"),
                         {"bytes": len(encoded), "sha256": hashlib.sha256(encoded).hexdigest()})

    def test_pipe_contains_only_references_for_the_fixed_versions(self):
        with reference_pipe() as descriptor:
            references = read_references(os.dup(descriptor))
        self.assertEqual(set(references), set(VERSIONS))
        self.assertTrue(all(item.keys() == {"bytes", "sha256"} for item in references.values()))

    @unittest.skipUnless(os.environ.get("PEERLINK_TEST_CODEC_CLASSPATH"), "local legacy JVM classpath required")
    def test_matches_actual_legacy_jvm_for_both_versions(self):
        with reference_pipe() as descriptor:
            references = read_references(os.dup(descriptor))
        fixture = Path(__file__).with_name("CheckLegacyReferenceJvm.java")
        payload = "".join(f"{version} {references[version]['bytes']} {references[version]['sha256']}\n"
                          for version in VERSIONS)
        checked = subprocess.run(
            ["java", "-cp", os.environ["PEERLINK_TEST_CODEC_CLASSPATH"], str(fixture)],
            input=payload.encode("ascii"), stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
            check=False,
        )
        self.assertEqual(checked.returncode, 0)


if __name__ == "__main__":
    unittest.main()
