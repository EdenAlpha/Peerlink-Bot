from __future__ import annotations

import hashlib
import json
import os
import subprocess
import sys
from contextlib import contextmanager
from pathlib import Path


VERSIONS = ("6.1.1", "6.2.0")
# Only the public SK_CONST_1101 template from the existing legacy codec is embedded.
LEGACY_TEMPLATE = bytes.fromhex("594535505564366d")


def fingerprint(template: bytes, version: str) -> dict:
    version_bytes = version.encode("ascii")
    digest = hashlib.sha256()
    length = 0
    for index, byte in enumerate(template):
        value = byte ^ version_bytes[index % len(version_bytes)]
        if value == 0:
            break
        # GateCodec constructs the string as Latin-1, then serializes its UTF-8 bytes.
        encoded = chr(value).encode("utf-8")
        digest.update(encoded)
        length += len(encoded)
    return {"bytes": length, "sha256": digest.hexdigest()}


@contextmanager
def reference_pipe():
    read_end, write_end = os.pipe()
    try:
        with os.fdopen(write_end, "wb") as writer:
            references = {version: fingerprint(LEGACY_TEMPLATE, version) for version in VERSIONS}
            writer.write(json.dumps(references, separators=(",", ":")).encode("ascii"))
        yield read_end
    finally:
        os.close(read_end)


def main(arguments: list[str]) -> int:
    if any(argument == "--references-fd" or argument.startswith("--references-fd=")
           for argument in arguments):
        return 2
    runner = Path(__file__).with_name("run_gate_observer.py")
    try:
        with reference_pipe() as read_end:
            return subprocess.run(
                [sys.executable, str(runner), *arguments, "--references-fd", str(read_end)],
                pass_fds=(read_end,), check=False,
            ).returncode
    except (OSError, ValueError):
        return 2


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
