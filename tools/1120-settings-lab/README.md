# 11.2 settings observer

This read-only tool is for a disposable, rooted laboratory phone. It is not
part of the Android app and cannot read a normal unrooted phone's game memory.
It checks the pinned 11.2.0 engine build ID before following the bounded
settings-task vectors, and records only sampled state, counts, flags, and
indexes. Sampling is asynchronous, so a row may reflect an intermediate
state; a correlation alone does not identify a gameplay event.

Build for Android arm64 with the NDK compiler, copy it into the lab guest, and
run `observe_settings_vectors --selftest` before using it. To observe a running
process, invoke `observe_settings_vectors PID SECONDS` with sufficient read
access to `/proc/PID/mem` and redirect its output to a private file. Runtime is
bounded to 900 seconds. It only opens target memory read-only.

The observer strips Android ARM64's top-byte pointer tags when accessing
`/proc/PID/mem`. The first experimental recording omitted this, so its bot-side
vector contents were unavailable and must not be used to infer that those
contents did not change.

`summarize_wire_window.py RECORDING START_MS END_MS` compares RX and TX rows
by receipt timestamp, route, length, and a hash of their payload, without
printing the payload. The window uses Unix milliseconds and includes receives
at the start but excludes those at the end. A captured TX only confirms that
the local socket accepted the datagram; the tool cannot prove delivery into a
game engine or detect loss before capture. Run its synthetic pairing test with
`python3 -m unittest discover -s tools/1120-settings-lab -p 'test_*.py'`.

`observe_match_queues.c` is a separate, read-only 2 Hz observer for the same
pinned build. It records selected command-frame and two slot counters without
recording input payloads. As the target runs without a shared lock, individual
rows may be inconsistent: confirm findings across repeated rows and both sides.
Its `--selftest` exercises the interpreted pending-mask calculation.

`idle_resume_probe.py` and `one_movement_probe.py` are opt-in scripts for the
disposable phone, not PeerLink features. The former sends one game-side motion
only after a sustained queue wait and a visible match clock. The latter sends
one game-side motion during a bounded, advancing-clock window. Both stop rather
than send an input when their checks fail. They rely on the lab's existing OCR
and ADB setup and are not intended for a user's phone.

The pack-comparison tools estimate a potential delta without transferring
asset contents. `sample_pack_windows.py` writes SHA-256 fingerprints of 2,048
evenly spaced 4 KiB windows; `compare_pack_samples.cpp` finds exact matching
windows at arbitrary offsets in the old file. `index_pack_blocks.py` writes a
64 KiB block fingerprint index for an old file, and `estimate_pack_delta.cpp`
finds SHA-verified old blocks in the new file. The latter prints an estimate of
the remaining literal bytes, not an actual patch. The tools require a C++17
compiler and OpenSSL and accept only files supplied explicitly on the command
line. Verify source-file hashes separately before drawing conclusions.
