"""Read only field positions saved by PeerLink. No network or external dependencies."""
import math
from pathlib import Path
import re
import struct
import sys
from zipfile import ZipFile

def layouts(path):
    with ZipFile(path) as z:
        for file in z.infolist():
            if not file.filename.startswith('engine_events/') or file.file_size > 25_000_000:
                continue
            with z.open(file) as events:
                for line in events:
                    if b'playerPositionBits=' not in line:
                        continue
                    match = re.search(rb'players=22 playerPositionBits=\[([0-9,]+)\]', line)
                    if not match:
                        continue
                    values = match[1].split(b',')
                    if len(values) != 66 or any(len(v) > 10 or not v or int(v) > 0xffffffff for v in values):
                        continue
                    xyz = struct.unpack('<66f', struct.pack('<66I', *map(int, values)))
                    xs, zs = xyz[::3], xyz[2::3]
                    if not all(math.isfinite(x) and abs(x) < 55 for x in xs):
                        continue
                    if not all(math.isfinite(z) and abs(z) < 36 for z in zs):
                        continue
                    if abs(xs[0]) < 25 or abs(xs[11]) < 25 or xs[0] * xs[11] >= 0:
                        continue
                    yield tuple(round(v * 1000) for pair in zip(xs, zs) for v in pair)

if __name__ == '__main__':
    for row in sorted({row for arg in sys.argv[1:] for row in layouts(Path(arg))}):
        print(','.join(map(str, row)))
