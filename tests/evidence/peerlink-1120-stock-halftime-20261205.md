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
delay as an experiment. It compiled, its policy test passed, and it was tested
against the unmodified game on a replacement Android test phone. The first
half reached frame 5,249, with recorded checks agreeing through frame 5,238.
The automatic halftime countdown was allowed to expire without pressing a
button. The bot recorded the original post event and experimental sender in
the same millisecond, then left halftime while still connected. The stock
display stayed black and no second-half advancement was recorded; the bot
subsequently reported a transport failure. The initiating side and upstream
cause remain unresolved. This experiment did not establish a fix and must
not be released as one. Private recordings and packet captures are not
published to this public repository.

The replacement phone completed the official game installation, allowing
direct comparison with the bot's 30 staged 11.1.1 match files. All 30 differ
from the files of the same names in that 11.2.0 installation. A comparison
tool self-check and independent SHA-256 checks confirmed the result; all 30
current hashes agree with the earlier December 3 Play record.
The installed game's downloaded database update also differs from the older
11.2 update the lab bot used. Neither difference proves the cause of the
halftime stall. A match using the current resources is still needed before
claiming they fix it; replacing both types together would not isolate which
one mattered.

A subsequent controlled file-staging attempt preserved the older files,
copied all 30 current files into separate laboratory storage, verified every
copy against the game installation, and linked those copies into both engine
resource directories. It kept the previously selected December 3 database
update unchanged. The app's older-resource verifier correctly reported these
files as different and left them in place; the audit's `known=0/30` therefore
means the old manifest did not recognize them, not that the current files
were missing. The room opened and the stock game joined, but this attempt
ended before kickoff. The bot's observed original settings task stayed in
state 2 with the observed exchange-ready byte unset, while the prior
half-reaching attempt progressed to state 4. The log does not establish why
the settings exchange failed or whether the file change caused it; input and
other match timing were not controlled. It therefore does not test halftime.
The old file links have been restored and the current files remain preserved
for further investigation. No additional account transfer was used.

An offline CPK comparison found 62 entries in each of the two 11.2 data
updates, of which 60 have identical stored payloads. All 45 known database
tables present in both were byte-identical, including the decoded player and
team tables. The two differing decoded entries were the player appearance
table and a player-card filename-conversion table. Their effect on match
setup or halftime has not been established. These results do not establish
that the updates are interchangeable.

After restoring the older match resources, another real-game comparison
reached kickoff and recorded equal checks through frame 1,755, then stopped
advancing and disconnected; this attempt did not reach halftime. The ferry
continued to log packets in both directions for roughly 35 seconds after the
last matching check. Those are ferry-boundary observations, not proof that
the game consumed every packet, and they do not establish why play stopped.
This run used less frequent game-side control than the halftime-reaching
run. Therefore it does not isolate the cause of this earlier stop, nor does
it prove that the current-file pre-kickoff failure was caused by those files.

A following run with repeated game-side movement passed the earlier
15-minute stop, but later froze and disconnected before halftime. The stock
game displayed its explicit kick message covering inactivity OR unnatural
repeated inputs; the message does not distinguish between them. The test
controller had stopped sending movement too early because it incorrectly used
the native command frame as a match-clock estimate after a goal. This was a
test-control error; the run cannot establish a halftime result. A new
disposable controller uses the visible match clock, fails closed if it cannot
read the clock, stops at 38:00 or on halftime, and pauses when a goal is
detected. Its recognition and cutoff were checked against saved screenshots;
its effect on a complete match remains to be tested.

A later run reached halftime without that controller recording a movement;
therefore inactivity alone does not explain every earlier stop. The game and
bot produced 252 matching recorded checks through frame 6804, then entered
halftime at frame 6828. A separate read-only 100 ms sampler watched both
processes on the rooted disposable test phone, without attaching a debugger or
writing their memory. After the normal countdown, both processes' observed
demo-manager state briefly indicated activity and a non-null managed object.
The exact identity and events of that object were not captured.

The bot's observed restart-block byte briefly cleared, its tick gate opened,
and its frame advanced from 6828 to 6830 before the block and closed gate
returned. On the stock side the block remained set and gate closed throughout
the observations after the restart activity; the sampled frame stayed 6828.
For approximately 134 seconds after the stock demo-manager activity ended,
all 1,335 stock samples showed that blocked state and all 1,334 bot samples
showed it had stopped again. Samples cannot rule out shorter transitions.
The game screen was black, and the bot later observed a match-data transport
failure with the initiating side unknown. This is a restart failure after a
matching first half, not evidence of a checksum mismatch or a proven network
root cause.

Original 11.2 game code has a restart state machine that checks a completion
byte before clearing the block. Previous successful two-bot experiments saw
the completion flag set and the block cleared; this stock-game recording did
not sample the completion byte or state machine, so it does not establish
which prerequisite failed or whether any particular event was absent. A
revised read-only observer adds those fields and passed its local self-test
and a test-phone read of both processes. Raw match logs remain private.

A subsequent stock-game attempt failed before kickoff while the game waited
for its opponent's settings. The bot used the restored older 30-file set, as
did the preceding halftime-reaching match. In this failed attempt the bot's
settings task stayed in state 2 with its exchange-ready byte at 0 until the
connection failed. In the preceding run the same task reached state 4. Thus
this failure occurs with the older files too; the prior failure with current
files cannot be attributed to their replacement on that evidence alone.
The ferry captured traffic in both directions during the wait, but those
boundary counts do not prove that the game consumed the data or explain why
the task did not become ready.

The laboratory build deliberately held the preview for 35 seconds as a
timing experiment while the native settings exchange remained pending. Both
a failed start and the halftime-reaching start occurred with that hold, so its
causal effect is unknown. A separate laboratory comparison removes only that
added hold and retains the native settings task and halftime experiment.
The Android debug build and existing unit-test task passed. The comparison
build is not a release, and its effect has not yet been established.

The no-delay comparison also failed before kickoff. Read-only samples from
both processes showed their settings tasks in state 2 with the exchange-ready
byte unset before the bot's connection ended. The manual navigation between
the game screens was slow in these attempts, and exact tap times were not
saved, so a test-induced timeout remained plausible. This does not establish
that the 35-second hold caused the failure.

The exact prior halftime-reaching APK was then restored and its installed
SHA-256 verified. A screen-recognition helper recorded its navigation times
and pressed the game-plan confirmation promptly after the screen appeared.
Both sides completed settings, reached kickoff, and recorded matching checks
through frame 5130. The test controls stopped before halftime. The game and
bot reached the break at frame 5152, but the stock display again went black
after the automatic countdown; the bot reached only frame 5154.

This run's read-only sampler captured the previously missing restart fields.
The stock game's completion byte became 1 and the transition reached state 4;
for approximately 149.7 seconds, 1,487 samples showed completion=1,
state=4, and the restart block set, while the stock frame remained 5152. The
bot reached state 0 and frame 5154, then stopped. The first completion
condition was therefore met in this run; the freeze was in a later part of
the restart. Static inspection of the pinned game binary shows state 4 invokes
the active service's vtable method at +0x108 and only clears the block when
that method returns true. A live read-only probe identified that method as
engine offset 0x7168ed4 on both sides while the match was stalled. No method
return values or internal queue contents were recorded in this run, so the
reason the stock transition stayed in state 4 remains unproven. The bot later
observed a transport failure; the initiating side remains unknown.
