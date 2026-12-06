#!/usr/bin/env python3
"""Record hashes of evenly spaced 4 KiB windows; do not export pack bytes."""
import hashlib
import os
import struct
import sys

COUNT = 2048
BLOCK = 4096
MASK = (1 << 64) - 1

def main(source, target):
    size = os.path.getsize(source)
    if size < BLOCK:
        raise ValueError('Source is shorter than one sample window')
    with open(source, 'rb') as src, open(target, 'wb') as dst:
        for index in range(COUNT):
            offset = (size - BLOCK) * index // (COUNT - 1)
            src.seek(offset)
            data = src.read(BLOCK)
            if len(data) != BLOCK:
                raise ValueError('Incomplete sample window')
            anchor = 0
            for byte in data[:64]:
                anchor = (anchor * 257 + byte) & MASK
            dst.write(struct.pack('<QQ32s', offset, anchor, hashlib.sha256(data).digest()))
    return COUNT

if __name__ == '__main__':
    if len(sys.argv) != 3:
        raise SystemExit('usage: sample_pack_windows.py NEW_FILE SAMPLE_FILE')
    print(f'Sampled windows: {main(sys.argv[1], sys.argv[2])}')
