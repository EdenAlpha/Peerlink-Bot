#!/usr/bin/env python3
"""Fetch only the 11.2.1 Android code APKs for an isolated host startup probe.

The game data packs are intentionally excluded, so this installation cannot be
used as evidence of a working login, match, or complete game installation.
"""
import argparse
import io
import struct
import sys
import urllib.parse
import urllib.request
import zipfile
import zlib
from pathlib import Path

ARCHIVE_SIZE = 875766319
NAMES = {
    "jp.konami.pesam.apk": 30_000_000,
    "config.arm64_v8a.apk": 70_000_000,
    "config.en.apk": 1_000_000,
    "config.xxxhdpi.apk": 1_000_000,
}
BASE_DATA = {
    "assets/UE4CommandLine.txt", "assets/dexopt/baseline.prof", "assets/dexopt/baseline.profm",
    "res/raw/com_android_billingclient_heterodyne_info", "res/raw/com_android_billingclient_registration_info.binarypb",
    "res/raw/firebase_common_keep.xml", "res/raw/firebase_crashlytics_keep.xml", "res/raw/keep_cronet_api.xml",
}
AUDIO_SUFFIXES = (".mp3", ".ogg", ".wav", ".m4a", ".aac", ".flac", ".mid", ".opus", ".wma")
CHUNK = 4 * 1024 * 1024


class RemoteRange(io.RawIOBase):
    def __init__(self, url, length, start=0):
        self.url, self.length, self.start, self.offset = url, length, start, 0

    def readable(self): return True
    def seekable(self): return True
    def tell(self): return self.offset

    def seek(self, position, whence=0):
        self.offset = position if whence == 0 else self.offset + position if whence == 1 else self.length + position
        if self.offset < 0: raise ValueError("invalid archive offset")
        return self.offset

    def read(self, count=-1):
        if count < 0: count = self.length - self.offset
        count = min(count, self.length - self.offset)
        if count <= 0: return b""
        if count > CHUNK: raise ValueError("archive read exceeds chunk limit")
        first = self.start + self.offset
        last = first + count - 1
        headers = {"Range": f"bytes={first}-{last}", "User-Agent": "Mozilla/5.0", "Accept-Encoding": "identity"}
        with urllib.request.urlopen(urllib.request.Request(self.url, headers=headers), timeout=90) as response:
            expected = f"bytes {first}-{last}/{ARCHIVE_SIZE}"
            if response.status != 206 or response.headers.get("Content-Range") != expected:
                raise ValueError("archive server did not honor the requested range")
            data = response.read(count + 1)
        if len(data) != count: raise ValueError("incomplete archive range")
        self.offset += count
        return data


def member_offset(archive, info):
    archive.seek(info.header_offset)
    raw = archive.read(30)
    if len(raw) != 30: raise ValueError("short zip header")
    header = struct.unpack("<IHHHHHIIIHH", raw)
    if header[0] != 0x04034B50 or info.compress_type != zipfile.ZIP_STORED:
        raise ValueError("unexpected archive layout")
    return info.header_offset + 30 + header[-2] + header[-1]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("output", type=Path)
    parser.add_argument("--metadata-only", action="store_true")
    args = parser.parse_args()
    url = sys.stdin.readline().strip()
    parsed = urllib.parse.urlsplit(url)
    query = urllib.parse.parse_qs(parsed.query)
    if (parsed.scheme != "https" or parsed.hostname != "data.winudf.com" or
        not parsed.path.startswith("/XAPK/") or query.get("package_name") != ["jp.konami.pesam"] or
        query.get("full_size") != [str(ARCHIVE_SIZE)] or
        not any("11.2.1" in s for s in query.get("filename", []))):
        raise ValueError("unexpected game package URL")
    source = RemoteRange(url, ARCHIVE_SIZE)
    with zipfile.ZipFile(source) as outer:
        names = outer.namelist()
        if len(names) != len(set(names)): raise ValueError("duplicate package entry")
        entries = []
        for name, limit in NAMES.items():
            info = outer.getinfo(name)
            if info.file_size <= 0 or info.file_size > limit: raise ValueError("unexpected split size")
            start = member_offset(source, info)
            view = RemoteRange(url, info.file_size, start)
            with zipfile.ZipFile(view) as inner:
                members = inner.namelist()
                if len(members) != len(set(members)): raise ValueError("duplicate APK entry")
                if any(x.lower().endswith(AUDIO_SUFFIXES) for x in members): raise ValueError("unexpected audio entry")
                data = {x for x in members if x.startswith(("assets/", "res/raw/"))}
                if not data.issubset(BASE_DATA if name == "jp.konami.pesam.apk" else set()):
                    raise ValueError("unexpected APK data entry")
            entries.append((name, info, start))
        if args.metadata_only:
            print("Verified the four code/resource splits; game data packs excluded")
            return
        args.output.mkdir(parents=True, exist_ok=True)
        for name, info, start in entries:
            view = RemoteRange(url, info.file_size, start)
            crc, total = 0, 0
            with (args.output / name).open("xb") as out:
                while total < info.file_size:
                    data = view.read(min(CHUNK, info.file_size - total))
                    out.write(data)
                    crc = zlib.crc32(data, crc)
                    total += len(data)
            if crc != info.CRC: raise ValueError("downloaded APK checksum did not match")
        print("Downloaded the four code/resource splits; game data packs excluded")


if __name__ == "__main__":
    try:
        main()
    except Exception as error:
        detail = str(error) if isinstance(error, ValueError) else "request or file operation failed"
        print(f"Engine probe download failed: {type(error).__name__}: {detail}", file=sys.stderr)
        sys.exit(1)
