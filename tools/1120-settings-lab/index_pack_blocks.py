#!/usr/bin/env python3
"""Build a non-content 64 KiB block index for an offline delta estimate."""
import hashlib
import struct
import sys

BLOCK = 65536
MASK = (1 << 64) - 1

def main(source, target):
    count = 0
    with open(source, 'rb') as src, open(target, 'wb') as dst:
        while True:
            data = src.read(BLOCK)
            if len(data) != BLOCK:
                break
            anchor = 0
            for byte in data[:64]:
                anchor = (anchor * 257 + byte) & MASK
            dst.write(struct.pack('<Q32s', anchor, hashlib.sha256(data).digest()))
            count += 1
    return count

if __name__ == '__main__':
    if len(sys.argv) != 3:
        raise SystemExit('usage: index_pack_blocks.py OLD_FILE INDEX_FILE')
    print(f'Indexed full blocks: {main(sys.argv[1], sys.argv[2])}')
