#pragma once
#include "engine_version.h"
#include <cstdint>

namespace peerlink {
// Pinned against the original controller-mode selector and its world getters.
struct RestartLayout { uintptr_t world, phase, kind, side; };
inline constexpr RestartLayout kRestart1111{0x4d0, 0x3314, 0x34ac, 0x34b0};
inline constexpr RestartLayout kRestart1120{0x4d0, 0x36b4, 0x384c, 0x3850};
inline const RestartLayout *restart_layout(int version) {
    switch (version) {
        case PEERLINK_ENGINE_1111: return &kRestart1111;
        case PEERLINK_ENGINE_1120: return &kRestart1120;
        default: return nullptr;
    }
}
} // namespace peerlink
