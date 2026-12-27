# Android 11.2.1 package and bot checks

This change is based on `EdenAlpha/Peerlink-Bot` at `6558313be18a3d282639d9426e6647fe38e664ce`. The installable artifact is a local debug build of the full app. It uses the project's `com.peerlink.app.enginetest` application ID.

## What the files establish

| Item | Result |
| --- | --- |
| Android package | `jp.konami.pesam` 11.2.1, version code 311020101 |
| ARM64 installation archive | 861,888,837 bytes, six APKs including the two install-time asset packs |
| Archive SHA-256 | `bb27ba421d8827d84d6c28072e47c8626eac6eeb5293ccc6fcafd759a4d0a80a` |
| Android signing certificate SHA-256 | `d29e0251ecf7e15e06ad1874ee1c08213dfef3d4bce03032b181667f7389c4d2` on all six APKs |
| Files checked inside the installed splits | 49 of 49 matched, totaling 952,281,866 uncompressed bytes |
| Additional match files | The 30 names from the 11.2.0 import list are absent from the installation archive. That older list totals 2,142,307,736 bytes. |

The signed splits came from the [11.2.1 Android listing](https://niceapk.com/efootball/versions/11.2.1/). The signing identity matches the certificate already used in the project's phone workflow. Android build tools verified every APK before testing. The [Google Play listing](https://play.google.com/store/apps/details?id=jp.konami.pesam) gives a storage requirement, which includes space beyond the installer.

## Reproduce the local checks

Use the Android SDK and NDK versions in the Gradle project. The engine test variant expects a local Android debug signing key at `~/.android/peerlink-engine-test.keystore`. Keep the signing key out of the repository.

Set `PEERLINK_GAME_SPLITS` to a directory of verified, unmodified APKs from this installation. Without this variable the external package test is skipped. No game binaries or account data are included in the source changes.

```sh
gradle -PengineHostTestBuild=true :app:assembleDebug :app:assembleDebugAndroidTest
gradle -PengineHostTestBuild=true :app:testDebugUnitTest \
  --tests 'com.peerlink.app.bot.InstalledGamePackageTest' \
  --tests 'com.peerlink.app.bot.BotBuildCheckTest' \
  --tests 'com.peerlink.app.play.RoomConfirmationTest' \
  --tests 'com.peerlink.app.bot.MatchProgressionTest' \
  --tests 'com.peerlink.app.bot.BotPlayTest' \
  --tests 'com.peerlink.app.bot.EngineSnapshotTest'
```

The match progression test uses local input samples for two teams, two halves and a final result. The room tests check how the app handles a reply, including malformed or late replies. They do not contact a live game service.

## Online status

The project does not supply a working guest sign-in for 11.2.1. The app keeps the online room check separate from file verification. A successful scan cannot create a guest session, certify previously imported match files for the new release, or issue a room number. A live bot match is still unverified.
