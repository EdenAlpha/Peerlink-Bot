# 11.2 isolated preview installation

The supplied 38,110,431-byte 11.2 import-test APK uses package
`com.peerlink.app.enginetest` and the lab signing certificate. The older
5.0.100 release uses `com.peerlink.app` and a different certificate. These
packages have different provider authorities and can coexist. The user's
installer screenshot does not identify which existing package, signature,
profile, or other Android condition caused its conflict.

For a non-destructive installation alternative, an opt-in debug lab build
uses `com.peerlink.app.preview.enginetest` and displays `PeerLink Preview`.
It retains the updated-engine laboratory guard and does not replace the
regular or earlier test package. Prime's package selection excludes all
three known PeerLink package IDs; its package-state and engine-process checks
also recognize the preview. The Prime server grants its own build's application
ID rather than a hard-coded release ID. Prime setup, local preferences and
imported files belong to the preview's separate Android app storage.

Build: `:app:testDebugUnitTest :app:assembleDebug -PengineHostTestBuild=true
-PalternateEngineTestId=true`. The produced APK's SHA-256 is
`85855702fac0bbcaff82215c7bad5d8f111e2d50e418d1789898811400b4160b`.
All 246 JVM tests and the 8 match-freeze plus 22 room-guard shell-fixture tests
passed.

On a disposable ARM64 Android 15 guest without a game account, the release
APK and a deliberately re-signed old test APK were installed. Reinstalling the
original test APK produced `INSTALL_FAILED_UPDATE_INCOMPATIBLE`, confirming
that signing differences can cause a conflict. The new preview then installed
successfully while both earlier packages remained installed and its main
activity opened with the process still alive after five seconds. On that guest,
the real cleanup and quiet selectors excluded all three PeerLink packages, and
the package-state recovery reader recognized the preview. The synthetic
signature failure is a reproduction of one possible failure, not a diagnosis
of the user's phone. No eFootball account was transferred. This test validates
installation and basic startup only; the distinct preview has not been tested
playing a real game or with Prime on the user's device.
