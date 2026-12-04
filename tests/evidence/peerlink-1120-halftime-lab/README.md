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
