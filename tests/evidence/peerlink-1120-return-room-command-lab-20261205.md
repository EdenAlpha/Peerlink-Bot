# 11.2 return-to-room command investigation

A controlled match with the current resource set reached full time, 0–0. All 402 recorded comparisons agreed, including 210 after halftime. The native 11.2 result observer first recorded NOERR/NO. The bot's later server result probe recorded NOERR/YES, then the old engine was released. The room still returned ERR_ALREADY_MATCH with the previous session after the game came back. The raw recording and export are retained privately.

The pinned 11.2 engine has a CmdReturnRoom request constructor at 0x7a48b80 and vtable at 0x9b8d540. Its JSON serializer at 0x7a48c80 and binary serializer at 0x7a48d44 both build `room_id` containing `id`. The PeerLink room driver's own source has no prior CMD_RETURN_ROOM call. Existing logs do not establish whether the embedded game engine independently transmitted that command.

This isolated lab adds a guarded request with that serialized body, only after a NOERR/YES server result for the finished game. It retries transient failures with a 15-second interval, and does not pretend an error is success. This is a hypothesis: server acceptance, room reopening, future rematches and physical-device behavior have not yet been tested. It is not a released fix.

The isolated debug APK compiled and 238 JVM tests passed, including coverage that the command is not sent before a confirmed result and that transient errors are rate-limited. No live server test of the return command has been performed. The exact pinned request shape is verified from the original serializers, not from a successful response.
