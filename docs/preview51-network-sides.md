# PeerLink Preview 51 • Home and Away over Wi-Fi

[Download the signed Android APK](https://gofile.io/d/7JxvtikW) • Version 5.0.107-preview.51 • Build 154 • ARM64

## How to use it

1. Install the same preview on both phones. The signing certificate matches Preview 50.
2. On both phones, turn on **Settings → Automatic Home and Away**, then **Network only for sides**. Set these before connecting over Wi-Fi. Both switches default to off on a new installation.
3. Keep **Match markers** available for a manual choice if the phones cannot agree. Create and join an ordinary 1 vs 1 room. One phone must observe creation, the other joining, then both must see setup and confirm the exchange.

Network only skips room screenshots. Full-time score and statistics capture still uses Prime. Turn off **Network only for sides** to use the visual room reader. The bot remains paused.

**This is an experimental prediction.** The network evidence does not directly reveal either player's actual side. A game or network change can invalidate the prediction. The four labelled phones came from two matches. Neither a live pair running Preview 51 nor all game versions have been tested. Keep consequential results subject to user review.

## What the game code establishes

I inspected the available ARM64 libraries and traced the 11.2.1 request constructors, their dispatch tables and the functions that populate each request. These are ELF virtual addresses in the inspected files. They are reference points for review, never offsets used by PeerLink.

| Command | 11.1.1 builder | 11.2.1 builder | Distinguishing inputs |
|---|---|---|---|
| Create and enter | `0x7882ef0` | `0x7a30a3c` | Room settings, capacity, match time, injury, substitutions and extra time |
| Join | `0x7896fbc` | `0x7a44b70` | Room ID, password requirement, invitation status |
| Query room | `0x788de58` | `0x7a3b9f8` | Room ID and search flag |
| Set entry side | `0x78ad1d4` | `0x7a5adf0` | Room ID, entry side and leader status |

In 11.2.1, the create and join constructors reference `CMD_CREATEJOIN_ROOM` and `CMD_JOIN_ROOM` respectively and contain distinct PHP names. Their dispatch tables at `0x9b8e1e0` and `0x9b8f210` point to the corresponding builders in slot +0x10. I checked these references through Android's packed relocation records. Both request/response pairs reach a common dispatch interface. The two builders include runtime strings and loops over selection records. I counted 48 field insertion sites for creation and 27 for joining, including nested and repeated names. Neither count gives a wire length. The room member parser at `0x77151d4` reads the side from room data. The separate side-setting command matters because creating or joining is a clue to the side in this game mode.

The inspected 11.2.1 library has SHA-256 `459e964cdb4844f3817958409e942837a15f817d251295aa06aed398566c93a3`. I did not establish the exact game build for each historical capture. No game binary, private traffic, passwords or decompiled source are included here.

## What the phone can observe

All four labelled connections advertised **the same service hostname on TCP port 443**. The IP addresses varied. The names `CmdCreatejoinRoom.php` and `CmdJoinRoom.php` were absent from the visible traffic. HTTPS protects the request path. These captures provide outgoing TCP evidence. They cannot support a comparison of incoming TCP response sizes.

In both labelled Wi-Fi pairs the first segment carried 536 bytes either way. Counting one packet loses the distinction.

| Action suggested by the recording | Observed segment payloads | Group total | Surrounding group size | Increase |
|---|---|---:|---:|---:|
| Create | 536 + 536 + 45 | 1,117 | 699 | 418 |
| Join | 536 + 331 | 867 | 695 | 172 |

In recorded bot sessions the phone joined a room hosted by PeerLink. Among 95 matching join patterns the larger group was 871 bytes 85 times, 887 bytes nine times and 935 bytes once. These are selected observations. They cannot establish a maximum for every possible join. Three recordings had both +172 and +188 on the same joining phone at different visits.

### Do the ranges overlap?

The largest matched join group was 935 bytes and the two matched create groups were 1,117 bytes. The **observed gap was 182 bytes**. The sample has too few creators to estimate the full range.

A separate calculation applies to the detector. For an accepted baseline B between 640 and 795 bytes, it considers only B + 172 or B + 188 for a join and B + 418 for creation. Thus the detector's accepted middle sizes lie between 812 and 983 for joins and between 1,058 and 1,213 for creation. These sets are separate by construction. The code still requires the exact change relative to the surrounding baseline. Extending those bounds to *all* possible game requests would require guaranteed limits on serialized inputs, formatting, transport overhead and message grouping. The game builders establish no such end-to-end guarantee. TCP push boundaries can also change.

I repeated the historical search without supplying the middle size. I used the return to a baseline, timing and the subsequent room sequence. There was one possible larger group for 64 of 97 logged joins, several for 31 and none for two. Separately, 41 of the 97 join windows contained at least one outgoing group in the detector's broader creation range of 1,058–1,213 bytes. Some reached 1,155 bytes. Those groups may be unrelated requests. They make a global size threshold unsafe.

## What Preview 51 requires

* The Wi-Fi observer records a bounded history of up to 256 relevant outgoing write lengths, elapsed times and temporary flow indices in memory. It uses only newly accepted bytes and accounts for split writes. It retains no payloads or addresses in the classifier. The optional diagnostic recorder is a separate feature.
* The opening pattern starts and ends on the same TCP connection. Interleaved requests are allowed. The expansion can happen on another concurrent connection. The detector looks for the newest candidate in a three-minute history.
* It then requires two more groups in order. Relative to the baseline, the first is −43, +119 or +135, then 0. The next starts at −15, then −13 or +3, then −9 or −25, then +13 or +29 for the corresponding variant. These are empirical observations. The exact command for each write has not been proved.
* At the connectivity and 200-tunneled-packet gate, setup must be at most 30 seconds old. Each peer sends a proposed action, two elapsed durations and a fresh exchange ticket. Relative elapsed times avoid depending on synchronized clocks. The peers require complementary actions, setup ages within 10 seconds, and at least two seconds more between creation and follow-up on the proposed Home phone. Both require the other phone to echo a fresh ticket.
* A missing pattern, incompatible modes, conflicting actions, implausible timing or expired exchange leaves manual selection available. Network mode suppresses the old first-call timing suggestion. A return during setup requires quiet traffic and fresh room evidence. A rematch without a fresh room opening can require manual selection.
* The first sender, hotspot ownership and IP address never determine the automatic choice. The control exchange assumes trusted Wi-Fi partners and does not authenticate ownership of a room.

With the visual mode selected, a frame that catches a transition can now finish or retry for up to three seconds within the existing eight-second side check when evidence is missing. The screen reader polls again after 600 ms during a cue, measured after the previous check finishes. A complete proof proceeds immediately. This change does not delay packet forwarding. [Preview 50 describes entering and leaving rooms](preview50-wifi-room-return.md).

## Validation

| Replay or check | Result |
|---|---|
| Both real Wi-Fi pairs at their recorded side-selection times | Both Homes and both Aways matched. Both paired software exchanges confirmed |
| Logged bot-room entries in 69 deduplicated sessions | 95 of 97 had a recent join pattern, up from 84 with adjacent same-flow groups. This tests the first stage only |
| Full detector at the first recorded bot transport packet | 67 Away, one undecided, zero Home. One additional session had no such packet. This timing is a proxy for the Wi-Fi gate |
| 1,000 replays per pair with split writes, duplicate indications and up to ±150 ms timing shifts | 2,000 paired confirmations. These are variants of the same two pairs |
| Additional synthetic omissions of 1% or 5% of complete write groups | 1,733 and 880 confirmations respectively out of 2,000 each. All other trials stayed undecided. No reversal. Omitting observations differs from ordinary TCP packet loss |
| Room screen layout replay at six JPEG sizes | 14 Enter, seven lobby and five Away-first screens recognized at all sizes. Twelve other screens rejected at all sizes |
| Separate desktop OCR check on the 21 visible room numbers at six sizes | 125 of 126 correct, one unreadable. This used Tesseract. The Android ML Kit reader still needs live verification |
| Scores and statistics regression | 120 board variants and 60 other screens passed |
| Automated checks | 95 Android JVM tests, 82 match automation checks, 13 integration checks and 75 native checks passed. The score detector suite passed |

One of the two missing join markers followed a pattern roughly 82 seconds earlier. The other followed an earlier entry roughly 279 seconds earlier. A fresh action at those log times cannot be inferred. The bot UDP transports began at least 24 seconds after the first logged join in all 68 distinct sessions with those records. The bot's own server calls were outside the game-only VPN. A bot recording therefore supplies evidence about the joining game, with limited evidence for the creator.

The detector was developed against these recordings. Independent accuracy on new matches remains unmeasured. The release build completed with R8 Kotlin metadata warnings also seen on Preview 50. ZIP integrity, alignment and APK signature passed. The re-downloaded file matched SHA-256 `b3e51a8a0c23bb89f784ec35e20ff5d7ec50f8765b941c0637131dc004cdd693`.

### Reproducing the tests

Run `:app:testReleaseUnitTest` with the Wi-Fi preview build option. [RoomNetworkTest.kt](../app/src/test/java/com/peerlink/app/service/RoomNetworkTest.kt) supplies synthetic cases including corrupted, stale, delayed and reversed evidence. [ReplayRoomNetwork.java](../tests/wifi_reader/ReplayRoomNetwork.java) and [RoomNetworkSensitivity.java](../tests/wifi_reader/RoomNetworkSensitivity.java) take anonymized, time-ordered write metadata on standard input. Compile them against the release runtime classes and Kotlin standard library with JDK 17 or later. Supply `s id group pair-id` to group two captures, `t elapsed-ms flow-index accepted-bytes` for each complete write, `j elapsed-ms` for a join label, and `g elapsed-ms HOME` or `g elapsed-ms AWAY` for an independently labelled check. Private captures are excluded. Inspect the MATCH-ROLE diagnostics to distinguish a detected opening, a missing follow-up, a stale transition and a confirmed two-phone exchange.
