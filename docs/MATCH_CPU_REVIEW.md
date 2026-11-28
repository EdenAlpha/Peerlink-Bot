# Where PeerLink lost time after kickoff

The 5.0.77 match on the Infinix reached kickoff and prepared a slowdown report 12.325 seconds later. Android’s counters for the bot’s main game thread cover 12.135 seconds around that opening. The thread ran for 1.887 seconds and spent 6.099 seconds ready to run, waiting for CPU. The counter adds up many waits. The recording contains no per-core timeline for those seconds, so it cannot identify which other thread ran in its place.

## What the phone measured

| Direct UDP forwarding, both directions | Earlier 5.0.76 match | Reported 5.0.77 match |
|---|---:|---:|
| Received and sent in the first 12.325 seconds | 670 | 613 |
| Took over 37 ms between receive and local send completion | 0 | 35 |
| 95th percentile | 2.63 ms | 39.14 ms |
| Longest | 25.31 ms | 150.58 ms |

All 35 slow transfers used less than 1 ms of CPU on the forwarding thread. The median was 0.53 ms. For 34, more than half the elapsed time was between entering and returning from the socket send. The longest spent 150.47 ms in that interval and used 0.58 ms of CPU over the entire transfer. A thread can be descheduled inside a system call or sleep waiting for the socket. These timestamps alone do not distinguish the two. A successful UDP send establishes that the local socket accepted the bytes. The destination can read them later.

All 33 recorded game-state comparisons agreed, including the eight before the report. Android recorded a bot low-memory exit roughly 43 seconds after the report. RAM pressure could have contributed to earlier waiting. The ordering rules out that later kill as the event that produced the report. The two match openings involved different phone conditions and do not establish a build-to-build regression by themselves.

## Code review of the time-critical path

| Finding | Change in 5.0.78 | Verification |
|---|---|---|
| Two low-priority native logging workers used 20 and 25 ms timers even while idle. | The log writer sleeps on its queue. The raw capture writer sleeps on an event that survives a notification arriving just before it blocks. Data, flush and shutdown each wake it. | Two independent two-second idle runs went from 171 and 173 wakeups across both workers to zero in both runs. Each version wrote all 613 captured datagrams through the raw writer with ten flushes, with zero reported drops or write errors. |
| The shipped debuggable APK compiled PeerLink's native packet code without optimization. | The ARM64 compile command now includes Clang `-O2` specifically for PeerLink's packet transport. | Checked the actual NDK compile command. The phone-level latency gain from this change has not been isolated. |
| After kickoff the host dispatched two adjacent native operations and waited on the same serial thread for each. | A successful live match poll now advances the engine and reads its state in one dispatch. Controller decisions and cleanup stay serialized on the service worker. | Startup and error paths still use their existing handling. No change to the network tick or input cadence. |
| A successful Android trace command can produce a file containing only metadata, particularly under CPU pressure. | A long runnable wait triggers one bounded 12-second scheduler recording when Prime is available. Export checks the actual CPU switch records and counts how often the bot's thread ran. | Under deliberate contention a four-second trial returned zero switches. The revised configuration captured 7,089 scheduling intervals on two emulated Android 15 cores. The two competing threads ran 505 and 497 times. The new reader also correctly identified the metadata-only recording. |

A separate test replayed the saved datagrams in both directions through PeerLink’s direct UDP path on a Linux host. All 6,492 datagrams arrived with the expected contents and order per direction. In two paced replays of the 613-packet opening on one host core with two competing workers, all arrived and the slowest local transfers were 3.98 and 2.06 ms respectively. These measurements cover PeerLink’s forwarding code. A full match with Android scheduling both apps on the Infinix remains the device-level check.

## Published techniques that fit this failure

- **Trace the reason for a wait.** Android’s Perfetto team combined scheduler events with targeted call stacks to track a 1.5 ms SystemUI stall to contention on an executor’s lock. Several threads queued behind it. On PeerLink, scheduler records can show whether the game thread and socket workers were runnable or sleeping and which threads ran on their eligible cores. A repeated sleeping interval may require a targeted stack sample to identify a particular lock. [Perfetto case study](https://perfetto.dev/docs/case-studies/scheduling-blockages) · [Android Simpleperf](https://android.googlesource.com/platform/system/extras/+/refs/heads/main/simpleperf/doc/README.md)
- **Give Android a real workload deadline.** In Unity’s Boat Attack demo, MediaTek combined thermal adaptation and Android Performance Hint sessions. Frame-rate standard deviation fell 25%, power fell 12%, and enabling hints alone reduced average render-thread time by almost 10%. A headless bot’s candidate would be an instrumented unit of simulation or controller work with an observed start, finish and deadline. A 37 ms packet cadence alone cannot supply those measurements. These are results on MediaTek’s test workload. [MediaTek and Unity results](https://developer.android.com/stories/games/mediatek-adpf) · [Performance Hint API](https://source.android.com/docs/core/perf/performance-hint-api)
- **Check how device and graphics settings change the result.** UNISOC reported a 28.1% frame-rate gain with 3.7% less power at medium settings in Lineage W. At high settings it recorded a larger frame-rate gain with increased power. This makes sustained temperature and core frequency worth measuring alongside scheduling. Briefly running faster can change what happens at halftime. [UNISOC case study](https://developer.android.com/stories/games/unisoc-adpf) · [Perfetto CPU frequency and idle states](https://perfetto.dev/docs/data-sources/cpu-freq)
- **Keep the measurement cheap.** Meta’s Profilo captured thousands of events per second and selectively enabled costlier data sources for regressions. For PeerLink, existing lightweight counters detect a stall. The short system trace has a 4 MiB file cap and also requests CPU frequency and memory-reclaim activity. Phones differ in which events they expose. An automatically triggered trace starts after the first measured wait and can capture the waits that follow. [Meta’s Profilo](https://engineering.fb.com/2018/03/13/android/profilo-understanding-app-performance-in-the-wild/) · [Android recording guidance](https://developer.android.com/topic/performance/tracing/profiling-manager/how-to-capture)
- **Measure time lost to memory pressure.** Linux PSI measures time that work stalls under resource pressure. Reclaim, major faults and swap-in activity at the same time as a packet gap are more informative than a standalone free-RAM number. Profile-guided compilation is a further option for PeerLink-owned functions if real match samples show CPU time concentrated in them. [Linux PSI](https://docs.kernel.org/accounting/psi.html) · [Android NDK profile-guided optimization](https://developer.android.com/ndk/guides/pgo)

## What would verify the improvement on this phone

Use the usual **Clear RAM and create room** button with Prime active. A normal diagnostics export includes the observed game-thread CPU allowance, its last CPU and Android’s thermal status if a qualifying wait occurs. When the Android scheduler recording is available it also includes the trace and a coverage report. Compare the same kickoff window and the final five seconds across matches. Look for fewer 37 ms misses, less runnable waiting and sustained play past the original slowdown. If the socket worker was sleeping, inspect the wait location. If it was runnable, inspect the other threads on its eligible cores. These findings lead to different fixes.

## The 5.0.78 match on the same Infinix

Repeated jitter began 4 minutes 24 seconds after kickoff. At 4 minutes 50 seconds the bot prepared a slowdown report. Every one of the 297 recorded game-state checks agreed, including all 266 up to the report. PeerLink requested that the bot stop 49 seconds after the report.

| Period | Direct packets forwarded | Forwards over 37 ms | Longest forward |
|---|---:|---:|---:|
| First four minutes | 13,148 | 1 | 42.9 ms |
| Following 20 seconds | 1,096 | 0 | 5.0 ms |
| Last 30 seconds before the report | 1,532 | 72 | 213.0 ms |
| Last five seconds of those 30 | 211 | 26 | 213.0 ms |

The longest forward used 0.34 ms of CPU on its sending thread. Both directions experienced delays above 200 ms. The bot’s game thread separately spent 10.38 seconds ready and waiting for CPU during a 28.68-second interval in the final 30 seconds. Android refused a scheduler recording because all five tracing slots for the shell user were occupied. This export identifies the delays in the local forwarding path. It cannot attribute a given socket wait to a particular competing thread or blocked operation.

In 5.0.79, the capture writer reads the Linux scheduler counter of the thread that sent the packet. It does this after forwarding, during a five-second window opened by a late packet in that direction. The export identifies the packet, the smallest time it can attribute to runnable waiting and the smallest time it can attribute to other off-CPU waiting. These estimates allow for delays in the writer itself. The export flags missing readings and skips work if the writer falls behind. The system-wide trace now targets three qualifying game-thread waits within five seconds. With this match’s timestamps, that trigger fired 4 minutes 26 seconds after kickoff. [Linux scheduler statistics](https://docs.kernel.org/scheduler/sched-stats.html)

## Two slowdown reports from 5.0.79

| From first recorded kickoff input to slowdown report | Completed local forwards during play | Above 37 ms | Longest forward | Sender CPU in that forward |
|---|---:|---:|---:|---:|
| 11.53 seconds | 504 | 48 | 369.94 ms | 0.72 ms |
| 5 minutes 46.68 seconds | 18,880 | 28 | 236.67 ms | 0.78 ms |

Every recorded game-state comparison agreed. Each direct receipt in the play windows had a matching local send with identical payload. The longer match had one forward above 37 ms in its first five minutes and 26 in its final ten seconds. The sender counters place at least 138.5 ms and 100.5 ms of the two longest forwards, respectively, off CPU for reasons other than waiting in the runnable queue. Separate late forwards showed runnable CPU delays. The kernel wait site and time of consumption by the receiving game are unknown.

Both attempts started the system recorder on simulation-thread CPU pressure. The longer attempt did so roughly five minutes before the forwarding burst. An immediate second Perfetto session check failed and PeerLink requested a stop. Both system trace files were empty.

In 5.0.80 the background capture writer requests a twelve-second recording after two direct forwards take over 37 ms within one second during play. A stale writer backlog cannot trigger it. If Prime or a tracing slot is temporarily unavailable, one later burst can retry after fifteen seconds. After Perfetto accepts the detached short session, the app checks actual scheduler events at save time. The export can include short traces from both attempts. The recording also requests kernel blocked-reason events on devices that expose them. Replaying the two recorded timing streams triggered at 2.898 and 337.725 seconds after kickoff. An Android 15 emulator recorded 7,317 scheduler switches with this configuration.

A delayed controller-state read in the long match took 687 ms. The bot now timestamps the returned state and successful input separately, so time spent waiting for that read no longer ages the new input. The packet measurements still require a device trace to identify the cause of the longest off-CPU waits.
