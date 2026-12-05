# Current 11.2 match-resource lab

The isolated original-mode lab started a match and passed halftime with 30 files from the currently installed 11.2 game staged into both bot resource locations. Each file was checked against the current-game manifest before the test. Both games were recorded in mode 37 and their recorded match checks agreed through the beginning of the second half. This is a single controlled match, not evidence that the file set is complete for every team or scene.

This follow-up lab adds a pinned current-file manifest and an app-private verified cache. It reuses matching private copies, tries readable installed-game sources through the existing local/Prime path, verifies content before replacing an app-private alias, and leaves installed game files unchanged. If a required pinned file is unavailable, this lab fails rather than silently starting with an older or incomplete set. It does not start a network download. JVM tests cover replacement, preservation on bad input and reuse.

The code builds and all 237 JVM tests pass. Automatic acquisition from an unrooted physical phone, all match scenes, full-time room return and production behavior remain unverified. No user-facing release is claimed.

The controlled updated-file run later recorded a goal. All 357 recorded checks agreed, including 164 after halftime and 107 after the first goal input event. The stock game subsequently displayed a kick dialog for idle or unnatural inputs. The test controls had remained paused after the goal; this is consistent with inactivity but the dialog does not distinguish the two stated reasons. This run did not reach full time and does not prove general synchronization or rematch behavior. The raw test recording is retained privately, not in this repository.
