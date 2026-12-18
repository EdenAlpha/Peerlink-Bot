# Play PeerLink

This folder preserves the solo mode Kotlin and Java files and their tests outside
Android's active source sets. The last integrated build is commit ac17d8f.
Its manifest components, native targets, bridge packaging, and engine version
checks are deliberately absent from the Wi-Fi build. Use that commit as the
reference when resuming development. Copying just the page back cannot enable
the engine.

Wi-Fi play uses the native UDP tunnel, the game-only VPN, and the Prime display
in the same app process. The third tab is an informational destination.
