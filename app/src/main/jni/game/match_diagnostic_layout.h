#pragma once

#include "engine_version.h"
#include <cstdint>

namespace peerlink {
struct MatchDiagnosticLayout {
    uintptr_t command_service, service_vtable, controller_vtable;
    uintptr_t match, core_vtable, ball_vtable, simulation, player_bank;
};

inline constexpr MatchDiagnosticLayout kMatchDiagnostic1111{
    0x9a6a020, 0x98ae9e0, 0x98aedd0,
    0xa533ec0, 0x9899d50, 0x989a160, 0xa58de28, 0xa5909a0,
};
inline constexpr MatchDiagnosticLayout kMatchDiagnostic1120{
    0x9cf6bd8, 0x9b45790, 0x9b45b90,
    0xa7eec10, 0x9b30aa0, 0x9b30f10, 0xa848b98, 0xa84b710,
};

inline const MatchDiagnosticLayout *match_diagnostic_layout(int version) {
    switch (version) {
        case PEERLINK_ENGINE_1111: return &kMatchDiagnostic1111;
        case PEERLINK_ENGINE_1120: return &kMatchDiagnostic1120;
        default: return nullptr;
    }
}
} // namespace peerlink
