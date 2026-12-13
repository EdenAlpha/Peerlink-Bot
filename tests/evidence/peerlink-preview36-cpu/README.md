# PeerLink Preview 36 paired Android test

**The measured bot used 20.6% less CPU per match frame in two matched 49.5-second windows.** Most of the gain came from letting its main thread sleep longer before checking the clock. The effect on visible jitter on a physical phone is still unknown.

## What ran

Two PeerLink bots played each other on the same four-core Android 15 ARM64 GitHub runner. Each had its own test profile. The test used the 11.2 headless preview, the same APK and a verified single match worker on the measured bot. The longer run used **Rest between updates**. The follow-up run switched it off. The samples cover the same stage of play with different decisions and workloads.

| Measurement for the bot process | Off | On |
|---|---:|---:|
| CPU per match frame | 20.46 ms | 16.24 ms |
| Average cores in use | 0.550 | 0.437 |
| Main thread, including timing | 0.241 | 0.142 |
| All other threads | 0.309 | 0.296 |
| CPU spent managing update timing per second of update budget | 117.18 ms | 28.00 ms |
| Match frames advanced per second | 26.86 | 26.91 |
| Gaps longer than 1.5 update periods in the comparison window | 0 | 0 |

The timing routine used 76.1% less CPU. This measures CPU spent managing the clock. It does **not** measure time the thread spent queued for CPU. Match frame rate measures simulation progress. The test did not render a visible match or measure display FPS.

The timer preserves the engine's deadline and final clock check. It adapts how early to wake and temporarily returns to the original wait after a very late wake or repeated late wakes. The single-worker change alone gave inconsistent gains in earlier runs. That setting stayed constant for this comparison.

## Through halftime

Both processes reached frame 5,976 together, spent about 63 seconds at the break and reached frame 6,576 together. The test stopped there. All 243 checks at 27-frame intervals through frame 6,561 agreed, 22 of them after halftime. The shorter control passed all 69 checks through frame 1,863. Neither run logged a mismatch.

The longer run recorded 19 late wake-ups in 18,171 adjusted waits and no timer errors. Across the active recording there were six gaps exceeding 1.5 update periods. The largest was 35.2 ms. No sampled simulation step itself exceeded its budget. A step can start late and still finish quickly.

## How to read the measurements

- [Summary](comparison.csv) gives the comparison and full-run counts. The checks use the entire journal.
- [Timer off](timer-off-cpu.csv) and [timer on](timer-on-cpu.csv) show cumulative measurements from the first steady interval. The window selects active-play samples 4 to 54 seconds after automation starts, then uses the nearest process samples. Frame progress is interpolated at the sample boundaries.
- The final rows show 27,210 CPU milliseconds over 1,329.69 match frames with the timer off and 21,640 over 1,332.14 with it on. Divide CPU milliseconds by frames for cost per frame or by elapsed milliseconds for average cores. Total process CPU comes from Android process accounting. Main thread CPU comes from scheduler accounting.
- [Off](timer-off-seconds.csv) and [on](timer-on-seconds.csv) show per-interval counters between complete in-play samples. They exclude partial intervals at the edges. Timer totals accumulate from initialization. Timing cost is the sum of pacing CPU microseconds divided by the corresponding update budget, multiplied by 1,000.
- The enabled run averaged 16.71 ms per frame during seconds 4 to 218 of the first half. A separate earlier timer-off build measured 18.67 ms per frame in the opening comparison window, giving an approximately 13% difference against the 16.24 ms result. These observations illustrate variability. They do not establish a guaranteed saving.

This is a bot-to-bot test on a lightly loaded virtual phone. There was no foreground eFootball client, thermal load from a physical handset or full-time test. Neither a fix for halftime duration nor a zero-jitter result has been established.

[Source for the tested APK](https://github.com/EdenAlpha/Peerlink-Bot/commit/ca350d79b8380780c2676fb803955c6f7a773cb6)

APK SHA-256 `b395fb62c61587cd61d0b2c4e5f6e11cc3b3bb743cdad27db2a444d9bf8962fc`
