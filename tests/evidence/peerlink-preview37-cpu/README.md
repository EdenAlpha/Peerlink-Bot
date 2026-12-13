# PeerLink Preview 37 CPU measurements

**The final build used 1.7% less bot CPU time per match frame than Preview 36 in the opening sample.** In a separate comparison using the same Preview 37 APK, enabling **Lighter bot graphics** reduced the measured cost by 5.2%. Each configuration ran once, and the workload varied. A physical phone running eFootball alongside PeerLink can behave differently.

## How much CPU did the bot use?

Two bots played each other on one four-core Android 15 ARM64 GitHub runner. The numbers below cover the measured bot process alone. A reading of 0.56 means all its threads together ran for about 560 milliseconds each second, spread across whichever cores Android chose.

| Portion of the longer Preview 37 run | Seconds | Main thread | All other threads | Total cores |
|---|---:|---:|---:|---:|
| First comparison window | 49.5 | 0.217 | 0.302 | 0.519 |
| All intervals with both bots in the play phase at both ends | 266.5 | 0.219 | 0.341 | 0.560 |
| Halftime intervals | 62.0 | 0.206 | 0.218 | 0.425 |
| Whole measurement including transitions | 350.5 | 0.218 | 0.314 | 0.532 |

[Whole run](whole-run.csv) covers 186,400 CPU milliseconds over 350,500 elapsed milliseconds. The main thread used 76,509 CPU milliseconds. Phase 17 means both bots reported the play phase. This can include stoppages. Phase 21 means halftime. Other codes include transitions. Rows are consecutive samples, with the elapsed time since the first sample in the last column. The opening window is part of the play phase. Column totals are rounded independently.

## What changed

The bot retains one match worker and the rest timer from the earlier preview. On the headless 11.2 preview, the new option requests single-threaded rendering, keeps pitch drawing off through brief interruptions in input readiness, and pauses the bot's hidden movie playback during controllable play. It releases the pause for breaks. These changes apply to the bot's private engine. The user's installed game, simulation rate, player controls and physics are unchanged.

| Opening comparison | Preview 36 | Preview 37 off | Preview 37 on |
|---|---:|---:|---:|
| CPU milliseconds per match frame | 19.62 | 20.35 | 19.29 |
| Average cores | 0.526 | 0.543 | 0.519 |
| Main thread CPU milliseconds per frame | 5.81 | 6.38 | 8.06 |
| Worker thread CPU milliseconds per frame | 5.67 | 5.27 | 6.42 |
| Movie-related threads CPU milliseconds per frame | 2.66 | 2.77 | 1.04 |
| Separate render threads CPU milliseconds per frame | 1.35 | 1.47 | 0.00 |
| Main thread queued milliseconds per frame | 0.090 | 0.120 | 0.071 |
| Bot thread scheduling turns per second | 5,244 | 5,339 | 3,178 |
| Match frames advanced per second | 26.81 | 26.68 | 26.92 |
| Reference bot CPU milliseconds per frame | 24.97 | 25.73 | 27.83 |

Compared with the same APK with lighter graphics off, movie-related CPU fell 62.4%. The main thread and the worker used more time. Some rendering can move onto the main thread even when the separate rendering threads disappear. Queued time is the time the main thread was ready for CPU and had to wait. It excludes intentional sleep. A change of 0.049 milliseconds per match frame here gives little information about jitter on a busy handset.

The reference bot used 8.2% more CPU per frame in the on run than in the off run. Its configuration stayed fixed. The bots made different decisions, and host conditions can vary. These are individual observations. Neither comparison establishes a reliable improvement in visible performance.

## Where CPU rose

At about 148 seconds the bot restored pitch drawing and hidden video. From 149 to 177 seconds its measured CPU averaged 0.728 of a core, up from 0.529 over seconds 5 to 145. Eight of the eleven over-budget engine updates in the longer run occurred during those 28 seconds. The movie threads consumed around 0.29 of a core in two samples there. After playback paused again, their cost stayed above the opening level. The overlap does not establish that the video work caused the late updates.

Both bots reached frame 6,133 at halftime. Play resumed after about 63 seconds. The test ended 900 match frames later, at frame 7,033 on both sides. All 260 comparisons at 27-frame intervals agreed, including 33 after halftime. The final off control passed all 69 comparisons. This was a partial second half. The test did not measure a visible eFootball client or reproduce every possible celebration.

## Reproducing the numbers

- [Summary of all seven runs](comparison.csv) gives the opening CPU measurements and whole-run check counts. The comparison uses play samples between seconds 4 and 54 and the nearest process counters. Each selected window spans 49.5 or 50 seconds. Match progress is interpolated at the boundaries. The match frame rate measures simulation progress separately from the engine update count and screen refresh rate.
- [Preview 36](preview36.csv), [Preview 37 off](final-off.csv) and [Preview 37 on](preview37.csv) show cumulative CPU counters. Divide the final process CPU milliseconds by elapsed milliseconds for the average cores or by frame progress for the per-frame cost. Process CPU comes from process accounting. Thread groups use scheduler counters matched by thread ID, name and creation time. The worker column tracks the thread named Thread-5. The movie group includes CriMana and CRI Server Mana. Unlisted threads contribute to the total.
- [Longer run by second](room-seconds.csv) shows successive complete measurement intervals. Video state is the last reported playback event. The engine counters in the summary also include the first eligible sample. [Longer run in short windows](intervals.csv) uses the nearest samples within successive ten-second periods. Small gaps between windows and partial edges are excluded. Use the whole-run file for totals.
- Earlier engineering trials used a [timer and graphics off control](both-off.csv), [initial movie pause](movie-trial.csv), [graphics off control](graphics-off.csv) and [combined trial](combined-trial.csv). The combined trial measured 16.05 ms against 23.22 ms with both changes off, a 30.9% difference. It used a temporary test setting. The release APK used 19.29 ms, so the earlier result should not be used as a release estimate or added to another percentage.

The default preview enables **Lighter bot graphics** when **One match worker** and **Skip bot pitch drawing** are on. Turn off **Lighter bot graphics** and start a new room to use the earlier graphics path.

[Application source](https://github.com/EdenAlpha/Peerlink-Bot/commit/a6c800ddedf7dacec9e33dde0d44a8a19f715990)

APK SHA-256 `9f18e0e399df3e5c3cab67c67f4513d7e376f8375ece885733eed6cda46bdaf7`
