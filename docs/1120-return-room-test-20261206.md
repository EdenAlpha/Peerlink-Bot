# 11.2 room-return laboratory test

On a rooted disposable Android guest, the stock game and the isolated test
build used the verified 11.2 data set. One 0–0 match progressed through the
natural halftime countdown and reached full time. All 425 recorded match-state
comparisons agreed. After the server confirmed the result, `CMD_RETURN_ROOM`
returned `NOERR`; the bot returned to the same room, became ready, and a new
session began. This is a single controlled match, not a guarantee for other
teams, goals, devices, or disconnects.

The rematch reached the game-plan screen but did not reach kickoff. The bot's
settings exchange remained in state 2 and its 90-second laboratory deadline
expired while the game's countdown still allowed time to proceed. The manual
test tap was made after that deadline. Both directions' captured packet
multisets matched at the two local ferry boundaries in the observed setup
window; this does not prove end-to-end delivery or identify every cause of the
stalled exchange.

The revised isolated test build allows four minutes for the original settings
exchange, then still reports a timeout. The original game's task owns its
state and completion; the change does not manufacture success. The timeout
change alone was tested with game plan held open: the connection still closed
after roughly 103 seconds, before the game-plan action. The bot had left its
preview approximately one minute before the closure.

A separate laboratory-only comparison kept the bot at preview until 95
seconds and the stock game on its plan screen for at least 105 seconds. The
original settings exchange then completed and both engines reached kickoff
with matching checks. This single comparison supports a timing lead; it does
not identify the disconnect's precise mechanism or prove all cases. A fixed
95-second wait would slow quick players and is not a release solution.

An additional on-phone comparison used the same staged 11.2 resources with
the laboratory halftime sender and automatic halftime confirmation disabled.
The stock game received guarded movement during the first half; the final
movement was at its displayed clock 36:18. No controls were sent at halftime.
All 192 recorded checks through the end of the half agreed. The normal
countdown elapsed, after which the stock game entered its resume phase but the
bot stayed at halftime on command frame 5210. At 126 seconds after the bot
entered halftime—more than one minute after the countdown—the game screen was
black and both engines still reported frame 5210. In two previous controlled
0–0 matches with the laboratory sender enabled, the sender ran after the
post-halftime event and both matches reached full time. This A/B comparison
supports the experimental handoff, but does not identify the absent original
task or validate goals, all match settings, unrooted devices, or release use.

Using that same experimental build, a quick game-plan selection also led to
kickoff. The resulting 0–0 rematch reached full time with 443/443 recorded
match checks agreeing. The game-side halftime countdown elapsed; the lab
build also sent its experimental bot-side halftime event before the second
half, so this does not isolate which action was required. At full time the
bot logged a server reply saying the result was not yet available, followed
by a native connection failure and a PeerLink stop command. Immediately
afterward the server confirmed the result and accepted the bot's room-return
request (`NOERR`). The server continued to report the old match active while
the game remained on its full-time result screen, even though its Next button
visibly registered a press. The previous completed match showed a similar
engine-stop sequence and still recovered to the room, so it is not proof of
the cause of the later screen behavior. Neither match exercised a goal or
celebration.

After diagnostics were exported and the game brought to the foreground, the
game had advanced to a rewards page and then returned to the same room. Both
seats were visible, a new bot engine process started, and the following match
reached kickoff with early recorded checks agreeing. This does not prove that
foregrounding caused the earlier screen to advance, or that every match will
return successfully.

The follow-up match was left without game-side test controls after kickoff. It
ended early: all 64 recorded comparisons agreed, but the bot then remained at
frame 1748 waiting for match input for approximately 35 seconds before its
native connection failed. The initiating side and cause are unknown; idle
game-side controls are a possible factor, not a demonstrated cause. The game
subsequently showed the bot back in the room as Ready. The room-wide packet
capture had already reached its size cap before this match, so no packet-level
conclusion about that failure is possible from this export.

A fresh room reset the packet capture. In the next controlled match, the game
side received test controls until its displayed clock passed 20 minutes and
then was left idle. Both peers had continued past the earlier frame 1748, but
the bot later stopped at frame 4427 and its native connection failed after
roughly 35 seconds. All 163 recorded match comparisons before that failure
agreed. During the 35-second wait the capture recorded 979 receives from the
game and 979 from the bot, each paired with a corresponding locally accepted
forward. Median forwarding times were under 0.1 ms, with observed maxima of
3.432 ms game-to-bot and 5.586 ms bot-to-game. This excludes a recorded ferry
gap in that window; it does not prove delivery into either engine, interpret
the encrypted/opaque payloads, or establish why the game frame was unavailable.
The local game-control pause is a test condition, not proof that idleness
caused the failure.

The native 11.2 result observer then logged `NOERR`/`YES`, while the separate
room-result poll continued to return not-ready or unavailable and the room
remained in its previous-match state. The lab driver previously used the
native result to decide the engine could stop, but its return-room command
only accepted the separate poll's confirmation. A guarded lab change now
retains a current-round native result, tied to the expected engine process and
known game ID, before stopping that engine. It never treats a disconnect or an
unrelated process as a confirmed result. Unit tests cover this race and reset
between matches. In a subsequent controlled disconnect the game displayed the
bot Ready again after approximately 42 seconds. In that run the separate
server poll confirmed the result directly, so the specific native-result race
was not exercised and the new handoff is not yet verified on the phone.

For the pinned 11.2 engine, the readiness helper at `0x7169184` checks several
conditions and writes the selected check number through an output argument.
PeerLink's current log discards that number, so the observed return value `2`
alone cannot identify the source of the wait. One possible source is the
controller's `+0x2c` value, which `0x7173530` constructs as a bitset across
up to 24 queue slots. Without the discarded check number, it is not justified
to claim that bit 1 was responsible or identify either participant.

The new diagnostic retains the check number. In a later idle test, the bot
stalled at frame 1759 with check 10 and value 2. Code inspection identifies
this as a pending condition in slot 1 of its input queue. A read-only, pinned
build observer sampled both engines during a further reproduction: the game's
controller remained at frame 1756 while the bot remained at frame 1759; both
held matching next-frame counters in their corresponding two queue slots.
After the bot had waited eight seconds, one game-side movement was sent; play
did not resume before native connection failure. These asynchronously sampled
counters identify a common stalled entry but do not by themselves prove the
root cause, queue ownership, or which side initiated disconnection.

The timing provides a separate inactivity lead. With the game-side controls
untouched after kickoff, the visible clock stalled around 15:01 in the most
recent reproduction. In the earlier controlled match, the last recorded game
movement was at 16:58 and the clock stalled at 32:26, approximately 15 game
minutes later. Two controlled 0–0 matches with continuing game-side movement
reached full time. This is consistent with a game-side inactivity condition,
but does not prove its mechanism or explain the earlier halftime stall.

In a subsequent no-control run, the stock game displayed `Kicked from Match`
and explained that remaining idle or performing unnatural command inputs for
an extended period can make a player unable to continue. The test automation
sent no game-side movement in that run. This directly identifies the stock
game's idle/unnatural-input removal message in the cloud test; it does not
prove that any particular prior user-phone disconnect had the same cause. A
single-movement follow-up did not issue its planned movement and is not a valid
comparison. The cloud phone's screen timeout was set to the maximum integer,
and Android reported it had not slept since boot.

An observer recorded the settings task during the next setup. Its first
version could not read the bot's heap vectors because it did not strip ARM64
top-byte pointer tags for `/proc/PID/mem`; those missing values are not
evidence of a stable state. The corrected standalone lab observer and its
self-test are retained under `tools/1120-settings-lab` for further work. In a
fresh recording the selected game and bot task-vector flags and pending indexes
were readable but unchanged across one game-plan confirmation. This alone
does not identify the readiness signal.

The public release path and legacy-engine timeout are unchanged. The earlier
manually staged game files depended on root and did not establish a working
unrooted installation path.

A subsequent isolated lab build adds an Android document-picker import for
the 30 verified 11.2 match files. On the disposable guest, the original
app-private cache was preserved under a separate name and the importer started
with an empty cache. Selecting the 2,142,311,338-byte ZIP in the document picker
completed and showed success. A separate check under the app's ordinary UID
verified all 30 saved files against their pinned lengths and SHA-256 values.
The import itself did not use root; root was used earlier to obtain the files
from the guest's installed game. The archive SHA-256 is
`2d50f70f67e3eee71a6eec171a96ffaa1f40914179dbe7b2387d596bcdd90a81`.
For a subsequent room test, the existing project and native resource folders
were preserved under separate names before room creation, so the app had to
use the newly imported cache. It recreated the room and its startup audit
reported all 30 pinned match resources available. The stock game joined that
room and reached kickoff; the first half reached halftime with 189 recorded
checks agreeing and no recorded disagreement. The unpressed game-side
countdown elapsed, the lab handoff sender ran, and the game and bot resumed
the second half. The match reached the game's 0–0 full-time screen with all
433 recorded comparisons agreeing. After the post-match pages, both players
were visible in the same room and choosing To Match progressed to the rematch
team setup screen. The engine journal reported a native connection failure after
the match model had already reached its completed state; its cause is not
established. This does not establish gameplay on an unrooted physical phone
or completeness for every possible match. The
isolated build retains an experimental 95-second preview delay and is not a
release build. All 245 debug unit tests passed after adding the importer.

For a potential smaller update, the verified 11.1.1 and 11.2.0 copies of
`pc0102_mobile_and.ucas` were compared without transmitting their contents.
Of 2,048 evenly spaced 4 KiB windows in the new file, 1,922 had an exact
SHA-256 match at some position in the old file. A separate pass searched the
new file for intact, old-file-aligned 64 KiB blocks, verifying every match by
SHA-256. It identified 346,161,152 reusable bytes out of 462,137,792, leaving
115,976,640 literal bytes before patch metadata or compression. This is a
single-file estimate; no reconstructable patch or all-pack result is claimed.
Ordinary zstd level 1 compression of that same new file saved only 713,451
bytes. In the user's December 1 export, the old resource discovery reported
0/63 available; that older log cannot establish the phone's current files.
Reusing old bytes is therefore conditional on those files actually being
present and verified on the user's phone.

On December 6, the locally preserved, manifest-verified 11.1.1 and 11.2.0
copies of that same file were used for a real Zstandard 1.5.7 patch experiment
on the cloud computer. The 462,137,792-byte new file was reconstructed
exactly, verified by SHA-256, from the verified old file plus a 22,424,983-byte
patch. The decoder required a larger-than-default window and reached 868 MiB
peak resident memory while applying the patch. This is a one-file computer
experiment, not an Android implementation, an all-pack result, a guarantee
about future updates, or a suitable low-memory updater for the user's phone.
Any future updater must verify both the old base and resulting new file, handle
insufficient temporary storage, and avoid interrupting an active match.

The imported-resource match's journal contains 35 match-play samples for the
bot process. Resident set size was 1,242–1,270 MiB, median 1,257 MiB; this
measure includes shared pages, and the Android PSS field was unavailable.
The guest reported 11,584–11,844 MiB available in those samples. These are
measurements of the whole bot process on a generously provisioned cloud guest,
not the incremental cost of the match files or an estimate of usage on the
user's 4 GB phone. There was no controlled with-versus-without resource
comparison for RAM or CPU on that device.
