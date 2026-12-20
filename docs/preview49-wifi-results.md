# PeerLink Preview 49 for Wi-Fi matches

## Playing a 1 vs 1 match

Install Preview 49 on both phones. Enable Prime Mode and turn on **Settings → Automatic Home and Away** on both before connecting. This switch is a new opt-in because it checks the game screen in the lobby. Leave **Match markers** available for a manual correction when the check cannot confirm the sides. Connect PeerLink before creating or joining the eFootball room, then play as usual.

The room creator is Home and the joining player is Away in the standard layout used for these tests. PeerLink looks for the room number on the Enter screen and again in the lobby. If the other phone also saw the same room, PeerLink can identify both sides.

There is a second way to confirm. When one player presses **To Match**, the game can show a green Ready mark beside that player. The player waiting sees a dialog. The other player can still see the open lobby. Either side can press first. A repeated single Ready mark in the top row means the owner pressed first. A mark in the bottom row means the joining player pressed first. The phones compare what they saw. Two players seeing only a room number cannot establish who created it.

An unclear, conflicting, stale or missing observation causes a manual choice. This also happens if the older app on the other phone cannot participate. The previous packet and timing estimates can assist manual selection. They have no authority to confirm a side automatically.

## Scope and privacy

* The new reader checks eFootball's foreground state before and after taking a frame through Prime. It runs on a background dispatcher for up to five minutes after connecting and again after a confirmed result for a possible rematch. It stops at the match preparation gate. Each rematch has to supply fresh evidence.
* Screen layout and color are checked on the device. Only the small room-number area goes to the bundled text recognizer. Lobby checks do not write screenshots, recognized text, usernames or room numbers to the diagnostic log. The phones send a signal, an attempt-specific comparison tag and two short-lived ticket values over PeerLink's existing local control channel. Use a trusted Wi-Fi peer. The ticket exchange checks freshness and agreement. It does not authenticate strangers or provide secrecy for a low-entropy room code.
* The handshake uses the configured peer address and port. A matching return ticket is required. The phones continue sending briefly after agreement in case a message gets lost. After eight seconds the app falls back to manual selection. Packet forwarding is unchanged.
* Diagnostics show counts for search sheets, open lobbies, readable numbers and single Ready observations under `[MATCH-ROLE]`. A successful exchange logs the locally confirmed side. An unsuccessful check leaves the choice to the players.
* The automatic full-time reader still needs the results board to be visible and Prime to be active. Keep it on screen until the confirmation vibration. Two matching full-time boards are required. Unclear statistics can be rechecked across up to five frames. Unresolved rows stay blank. The reader never fills a missing stat with zero.

## What changed in the score reader

The second attempt separates strongly colored score boxes from a compressed yellow banner. The statistics reader checks alignment against both number columns to avoid reading letters from the center label as digits. It removes the extra space around a number before splitting digits. When the two original readings disagree, it checks the shape at several green-channel contrast levels. Reprocessing one image still counts as one observation.

## Validation and remaining limits

| Offline check | Result |
|---|---|
| Original replay of six board images at ten sizes or layouts each | 60 of 60 had the expected score, phase and all 13 statistics pairs. Preview 48 had 58 correct scores and phases and 52 complete boards. |
| Second replay with ten JPEG quality 88 variants per board | 60 of 60 fully matched after the corrections. |
| Three menu and walk-off images across both replays | None of 60 variants qualified as a statistics board. |
| Room layout detector | All 14 Enter sheets, seven open lobbies and five Away-first Ready dialogs were recognized at six JPEG sizes each. Twelve other screens were rejected at all six sizes. This checks layout and the visible mark. |
| Side assignment | Synthetic tests covered Home first, Away first, matching and conflicting rooms, duplicate and delayed messages, missing observations, changed rooms and bad inputs. |
| Other checks | 79 Android JVM tests, 82 Wi-Fi automation checks, 13 integration checks and 75 native checks passed. The F34 reader regression passed. |

These are development cases. Six source boards include two images from the same 0–0 result. Repeated sizes do not count as independent games. The two sets exercise the compiled Kotlin reader on a JVM bitmap adapter. They do not measure the chance of catching the screen before it disappears. The real Ready dialogs available here all showed Away first. The Home-first UI case was simulated. The Android ML Kit room-number reader and the complete paired flow still need live two-phone verification. New game layouts, other languages, cutouts, quick transitions and dim or obstructed screens can affect recognition.

The older F33 source-text suite still fails 22 of 45 checks, the same checks as Preview 48. These include fixed color constants, earlier capture geometry and old Prime assumptions. R8 also reports Kotlin metadata warnings during minification. Neither set of warnings establishes runtime compatibility.

## Repeat the score checks

After building the release runtime classes with Gradle, set `RELEASE_JAR` to the release runtime classes.jar and `KOTLIN_STDLIB` to the Kotlin standard library jar. With JDK 17 or newer run `bash tests/wifi_reader/run.sh`. This checks the seven repository images. Providing the directory containing the two additional private captures as the first argument enables the full replay. The test manifest contains the expected numbers. The private screenshots are excluded.
