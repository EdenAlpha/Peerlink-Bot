"""Check local database, worker and halftime assumptions. No account or network required.

Pass the path of a local, unmodified Android 11.2.1 arm64 libUE4.so.
"""
from pathlib import Path
import re
import struct
import sys

from verify_native_client_layout import Binary

root = Path(__file__).resolve().parents[2] / "app/src/main"
game = root / "jni/game"
bot = root / "java/com/peerlink/app/bot"
image = Binary(sys.argv[1])
assert image.sha256 == "459e964cdb4844f3817958409e942837a15f817d251295aa06aed398566c93a3"
assert image.sha256 in (bot / "EngineRuntime.kt").read_text()


def number(source, name):
    return int(re.search(rf"\b{name}\s*=\s*(0x[0-9a-f]+)", source)[1], 16)


def array(source, name):
    block = re.search(rf"\b{name}\[\]\s*=\s*\{{([^}}]+)\}}", source)[1]
    return tuple(int(v, 16) for v in re.findall(r"0x[0-9a-f]+", block))


def original(source, address, name):
    expected = array(source, name)
    assert expected and image.words(address, len(expected)) == expected, name


def branch(source, call, target):
    pc = number(source, call)
    word, = image.words(pc, 1)
    assert word >> 26 == 0b100101
    offset = ((word & 0x03ffffff) ^ (1 << 25)) - (1 << 25)
    assert pc + offset * 4 == number(source, target)


worker = (game / "match_worker_start.h").read_text()
half = (game / "halftime_handoff_lab.cpp").read_text()
for src in [worker, half, (root / "jni/engine_host.cpp").read_text(),
            (game / "match_lifecycle_diagnostics.cpp").read_text()]:
    assert bytes(array(src, "build")) == struct.pack("<4I", *image.words(0x318, 4))
for site, name in [("constructor", "setup"), ("wake", "notify"), ("dispatch", "serial")]:
    original(worker, number(worker, site), name)
original(half, number(half, "kPostCall") - 4, "post")
original(half, number(half, "kTickCall") - 8, "tick")
original(half, number(half, "kSignal"), "signal")
branch(half, "kPostCall", "kPost")
branch(half, "kTickCall", "kTick")

db = (game / "database_input.c").read_text().split(".table_names")[-1]
names = int(re.match(r"\s*=\s*(0x[0-9a-f]+)", db)[1], 16)
strides = number(db, "table_strides")
schema = (bot / "GameDatabaseSchema.kt").read_text()
expected = {name: int(size) for name, size in re.findall(r'"([\w]+\.bin)" to (\d+)', schema)}
assert len(expected) == 44
actual = {}
for relative, stride in zip(image.words(names, 44), image.words(strides, 44)):
    address = names + ((relative ^ 0x80000000) - 0x80000000)
    name = struct.pack("<25I", *image.words(address, 25)).split(b"\0", 1)[0].decode("ascii")
    actual[name] = stride
assert actual == expected, (actual.items() - expected.items(), expected.items() - actual.items())
print("11.2.1 local engine verified: build IDs, worker setup, halftime calls and 44 database layouts")
