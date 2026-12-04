#!/usr/bin/env python3
"""Attach the pinned, read-only halftime observer to disposable lab engines."""
import argparse
import json
from pathlib import Path
import time

import frida

parser = argparse.ArgumentParser()
parser.add_argument('--source', type=Path, required=True)
parser.add_argument('--remote', default='127.0.0.1:27042')
parser.add_argument('--seconds', type=int, default=900)
args = parser.parse_args()
if not 10 <= args.seconds <= 1800:
    parser.error('--seconds must be between 10 and 1800')
source = args.source.read_text()
device = frida.get_device_manager().add_remote_device(args.remote)
names = {'PeerLink', 'com.peerlink.app.enginetest', 'com.peerlink.app.enginetest:botengine'}
sessions = {}
print('Halftime observer ready.', flush=True)
end = time.monotonic() + args.seconds
while time.monotonic() < end:
    for process in device.enumerate_processes():
        if process.name not in names or process.pid in sessions:
            continue
        try:
            session = device.attach(process.pid)
            script = session.create_script(source)

            def message(value, _data, name=process.name, pid=process.pid):
                if value.get('type') == 'send':
                    print(json.dumps({'process': name, 'pid': pid, **value['payload']}, sort_keys=True), flush=True)
                elif value.get('type') == 'error':
                    print(json.dumps({'process': name, 'pid': pid, 'kind': 'script-error',
                                      'error': value.get('description', '')}, sort_keys=True), flush=True)

            script.on('message', message)
            script.load()
            sessions[process.pid] = (session, script)
            print(json.dumps({'process': process.name, 'pid': process.pid, 'kind': 'watching'}), flush=True)
        except (frida.ProcessNotFoundError, frida.InvalidOperationError):
            continue
    time.sleep(0.25)
print('Halftime observer finished.', flush=True)
