# 11.2 halftime observation

These are the isolated test scripts and filtered output from the 2026-12-04
cloud-phone run, preserved to support reproduction. They target the exact
11.2 game binary offsets used in this lab, assume a preconfigured disposable
ARM64 phone and Frida server, and are not production controls. The run script
installs read-only instrumentation, starts a two-engine instrumented match,
and force-stops the isolated test package at the end. It is not suitable for
an account or a normal device without adapting and reviewing the setup.
Instrumentation can affect timing. No packet payloads or account credentials
are included in these filtered summaries.

The recorded native online error and unfinished halftime do not establish
the cause of the failure. See `../peerlink-11.2-room-service-lab.txt` for
interpretation and limits.

The later clean-file experiment 21 recorded the transition blocked at
match+0x148 in both engines. In experiment 22, with the saved file set, the
original engine received event 0x1050024, cleared the block, and advanced 600
frames. See `restart-prerequisites-empty.txt` and
`resume-path-working-summary.txt` for exact observations and limitations.
The experiment 21 observer did not record event 0x1050024, so its presence or
absence in that run is not known. A later clean-file experiment 23 captured
the transition request and the completion check stuck at zero in both engines;
no completion-handler call was observed before the driver stopped. See
`resume-path-clean-summary.txt` for the recorded limits.

Experiment 24 crashed in the external Frida observer rather than providing a
valid halftime outcome. The observer was simplified before any further use;
see `halftime24-observer-crash.txt`.

Experiment 25 reached 600 post-break frames using the saved resources and
the experimental handoff, and identified the original sender of event
0x1050024 on both engines. See `resume-event-sender-working-summary.txt`.
Static comparison locates the sender in `UEMenuMatchDemo` in both binaries.
The original 0x10500fa sender returns 1 unconditionally after its dispatch
call. The `sender_result=1` entries in older lab logs therefore do not by
themselves prove delivery. Separate receiver and gate-setter observations
recorded the signal arriving in the controlled-signal experiment.
The clean-file experiment 26 sampled its manager but its callback observer
did not record a call. A subsequent working-resource experiment 27 positively
controlled the same observer and recorded Create and StartDemo on both engines.
See `resume-producer-clean-summary.txt` and
`resume-producer-working-control-summary.txt` for the limitations.

Experiment 28 repeated the clean-file run with a positive-controlled
Create/StartDemo observer. Both observers armed before halftime; neither
recorded these calls through the driver failure. See
`resume-demo-clean-control-summary.txt` for the comparison and its limits.

Experiment 29 repeated the resource-backed control and captured the actual
StartDemo argument on both sides. See `resume-demo-working-repeat-summary.txt`.

Experiment 30 failed before kickoff while the external tool was attaching.
See `halftime30-attach-failure.txt`; it is not a gameplay or fix result.

Experiment 31 called the original restart-task APIs in a disposable clean
setup; the match still stalled. See `halftime31-original-task-findings.txt`
for the experimental intervention and its limitations. Its mutating script
is `start-original-restart-task-experiment.sh`; it is only for the
disposable lab and must not be run against a normal device.

Four verified 11.1.1 match indexes were recovered before the cloud phone ended;
the other archive parts were not transferred. See `preserved-old-game-indexes.txt`.

The November 24 stock-game capture and its PeerLink journal agree on all 239
checksums through command frame 6453. PeerLink entered halftime at frame 6480
and stayed there through its disconnection 174 seconds later. The stock game
was recorded showing a black screen after the break. In a separate November 25
capture, both recorders reached frame 8008 and 296 shared checksums agreed
through frame 7992. The stock-side test driver logged two Next button presses,
and PeerLink returned to its match-idle view at frame 8008 without advancing.
These are observed 11.1.1 stalls. The traces do not show the exact pending
asset or establish that every later slowdown has the same cause.

The 11.2 engine references `DT_PreloadingInMatch`, `DT_PreloadingInMatchCommon`
and `DT_ResidentMatchUserWidget`. The corresponding package IDs are in the
verified 11.1.1 `pc1000_mobile_and.utoc` and absent from the three 11.2
install-time indexes checked. The previously observed EnvironmentPreview
package gave the expected positive control for the index lookup. Static
analysis of the 11.2 calls at 0x3b2501c and 0x3b2532c shows the two preload
tables passed to the same loader, which registers the loaded object only on
success. The indexes do not identify the complete 11.2 download set or
establish which request first fails during a real halftime.

Build the isolated APK and instrumentation with
`-PengineHostTestBuild=true -PnaturalHalftimeTest=true` to test the
automatic transition. This disables the experimental halftime handoff and
automatic Continue on both sides. Run the two-engine automation with
`halftimeProbe=true`. The natural check requires both engines to be playable
again, advance at least 600 command frames after resumption, and record at
least eight distinct matching checksums after the break. The result marker is
`UPDATED_PAIR_NATURAL_HALFTIME_VERIFIED`. It is separate from the earlier
frame-only restart marker. The build passed 233 JVM tests and the startup and
loopback instrumentation tests on a fresh Android 15 guest with 11.2.0.
Those startup tests did not play a match.

Fresh guest run 47376133676 installed the six verified 11.2.0 APK splits
and the isolated PeerLink test APK. The stock game then displayed Download
Failed at 0%. Play Asset Delivery returned `API_NOT_AVAILABLE` (-5) when
the game queried its ten downloadable packs, including `pad_ff_03`.
The saved 11.1.1 manifest places `pc1000_mobile_and` in `pad_ff_03`.
This establishes the fresh guest's download blocker, not an equivalence
between the saved and current version of that pack. Both local PeerLink
checks passed on the guest, and no Google or game account was transferred.

The saved core-file audit counts 47 selected installed CPK files in both
11.1.1 and 11.2.0. A separate December 3 Play startup archive records the
11.2.0 installation and the staged checksums for 30 files in ten match packs.
All 30 names occur in the pinned 11.1.1 manifest and all 30 checksums differ.
The [staging record](play-startup-20261203-match-file-digests.txt) preserves
those values for comparison. The record supplies filenames and hashes.
Source paths, lengths, and file contents are unavailable in the archive,
so the correct current manifest still needs verification on an installation
that completed the official download.

The December 3 backup contains a 6,902,974-byte database update alongside
test logs. The completed GitHub phone runs retained no restorable 11.2.0
match installation. Confirm a complete official installation and successful
room creation before running the natural halftime check above.

On December 5, a fresh disposable 11.2.0 lab reused all 30 verified older
match files with the natural halftime build. Both test engines played to
frame 5143, stayed in the break after the post scene, and stopped with the
native online-model error `-201` about 150 seconds after the first break
sample. The local relay remained active and reported no queue drops in the
sampled window. The halftime handoff and halftime button were disabled in
this build; its other laboratory startup controls remained enabled. The
filtered record is `natural-20261205-summary.txt`.
This shows that these files alone did not resolve the observed wait. The
run did not include a full-game peer or a passive event observer.

The same phone then ran the experimental handoff build with the same 30
saved files. Both engines reached halftime at sampled frame 6141, resumed
after the post scene, and advanced to frames 6743 and 6744. The bot journal
records 22 post-break checksum comparisons on distinct frames, all equal.
It recorded no bot-side halftime confirmations, and the first-side test
log recorded no halftime confirmations. The handoff was enabled and the
bot journal recorded the sender call, so this is an assisted restart.
The filtered record is `handoff-20261205-summary.txt`. It covers two
headless test engines and approximately 600 post-break frames.

After that test, the stock 11.2.0 game was opened on the same guest without
an eFootball account transfer. It displayed Download Failed at 0%, and
Play Asset Delivery reported error -5 (`API_NOT_AVAILABLE`). The guest had
the older saved packs and the verified 11.2.0 APK splits, but this did not
provide a working stock-game opponent for a match.
