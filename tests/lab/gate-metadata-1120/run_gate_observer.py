from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import stat
from pathlib import Path
from threading import Event


PACKAGE = "jp.konami.pesam"
ENGINE_SHA256 = "1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4"
VERSIONS = {"6.1.1", "6.2.0"}
MAX_REFERENCES_BYTES = 512
OUTPUT_KEYS = {"client_version", "legacy_keyword_equal"}
VERSION_PATTERN = re.compile(r"[0-9]{1,3}(?:\.[0-9]{1,3}){2}")


def read_references(fd: int) -> dict:
    # The producer is a trusted, approved legacy reference adapter. The descriptor
    # carries only a length and digest per supported version through a private pipe.
    if not stat.S_ISFIFO(os.fstat(fd).st_mode):
        raise ValueError
    with os.fdopen(fd, "rb") as source:
        content = source.read(MAX_REFERENCES_BYTES + 1)
    if len(content) > MAX_REFERENCES_BYTES:
        raise ValueError
    entries = json.loads(content, object_pairs_hook=unique_object)
    if type(entries) is not dict or not entries.keys() <= VERSIONS:
        raise ValueError
    for entry in entries.values():
        if (type(entry) is not dict or entry.keys() != {"bytes", "sha256"} or
                type(entry["bytes"]) is not int or not 1 <= entry["bytes"] <= 128 or
                type(entry["sha256"]) is not str or re.fullmatch(r"[a-f0-9]{64}", entry["sha256"]) is None):
            raise ValueError
    return entries


def unique_object(entries: list[tuple]) -> dict:
    result = dict(entries)
    if len(result) != len(entries):
        raise ValueError
    return result


def filtered_message(message: object, binary: object, reference_versions: set[str]) -> dict | None:
    if (binary is not None or type(message) is not dict or message.keys() != {"type", "payload"} or
            message["type"] != "send"):
        return None
    payload = message["payload"]
    if type(payload) is not dict or payload.keys() != OUTPUT_KEYS:
        return None
    version = payload["client_version"]
    equality = payload["legacy_keyword_equal"]
    if type(version) is not str or VERSION_PATTERN.fullmatch(version) is None:
        return None
    if version in reference_versions and type(equality) is not bool:
        return None
    if version not in reference_versions and equality is not None:
        return None
    return {"client_version": version, "legacy_keyword_equal": equality}


class SilentArgumentParser(argparse.ArgumentParser):
    def error(self, _message: str) -> None:
        self.exit(2)


def main(argv: list[str] | None = None) -> int:
    parser = SilentArgumentParser()
    parser.add_argument("--disposable-profile", action="store_true", required=True)
    parser.add_argument("--port", type=int, required=True)
    parser.add_argument("--pid", type=int, required=True)
    parser.add_argument("--elf", type=Path, required=True)
    parser.add_argument("--references-fd", type=int)
    parser.add_argument("--ready-file", type=Path)
    parser.add_argument("--timeout", type=int, default=20)
    options = parser.parse_args(argv)
    if (not 1 <= options.port <= 65535 or options.pid <= 0 or
            (options.references_fd is not None and options.references_fd < 0) or
            not 1 <= options.timeout <= 60):
        return 2

    completed = Event()
    result = None

    def receive(message, binary):
        nonlocal result
        if completed.is_set():
            return
        result = filtered_message(message, binary, reference_versions)
        completed.set()

    session = None
    script = None
    try:
        with options.elf.open("rb") as engine:
            if hashlib.file_digest(engine, "sha256").hexdigest() != ENGINE_SHA256:
                return 2
        references = {} if options.references_fd is None else read_references(options.references_fd)
        reference_versions = set(references)

        import frida

        device = frida.get_device_manager().add_remote_device(f"127.0.0.1:{options.port}")
        if not any(app.identifier == PACKAGE and app.pid == options.pid
                   for app in device.enumerate_applications()):
            return 2
        session = device.attach(options.pid)
        session.on("detached", lambda *_: completed.set())
        source = Path(__file__).with_name("gate_observer.js").read_text(encoding="utf-8")
        script = session.create_script(source, name="gate_metadata_observer")
        script.on("message", receive)
        script.load()
        if script.exports_sync.start(references) is not True:
            return 2
        if options.ready_file is not None:
            options.ready_file.write_text("ready\n", encoding="ascii")
        if not completed.wait(options.timeout) or result is None:
            return 3
        print(json.dumps(result, separators=(",", ":")), flush=True)
        return 0
    except Exception:
        # Frida or filesystem errors can contain process or request internals.
        return 2
    finally:
        for resource, release in ((script, "unload"), (session, "detach")):
            if resource is not None:
                try:
                    getattr(resource, release)()
                except Exception:
                    pass


if __name__ == "__main__":
    raise SystemExit(main())
