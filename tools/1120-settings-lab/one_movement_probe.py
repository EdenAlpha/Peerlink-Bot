#!/usr/bin/env python3
"""Send one guarded movement in a disposable-phone inactivity experiment."""
import csv
import os
import subprocess
import sys
import time
from pathlib import Path

ADB = ['adb', '-s', '127.0.0.1:15557']
WORK = Path('/tmp/peerlink-1120-review/one-control-queues')
sys.path.insert(0, '/tmp/peerlink-1120-review/clock-controls')
from peerlink_clock_ocr import read_clock

def adb(*args):
    return subprocess.run(ADB + list(args), stdout=subprocess.PIPE,
                          stderr=subprocess.DEVNULL, timeout=8, check=True).stdout

def in_test_window(clock, frame):
    if clock is None or frame < 500:
        return False
    seconds = clock[0] * 60 + clock[1]
    # Bound an OCR reading against the engine frame; a wrong minute digit can
    # otherwise appear to jump the clock forward by several minutes.
    return 300 <= seconds <= 480 and frame * .30 - 90 <= seconds <= frame * .75 + 90

def main():
    os.umask(0o077)
    start = time.monotonic()
    last_status = start
    while time.monotonic() - start < 300:
        try:
            with (WORK / 'bot.csv').open() as f:
                rows = list(csv.DictReader(f))
            valid = [r for r in rows[-12:] if r['valid'] == '1' and r['frame'].isdigit()]
            if len(valid) < 4 or int(valid[-1]['frame']) <= int(valid[0]['frame']) or int(valid[-1]['frame']) < 500:
                time.sleep(2); continue
            screen = WORK / 'one-control-before.png'
            screen.write_bytes(adb('exec-out', 'screencap', '-p'))
            clock = read_clock(screen)
            now = time.monotonic()
            if now - last_status >= 10:
                print(f'Observed clock={clock} frame={valid[-1]["frame"]}.', flush=True)
                last_status = now
            if in_test_window(clock, int(valid[-1]['frame'])):
                command = ('run-as com.peerlink.app.enginetest sh -c '
                           '"f=\\$(ls -t files/engine-events/*.log | head -1); tail -180 \\\"\\$f\\\""')
                events = adb('shell', command).decode('utf-8', errors='replace')
                goals = [line for line in events.splitlines() if 'BOT_GOAL_INPUT' in line]
                if 'FIRST_NATIVE_FAILURE' in events or (goals and 'paused=true' in goals[-1]):
                    print('Goal sequence or failure observed; no control sent.', flush=True)
                    return 1
                print(f'At {int(time.time()*1000)} game clock {clock[0]}:{clock[1]:02d}, frame {valid[-1]["frame"]}, sending one movement.', flush=True)
                adb('shell', 'input', 'swipe', '80', '270', '115', '245', '500')
                print(f'Control ended at {int(time.time()*1000)}; no further controls.', flush=True)
                return 0
        except (OSError, subprocess.SubprocessError, ValueError, KeyError):
            pass
        time.sleep(2)
    print('No confirmed safe clock window; no control sent.', flush=True)
    return 1

if __name__ == '__main__':
    raise SystemExit(main())
