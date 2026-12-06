#include "../../app/src/main/jni/game/match_setup_timeout_lab.h"

#include <cassert>

int main() {
    constexpr uint64_t start = 12345;
    // The real opponent may still be in its game-plan countdown after 90 s.
    assert(!peerlink::lab_settings_sync_timed_out(2, start, start + 90000));
    assert(!peerlink::lab_settings_sync_timed_out(2, start, start + 180000));
    assert(!peerlink::lab_settings_sync_timed_out(2, start, start + 239999));
    assert(peerlink::lab_settings_sync_timed_out(2, start, start + 240000));
    // A completed original exchange must never be reported as a timeout.
    assert(!peerlink::lab_settings_sync_timed_out(4, start, start + 240001));
    assert(!peerlink::lab_settings_sync_timed_out(2, start, start - 1));
}
