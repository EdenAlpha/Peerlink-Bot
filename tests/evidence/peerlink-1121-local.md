# PeerLink Preview 53 and Android eFootball 11.2.1

This branch brings the bot tab back to the Wi-Fi application for local compatibility tests. Android 11.2.1 (311020101) can check its installation. Live bot rooms are unavailable on this build. If the game version has no supported online protocol, the UI offers a local check and the controller stops before RAM cleanup, sign-in or room creation. There is no fallback to the 11.2.0 login. Normal Wi-Fi play uses the Preview 52 packet path.

## What the local check reads

The checker reads the installed ARM64 engine, startup pack and 47 CPKs from the Android split APKs. The 30 separately imported match files are checked against the previous import manifest. A complete import proves that the previous files are intact. Compatibility with the new game's downloaded content remains unverified. Keep the saved import. The optional database from December 3 remains specific to 11.2.0.

## Local verification

With an unmodified local ARM64 engine, run these commands from the repository root. The graphics checks use pyelftools and Unicorn.

```sh
python3 tests/native/verify_local_engine_1121.py "$ENGINE"
python3 tests/native/verify_updated_texture_upload.py "$ENGINE"
python3 tests/native/verify_updated_mip_guard.py --engine "$ENGINE"
bash tests/run_native_tests.sh
gradle -PengineHostTestBuild=true -PalternateEngineTestId=true :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:assembleDebug
```

The local engine check compares the source pins for worker startup, the calls used at halftime, and 44 named record layouts with the installed executable. Three additional database tables have no fixed-size assertion. Emulated graphics checks cover both present and missing resources.

No game account or transfer was used. Live room creation, kickoff, second half, celebrations, return to lobby and handset performance remain unverified.
