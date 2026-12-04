# Pinned 11.2 halftime observation

`observe-11.2.js` is a passive Frida observer for the isolated test engines.
It verifies the game build ID and instruction signatures before attaching;
it records phase changes, the phase-21 handler's observed subphase and scalar
flags, and bounded event identifiers. It never sends controller input or
writes match state. Observing the game can still affect scheduling.

The observer also records calls to one verified gate-update function and
both direct and nested event identifiers. The gate controls only one branch
of the halftime routine: the earlier failure did not establish that the bot
entered that branch or that a missing event caused the stall.
`observe-subphase-11.2.js` independently records calls to the original
subphase setter, including transitions too brief for a periodic snapshot.
`observe-producer-11.2.js` observes one separately verified signal producer,
its dispatcher and event helper; it records whether an event destination was
present but does not include the destination, session, or packet data.
`observe-signal-factory-11.2.js` passively watches the constructor and two
factory wrappers associated with another potential sender. A missing call in
this lab does not prove the task should exist in a normal match.

`probe-gate-11.2.js` is a deliberately mutating experiment, separate from
the observers and from the Android application. It accepts only the exact
disposable `com.peerlink.app.enginetest` processes and the pinned engine. It
calls the original gate setter at most once per process, after the recorded
0x1050038 event observed after the halftime post scene, to test whether that blocked check alone is sufficient
for progress. This is not the game's natural sequence, a gameplay fix, or a
reason to enable the behavior in a release. Running with instrumentation can
alter timing; any apparent improvement still needs an unmodified-game test.
The probe verifies the original instructions before attaching and therefore
must run without a second observer hooking those same entry points; otherwise
it correctly rejects the modified instructions.

`probe-signal-11.2.js` is a separate, deliberately mutating experiment with
the same restrictions. It invokes one original game event sender after the
observed post-scene event and records delivery and the original gate setter.
This injects an event in a test and does not show that the game would normally
send it at that time. It is not an application fix.

The read-only checks below validate the observer's reject behavior and pin its
assumptions to a game ELF. They do not establish that the captured values
explain a failure, prove a fix, or exercise a stock opponent.

```
node tests/native/verify_halftime_observer_1120.js
python tests/native/verify_halftime_observer_1120.py /path/to/libUE4-11.2.0.so
```
