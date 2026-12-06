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
