# Stock eFootball 11.2 halftime investigation

The experimental 11.2 test app created rooms and played against the stock
game. Two matches reached halftime with matching recorded checks. Neither
reached verified second-half play after the automatic countdown: the stock
screen stayed black and the match eventually returned to the room. The lab
handoff sender returning success did not establish event delivery or recovery.

In a two-sided, sampled recording of one stall, both engines entered their
second-half state with the tick gate closed. A later gate observation found
the stock game's gate-owner flags at 0 and the bot's at 3. In a further run,
the bot's gate briefly opened and then closed when its wait-provider returned
2. The observation does not identify the upstream cause or establish a safe
gameplay fix. Frida was present during these observations and may change timing.

The game also froze before halftime in separate runs, including one without
Frida. Two such runs stopped at 15:01 with no game-side controls; active
controls passed that point in subsequent runs. This is a test-setup lead,
not a demonstrated explanation for every disconnect.

A diagnostic probe crashed the stock game inside the Frida agent; it was
removed. Separately, an oversized lab upload exceeded the controller's Linux
argument-size limit and terminated the GitHub phone. The controller fix is
backed up on `codex/test-phone-command-size-fix` in the lab repository.

The immediate-handoff change in this branch removes a five-second lab-only
delay as an experiment. It compiled and its policy test passed, but it has not
been installed or tested against the stock game. It must not be treated as a
release fix. Private raw recordings and packet captures are not published to
this public repository.
