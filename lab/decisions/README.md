# PeerLink football decisions

This experiment separates PeerLink’s own tactical code from the software that runs the match. It answers a narrow question. Given a fresh view of the field, can a small library recommend the same move as the original planner?

The library has no renderer, audio, game assets, network stack, background loop or thread pool. A host calls it when a new decision is needed. It does **not** supply a second player to an online room. A compatible host still has to supply the field, run the match, confirm actions and keep both players in sync. The Wi-Fi app does not include this experiment.

## Changes

* Check the forward lane first. When its score beats the best possible score for another lane, skip that lane’s defender calculations. On a tie, prefer the same lane as the original code.
* Avoid a second scan of the lineups when the selected player and possession are already known.
* Keep the existing tactics, including defending, through passes, shot selection and predicting interceptions. Ignore repeated frames and older frames before decoding. Return neutral advice at a detected goal or a defending free kick.

## Caller contract

Create one `com.peerlink.app.bot.DecisionCore` per side, call it serially, and call `reset()` before reusing it for a new timeline, side, or match. For each sample, call `decide(snapshot)` with a trusted 56-element Kotlin IntArray. The caller can reuse the array after the method returns. No background thread retains it. The frame numbers must be the host's simulation frame numbers because motion estimates use frame differences.

| Index | Value |
|---|---|
| 0 | Positive simulation frame, increasing within a timeline |
| 1 | Side 0 or 1 |
| 2 | Selected player on that side, or −1 when missing |
| 3 | Carrier, −1 for loose ball or −2 for an uncertain reading |
| 4–5 | Own and opposing keeper IDs, or −1 |
| 6–8 | Ball X, Z and height in millimetres |
| 9–10 | Ball X and Z velocity in millimetres per second |
| 11 | Defending a free kick, 1 for yes or 0 for no |
| 12–55 | X and Z in millimetres for each of 22 players in order. Indices 0–10 are side 0 and 11–21 are side 1. Use Int.MIN_VALUE for a missing position. |

The result gives two steering axes, a sprint flag, optional action and intended receiver. The action can be PASS, THROUGH, SHOOT, CLEAR, PRESS or SWITCH. A null result carries no new advice. The caller must release stale actions and handle timing, cooldowns, menus, halftime and match end. The library provides no input-injection mechanism. A neutral result has zero steering, no sprint and no action.

## Reproduce the tests

Use JDK 21 and set GRADLE_HOME to an unpacked Gradle 8.11.1 distribution. The script uses its bundled Kotlin 2.0.20 compiler and JUnit 4. Set ANDROID_HOME to an SDK with build tools 35.0.0 and platform android-36 for Android checks. Nothing is downloaded. The ZIP contains reference/BotPlay.kt. A Git checkout reads the same source from commit 90e25876dd724c283483dc55c24cd05114fff579.

Run these commands at the repository or extracted ZIP root.

```bash
bash lab/decisions/check.sh
bash lab/decisions/android/build.sh
ANDROID_SERIAL=emulator-5580 bash lab/decisions/android/run.sh
```

The last command uses an already running local Android emulator. Set ANDROID_SERIAL to its actual serial. The script places only the replay code and cases in a temporary directory on that emulator and removes them after testing. It does not install an app or log in.

By default the cases use generated data. To seed some of them with layouts in your own PeerLink diagnostic files, run the following before building and running the Android test.

```bash
python3 lab/decisions/read_layouts.py path/to/peerlink_match_*.zip > layouts.csv
bash lab/decisions/check.sh layouts.csv
```

The reader retains only complete player coordinates within the field bounds with the two presumed keepers on opposite ends. It rounds to millimetres and deduplicates. The other inputs and subsequent movements are generated. Keep the input files and the generated replay fixture private.

## What the tests check

* The original planner is compiled into a separate test package. It supplies the expected action, steering bits, sprint flag and receiver. The wrapper has additional tests for duplicate frames, resets, malformed headers, free kicks and goals.
* The lookup counter wraps a list in the test process only. It counts player reads, including the previous snapshot, without changing the production planner. A percentage decrease here measures a specific operation, not a percentage decrease in CPU.
* The Android comparator reads each expected result generated on the JVM. The timed part then reuses the first 4,096 in-memory inputs for seven blocks after warmup. Only the caller thread is measured. Parsing the test fixture and rendering a game are outside the measurement.
* No complete simulation, asset loading, network traffic or matchmaking is exercised. A live improvement needs a controlled comparison of total CPU per advancing match frame, late simulation steps and match-state agreement through full time on an appropriate test device.

For a comparison that alternates which version runs first, use the paired driver after the main checks. Both versions run in one process on one thread. Each pair processes the same inputs, then the next pair uses a new batch. The original and revised builds share one wrapper so the difference being tested is the planning code. The separate replay above performs the bit-by-bit check. The timed comparison checks a combined output value per batch.

```bash
bash lab/decisions/android/paired.sh
ANDROID_SERIAL=emulator-5580 bash lab/decisions/android/run.sh paired > paired.csv
python3 lab/decisions/summary.py paired.csv
```
