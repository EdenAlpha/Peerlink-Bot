#!/usr/bin/env python3
"""Summarize recorded ferry observations without printing packet contents.

This reports packets seen at the local ferry. A successful TX row means the
local socket accepted the bytes; it does not prove the other game consumed
them or that no packet was lost before the ferry.
"""

import argparse
import collections
import csv
import hashlib
import json

POINTS = {
    "GAME_RX": ("game_to_bot", "rx"),
    "ENGINE_TX": ("game_to_bot", "tx"),
    "ENGINE_RX": ("bot_to_game", "rx"),
    "GAME_TX": ("bot_to_game", "tx"),
}


def summarize(path, start_ms, end_ms):
    if end_ms <= start_ms:
        raise ValueError("end must be later than start")
    groups = collections.defaultdict(lambda: {"rx": [], "tx": []})
    invalid = 0
    with open(path, newline="", encoding="utf-8") as source:
        rows = csv.DictReader(line for line in source if not line.startswith("#"))
        required = {"ts_ms", "elapsed_ns", "point", "route", "payload_len", "payload_hex", "rx_ns"}
        if not rows.fieldnames or not required.issubset(rows.fieldnames):
            raise ValueError("input is not a bot transport v2 recording")
        for row in rows:
            point = POINTS.get(row.get("point"))
            if point is None:
                continue
            try:
                wall = int(row["ts_ms"])
                elapsed = int(row["elapsed_ns"])
                receipt = int(row["rx_ns"])
                size = int(row["payload_len"])
                payload = bytes.fromhex(row["payload_hex"])
                if size != len(payload):
                    raise ValueError("payload length mismatch")
            except (KeyError, TypeError, ValueError):
                invalid += 1
                continue
            if not start_ms - 5000 <= wall < end_ms + 5000:
                continue
            direction, stage = point
            key = (direction, receipt, row["route"], size, hashlib.sha256(payload).digest())
            groups[key][stage].append((wall, elapsed))

    result = {name: {"received": 0, "paired_local_sends": 0, "without_captured_send": 0,
                     "median_forward_ms": None, "p95_forward_ms": None, "max_forward_ms": None}
              for name in ("game_to_bot", "bot_to_game")}
    durations = collections.defaultdict(list)
    for (direction, _, _, _, _), observations in groups.items():
        receives = sorted(observations["rx"], key=lambda value: value[1])
        sends = sorted(observations["tx"], key=lambda value: value[1])
        index = 0
        for wall, elapsed in receives:
            while index < len(sends) and sends[index][1] < elapsed:
                index += 1
            send = sends[index] if index < len(sends) else None
            if send is not None:
                index += 1
            if not start_ms <= wall < end_ms:
                continue
            entry = result[direction]
            entry["received"] += 1
            if send is None:
                entry["without_captured_send"] += 1
            else:
                entry["paired_local_sends"] += 1
                durations[direction].append((send[1] - elapsed) / 1_000_000)
    for direction, values in durations.items():
        values.sort()
        result[direction]["median_forward_ms"] = round(values[(len(values) - 1) // 2], 3)
        result[direction]["p95_forward_ms"] = round(values[int((len(values) - 1) * 0.95)], 3)
        result[direction]["max_forward_ms"] = round(values[-1], 3)
    return {"window_start_ms": start_ms, "window_end_ms": end_ms,
            "invalid_rows": invalid, "directions": result,
            "limitation": "TX is local socket acceptance; capture may omit packets outside the ferry."}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("recording")
    parser.add_argument("start_ms", type=int)
    parser.add_argument("end_ms", type=int)
    args = parser.parse_args()
    print(json.dumps(summarize(args.recording, args.start_ms, args.end_ms), indent=2))


if __name__ == "__main__":
    main()
