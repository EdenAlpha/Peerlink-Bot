# PeerLink decision test

**The controller can make the same recommendations on its own. A live opponent still needs a source of match state and a compatible simulation.** No online match was played and the Wi-Fi release was unchanged.

## Checked on Android 15

| Measurement | Result |
|---|---:|
| Kotlin library without its standard runtime | 41,538 bytes |
| Android DEX before shrinking, excluding Kotlin runtime | 42,440 bytes |
| R8 DEX including the offline checker and required Kotlin code | 33,680 bytes |
| Unit tests on the JVM | 43 passed |
| Recommendations matching the original planner running on the JVM | 32,768 of 32,768 on the Android emulator |
| Player lookups in the separate open-play test | 4,971,536 down to 3,825,138 |
| Mean test-thread CPU per decision in paired Android batches | 0.421 ms original and 0.405 ms revised |

The program only calculates what move it recommends. At ten decisions per second, 0.405 milliseconds each would add up to about four milliseconds of thread CPU per second in this emulator. That excludes producing the inputs and running a football game. The library size is a file size and does not measure RAM.

The reference is PeerLink’s BotPlay.kt at 90e25876dd724c283483dc55c24cd05114fff579. The original and revised planners used the same wrapper for the timing comparison. The test included 13,329 passes, 335 through balls, 1,800 shots, 432 clearances, 21 presses, 8,001 switches, 5,309 sprint decisions and 3,541 other movement or wait decisions. The reference and Android outputs agreed on movement coordinates, sprint, action and receiver. This checks consistent decisions. It cannot establish whether a pass succeeds in a live match.

## Evidence limits

The recorded positions gave 20 distinct usable layouts before rounding, 19 after converting to millimetres. The test mixed these layouts with generated formations, ball positions, possession and movement. Complete player positions are sparse in the exports, so these cases cannot reconstruct a continuous match. Input data stays out of the source backup.

The Android 15 x86-64 software emulator was still starting Android services. The two versions alternated which went first across 16 pairs of 2,048 decisions each. The revision used 3.76% less test-thread CPU in total, winning 9 of 16 batches. It used 8.38% less in the half where the original ran first and 1.24% more in the other half. Variability and workload differences across blocks make this inconclusive. Use the paired measurements instead of the larger difference observed in two separate test processes. Neither number measures full-game performance or predicts a specific phone.

The more reliable change is 23.06% fewer player lookups in the test. This measures an operation count, not total CPU or battery savings. The source includes the paired timings and a summary script. No replay requires a game login.

A live integration would require a supported host to supply current positions and run the synchronized simulation. With PeerLink’s existing flow those positions come from the second engine. The new library alone cannot replace it.
