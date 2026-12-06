#pragma once

#include <cstdint>

namespace peerlink {

// The settings task can start before the opponent sees its two-minute game
// plan countdown. Allow that countdown and startup/transition time to finish.
// This is a bounded laboratory timeout, not proof that an exchange succeeded.
constexpr uint64_t kLabSettingsSyncTimeoutMs = 240000;

constexpr bool lab_settings_sync_timed_out(int state, uint64_t started_ms, uint64_t now_ms) {
    return state != 4 && now_ms >= started_ms &&
        now_ms - started_ms >= kLabSettingsSyncTimeoutMs;
}

} // namespace peerlink
