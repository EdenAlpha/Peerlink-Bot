# PeerLink Preview 50 • Wi-Fi room checks

Install Preview 50 on both Android phones. Enable **Prime Mode** and **Settings → Automatic Home and Away** on each one before connecting. Keep match markers available for a manual choice if the phones cannot agree. Open a 1 vs 1 room in eFootball and join it normally.

## How PeerLink decides when to look

The room reader stays available while the Wi-Fi session is waiting for a match. Preview 49 ended its search after five minutes. One older confirmed Wi-Fi pair reached the side prompt around six minutes after connecting.

* The reader checks that eFootball is in front before and after each Prime capture. It processes frames locally. Room images and recognized numbers stay out of the room diagnostics.
* Between hints the reader waits 5.5 seconds after each check. A fresh local or peer connectivity check, a sequence of game requests or a visible room makes it look again sooner. The short delay is 600 ms after the previous check finishes. A single reader handles these cues so a burst of traffic cannot start a pile of captures.
* The optional traffic observer counts newly accepted outgoing bytes on each TCP connection to port 443. It groups lengths at TCP push boundaries, uses elapsed time and discards incomplete groups. An acknowledged retransmission adds zero bytes. The observer needs neither saved packet contents nor a running capture. It does no screen work, file I/O or peer messaging on the forwarding thread.
* The observer counts plausible menu changes, repeated sizes and temporary increases of 418 or 172/188 bytes followed by a return to the earlier size. Each is a reason to look. A different game build or network stack can change those sizes, so the slower visual check remains available.
* The traffic observer and room checks stop at the existing match preparation threshold of 200 tunneled packets with prior connectivity activity. The room reader stays off during sustained play. The separate full-time score reader is unchanged.

## How PeerLink decides who is Home

The joining phone can show the entered number and later the same number in the lobby. The second phone compares its own observation through the existing room exchange. The creator is Home and the joining player is Away in the standard 1 vs 1 layout. Alternatively, when one player presses **To Match** first, PeerLink can compare repeated Ready marks, the player row and which phone has the waiting dialog. [Preview 49 describes the exchange and its limits](preview49-wifi-results.md).

A room number alone cannot establish ownership. Traffic cannot confirm a side. Missing or contradictory observations, an expired exchange or a phone running without the reader can require manual choice. The existing room comparison tags are for trusted Wi-Fi partners and do not authenticate other players.

## Leaving and coming back

* Returning to the number entry screen clears the old lobby. A new lobby number discards the previous room's Ready marks. A plain lobby without a Ready mark clears a cancelled press.
* A loading screen can also mean the players are proceeding to setup. Blank frames alone leave the proof intact. When an open lobby becomes visible again after multiple missed checks and at least four seconds away, PeerLink rebuilds the evidence even for the same number.
* If the players back out **after** side selection but **before** sustained kickoff, both directions must be quiet for at least four seconds. The app then needs two matching reads of the same type of screen and number. On confirmation it resets the old side selection and waits for 200 new tunneled packets. A quiet connection or a single frame cannot settle a result.
* After a confirmed result, the next match requires fresh evidence. VPN shutdown cancels the reader. If a visit is too brief to observe or the number is obscured, a manual choice may still be necessary.

## What the recordings establish

In one paired Wi-Fi recording Home checked connectivity first, Away checked about 13 seconds later and Home checked again. In the other, Away checked first. Using either the first or most recent sender can give the wrong answer.

In **two independently labelled Wi-Fi pairs**, a temporary 418-byte increase appeared on both Home sides. Both Away sides showed a 172-byte increase. These are observed changes in outgoing TCP write lengths. They do not identify the game's internal operation with certainty. A larger historical sample covers the joining phone, with a bot as the other player. There is much less evidence for the creator.

The replay aligned 97 logged joins in 69 historical sessions to capture start times and matching session timestamps. It deduplicated repeated exports. A return to the same base size following the 172/188 increase appeared near 84 joins, from nine seconds before to 2.2 seconds after the logged event. The other cues helped cover the gaps.

The table measures **scheduled check starts** in an offline replay of the compiled reader, with the reader active throughout, no successful screen feedback and a fixed simulated duration per check. The same recordings helped tune the schedule. The replay does not model Android scheduling stalls, verify that the join screen was visible, or measure success in assigning Home and Away.

| Simulated check duration | Check within 2 s before join | Check within 1 s after | Check within 2 s after |
|---|---:|---:|---:|
| 100 ms | 97/97 | 97/97 | 97/97 |
| 220 ms | 97/97 | 97/97 | 97/97 |
| 500 ms | 97/97 | 92/97 | 97/97 |
| 950 ms | 97/97 | 53/97 | 97/97 |
| 1,400 ms | 97/97 | 38/97 | 97/97 |

[ReplayRoomTiming.java](../tests/wifi_reader/ReplayRoomTiming.java) takes normalized event lengths and elapsed times on standard input. Compile with JDK 17 or later against the release runtime classes and Kotlin standard library. Pass the simulated duration in milliseconds as the first argument. The repository excludes private captures.

## Validation

* 87 Android JVM tests passed, including reconnection, delayed entry, slow repeats, duplicate segments, stale state, contradictory sides and cancelled Ready presses.
* [ReplayRoomSwitch.java](../tests/wifi_reader/ReplayRoomSwitch.java) simulated leaving a lobby and switching the creator with correctly read numbers, eight exchanges and 20% random loss. With three independent copies per message, both sides confirmed in 10,000 of 10,000 matching cases. All 10,000 conflicting pairs were rejected. When whole groups of copies were lost together, two matching cases still had a pending phone after eight exchanges. Neither test assigned a reversed side. This tests the comparison logic with simulated inputs, independent of OCR and the live network.
* The visual layout check recognized 14 Enter screenshots, seven open lobbies and five Away-first Ready dialogs at six JPEG sizes each. Twelve other screens were rejected at every size. The Home-first Ready case used a synthetic image. The layout check does not verify live text recognition or Prime capture timing.
* The score replay passed 120 board variants and 60 other screens. The automation suite passed 82 checks, integration passed 13 checks and the native regression passed 75 checks. The score detector regression also passed.
* Two live phones running Preview 50 have yet to confirm the end-to-end behavior. The strongest missing evidence is a paired run where one player leaves, returns, then creates the next room with the roles reversed. The exported MATCH-ROLE counts show which cues fired and whether both phones agreed, without recording the room number in those messages.
