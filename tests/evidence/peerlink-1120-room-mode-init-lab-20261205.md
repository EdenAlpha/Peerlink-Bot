# 11.2 room-mode initialization experiment

A separate controlled stock-game test selected the bot's skipped halftime
restart branch once. Both engines then completed that step, entered the
second half and recorded 84 equal comparisons. The game later stopped and
the connection failed; the later stop has not been diagnosed. The controlled
test is preserved on branch `codex/1120-halftime-mode-test`.

Read-only observations recorded room category 10 on both engines, but the
stock game used global mode 37 while the headless bot used mode 1. The
stock 11.2 launch flow converts the room category and uses original helper
0x7d12570 to map category 10 to mode 37. The headless laboratory path starts
after that launch flow.

This branch tests invoking the game's original helper once, after applying
the verified live context and before starting match settings. It checks the
pinned 11.2 build ID, original helper bytes, category, previous mode, mapped
value and resulting mode. It is restricted to the disposable engine test
build and the observed category 10. It does not include the other branch's
forced restart decision, so a stock-game test can independently check whether
the game's own mode initialization reaches and completes the restart.

This is an unverified experiment, not a production release. It must be
tested for kickoff, synchronization, halftime, later gameplay and the actual
updated resource set before it can be considered for release.

## Stock-game test with earlier resources

On the same test phone, the bot reported category 10, previous mode 1, and
mode 37 after calling the original helper. The stock game and bot used mode
37 throughout the observed match. They started successfully, reached
halftime at frame 5922, and entered the second half without the separate
forced-decision patch. The real game's result screen showed full time at
0–0. All 424 recorded checksum comparisons matched, including 205 after
halftime through frame 11448. The control fixture was paused during
halftime and resumed during active second-half play.

Near the end, the bot logged FIRST_NATIVE_FAILURE with its online model no
longer present. The game still displayed the full-time result. The cause and
impact of that event and post-match room readiness remain under review. This
one match used the previously saved 11.1 match resource set; it does not
verify current 11.2 match resources, a scored goal, every possible match, or
physical-phone performance.
