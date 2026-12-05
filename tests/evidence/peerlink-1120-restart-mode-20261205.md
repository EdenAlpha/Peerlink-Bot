# 11.2 stock-game halftime restart: mode-path hypothesis

On 2026-12-05 the original halftime-reaching test APK was restored and
verified by SHA-256. A stock 11.2.0 game and the bot reached halftime in
sync at frame 6531. A read-only sampler observed both processes roughly every
100 ms, and test-screen input stopped before halftime. The game eventually
returned to the room after the post-halftime stall and transport failure.

The stock game used internal context mode 37; the bot used mode 1. At the
restart, the game entered restart state 4 and retained queue key 0x203 in
state 1. The bot reached restart state 0 and advanced two frames. It had no
corresponding queue request in the samples. The saved capture includes more
than 120 seconds of the game in this waiting state. Samples can miss brief
transitions, and these facts alone do not prove the queue operation requires
a peer response or that matching the branch will resolve the failure.

The exact 11.2 binary's routine at 0x6b9b074 invokes 0x8460b7c in restart
state 3. Its predicate is false for mode 1 and true for mode 37. A true
result calls the original service method with argument 3, then enters state
4; a false result clears the restart block and enters state 0. The observed
paths are consistent with this difference. The earlier stock-game recording
also showed the game in state 4 and the bot in state 0, but did not record
the mode or queue fields.

This branch contains a strictly experimental, isolated test: after the
observed headless halftime handoff, and only once for that same match, it
selects the original restart branch when the context is mode 1 and the match
is in phase 17. It verifies the 11.2 build ID and the original surrounding
instructions before installing the hook. It does not alter the global mode,
directly set progress, or report a successful exchange. The original game
code remains responsible for the actual operation and completion check.

This is a hypothesis test, not a released fix. A stock-game match and its
post-halftime frame/checksum observations are required before concluding
whether this step is sufficient; broader mode initialization still needs
investigation. The untouched baseline APK remains available for comparison.

## Controlled stock-game test

The isolated test APK was installed on the same phone, with the baseline
retained. Both participants reached halftime in sync at frame 5138. The
test hook logged one selection of the previously skipped branch. The bot
entered state 4 with queue key 0x203; approximately two seconds later the
game did the same. Both cleared that state and resumed at frame 5140. The
first saved post-break snapshot included 65 comparisons after frame 5138,
all equal, through frame 6885.

The final capture included 84 post-break comparisons, all equal, through
frame 7398. The stock game then stopped advancing around frame 7417; about
34 seconds later the game entered disconnect phase and the bot recorded a
match-data transport failure. The capture does not establish why the game
stopped or which endpoint initiated the disconnect. The screen-control
fixture had intentionally stopped at 38:03 in the first half, so lack of
user input is a possible factor, not an established explanation.
From just after the game stopped advancing until shortly before the failure,
the ferry recorded 945 incoming packets in each direction and a matching
forwarded copy for each. Median receive-to-forward time was under 0.02 ms in
each direction; the largest observed was 1.36 ms. This measures the ferry
boundary only, not whether either engine consumed each packet. The last test
movement preceded the freeze by approximately 195 seconds, including about
74 seconds of halftime. The resulting roughly 121 seconds of active play
without a new test input is consistent with an inactivity hypothesis, but
does not prove one.

This result supports the missing restart step as the cause of the reproduced
halftime stall. It is one stock-game match with an experimental handoff and
the retained 11.1 match resource set; it does not establish a production fix
or prove other modes, resources, goals, or matches are correct. Subsequent
read-only observation found category 10 in both participants while their
global modes remained 37 and 1, respectively. The stock 11.2 native setup
path resolves the room category and invokes a helper that maps input 10 to
mode 37. A separate lab will test that original setup helper without forcing
the restart decision.
