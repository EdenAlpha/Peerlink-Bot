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
