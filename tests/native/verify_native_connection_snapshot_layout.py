"""Check pinned pre-match session and transport snapshot anchors.

Usage: python3 verify_native_connection_snapshot_layout.py LIBUE4_11_1_1 LIBUE4_11_2_0
"""
import sys
from verify_native_client_layout import Binary


def verify(binary, digest, session_getter, channel_getter, frame_getter, lock, unlock,
           fallback_table, fallback_methods, turn_table, turn_methods):
    assert binary.sha256 == digest, "Unexpected engine digest"
    assert binary.words(session_getter, 6) == (
        0xA9BD7BFD, 0xF9000BF5, 0xA9024FF4, 0x910003FD, 0xF9408809, 0xD503201F,
    )  # strategy pointer at session + 0x110
    assert binary.words(channel_getter, 5) == (
        0xA9BE7BFD, 0xA9014FF4, 0x910003FD, 0x2A0103F3, 0xAA0003F4,
    )
    assert binary.words(frame_getter + 8, 2) == (0x88DFFD00, 0xD65F03C0)
    assert binary.words(lock, 5) == (0xA9BD7BFD, 0xA90157F6, 0xA9024FF4, 0x910003FD, 0xAA0003F3)
    assert binary.words(unlock + 12, 1) == (0xD61F0220,)
    for table, methods in ((fallback_table, fallback_methods), (turn_table, turn_methods)):
        for slot, target in enumerate(methods):
            assert binary.relative_relocation(table + 8 * slot) == target


verify(Binary(sys.argv[1]),
       "2cea0c85344d7d7f295aea1c2353621f02db78dbccd888a0a21a0508ac330659",
       0x7CEDEE8, 0x7CEE08C, 0x2F4B5BC, 0x2F39738, 0x8C1F0D0,
       0x992E570, (0x7D35960, 0x7D35994, 0x7D359D0),
       0x992E858, (0x7D3B64C, 0x7D3B6B8, 0x7D3B734))
verify(Binary(sys.argv[2]),
       "1549fbfb7d1db03ddf226751396e6e26524de737179c86d16e93e0cb46a498c4",
       0x7EAC8C8, 0x7EACA6C, 0x2F965CC, 0x2F84748, 0x8E59C50,
       0x9BCAAC0, (0x7EF4344, 0x7EF4378, 0x7EF43B4),
       0x9BCADA8, (0x7EFA030, 0x7EFA09C, 0x7EFA118))
print("Verified pinned session-state, channel, lock, frame, and transport anchors")
