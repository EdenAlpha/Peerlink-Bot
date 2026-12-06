#!/usr/bin/env python3
"""One bounded, opt-in control input in a disposable-phone stall experiment."""
import csv
import io
import os
import re
import subprocess
import sys
import time
from pathlib import Path

ADB = ['adb', '-s', '127.0.0.1:15557']
WORK = Path('/tmp/peerlink-1120-review/idle-resume-queues')
sys.path.insert(0, '/tmp/peerlink-1120-review/clock-controls')
from peerlink_clock_ocr import read_clock

def adb(*args):
    return subprocess.run(ADB + list(args), stdout=subprocess.PIPE,
                          stderr=subprocess.DEVNULL, timeout=8, check=True).stdout

def tail():
    command = ('run-as com.peerlink.app.enginetest sh -c '
               '"f=\\$(ls -t files/engine-events/*.log | head -1); tail -180 \\\"\\$f\\\""')
    return adb('shell', command).decode('utf-8', errors='replace')

def stalled(rows):
    if not rows:
        return None
    try:
        end = rows[-1]
        frame, now = int(end['frame']), int(end['time_ms'])
        if frame < 400 or int(end['wait_mask']) != 2 or int(end['pending_mask']) != 2:
            return None
        if abs(time.time() * 1000 - now) > 4000:
            return None
        same = []
        for row in reversed(rows):
            if row['valid'] != '1' or int(row['frame']) != frame:
                break
            same.append(row)
        if len(same) < 12 or now - int(same[-1]['time_ms']) < 8000:
            return None
        return frame
    except (KeyError, ValueError):
        return None

def main():
    os.umask(0o077)
    started = time.monotonic()
    while time.monotonic() - started < 300:
        try:
            with (WORK / 'bot.csv').open() as f:
                rows = list(csv.DictReader(f))
            frame = stalled(rows)
            if frame is not None:
                events = tail()
                if 'FIRST_NATIVE_FAILURE' in events:
                    print('Native failure already occurred; no control sent.', flush=True)
                    return 1
                goal = [s for s in events.splitlines() if 'BOT_GOAL_INPUT' in s]
                if goal and 'paused=true' in goal[-1]:
                    print('Goal sequence active; no control sent.', flush=True)
                    return 1
                png = adb('exec-out', 'screencap', '-p')
                screen = WORK / 'before-resume-control.png'
                screen.write_bytes(png)
                clock = read_clock(screen)
                if clock is None:
                    print('No visible match clock; no control sent.', flush=True)
                    return 1
                print(f'At {int(time.time()*1000)} game clock {clock[0]}:{clock[1]:02d}, bot frame {frame} waited 8 seconds; sending one movement.', flush=True)
                adb('shell', 'input', 'swipe', '80', '270', '115', '245', '500')
                print(f'Control ended at {int(time.time()*1000)}.', flush=True)
                return 0
        except (OSError, subprocess.SubprocessError):
            pass
        time.sleep(1)
    print('No qualifying stall within the test window; no control sent.', flush=True)
    return 0

if __name__ == '__main__':
    raise SystemExit(main())
