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

The read-only checks below validate the observer's reject behavior and pin its
assumptions to a game ELF. They do not establish that the captured values
explain a failure, prove a fix, or exercise a stock opponent.

```
node tests/native/verify_halftime_observer_1120.js
python tests/native/verify_halftime_observer_1120.py /path/to/libUE4-11.2.0.so
```
