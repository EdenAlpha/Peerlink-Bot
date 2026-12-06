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
The public release path and legacy-engine timeout are unchanged. The test
guest's manually staged game files depend on root and do not establish a
working unrooted installation path.
