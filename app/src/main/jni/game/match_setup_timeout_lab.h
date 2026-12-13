#pragma once

#include <cstdint>

namespace peerlink {

// The normal path starts checking the menu immediately. The earlier slow
// game-plan comparison is useful only when a player opts in to more time.
// This controls polling the menu, never the result of the settings exchange.
constexpr uint64_t kExtraSetupTimeMs = 95'000;
constexpr bool hold_team_preview(bool extra_time, int settings, uint64_t started_ms, uint64_t now_ms) {
    return extra_time && settings != 4 && now_ms >= started_ms &&
        now_ms - started_ms < kExtraSetupTimeMs;
}

// The settings task can start before the opponent sees its two-minute game
// plan countdown. Allow that countdown and startup/transition time to finish.
// This is a bounded laboratory timeout, not proof that an exchange succeeded.
constexpr uint64_t kLabSettingsSyncTimeoutMs = 240000;

constexpr bool lab_settings_sync_timed_out(int state, uint64_t started_ms, uint64_t now_ms) {
    return state != 4 && now_ms >= started_ms &&
        now_ms - started_ms >= kLabSettingsSyncTimeoutMs;
}

} // namespace peerlink
