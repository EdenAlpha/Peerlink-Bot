#pragma once

#include <cstdint>

// Isolated 11.2 experiment for the observed 1-v-1 Dream Team room only.
// Other modes must remain unsupported until separately verified.
namespace peerlink::room_mode_lab {
inline bool allowed(uint32_t category, uint8_t before, uint8_t mapped) {
    return category == 10 && (before == 1 || before == 37) && mapped == 37;
}
}
