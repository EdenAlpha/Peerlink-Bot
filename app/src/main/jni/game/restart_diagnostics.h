#pragma once
#include <cstdint>

struct PeerlinkRestartFrame {
    uint32_t phase, kind, side, selectedPlayer;
};
void peerlink_record_restart_frame(uintptr_t base, uintptr_t controller, uintptr_t decoded_slots);
// Called after the updated game's original frame increment, never by the
// polling thread. An invalid observation replaces any preceding one.
void peerlink_record_current_restart(uintptr_t base, uintptr_t controller, uint32_t localPad);
void peerlink_clear_current_restart();
// Returns only a game-thread observation for exactly the requested frame and
// controller; never carry a previous frame across a restart or disconnect.
bool peerlink_restart_state_for_frame(uintptr_t controller, uint32_t frame, PeerlinkRestartFrame *out);
#ifdef PEERLINK_ENGINE_LAB
struct PeerlinkRestartCacheInfo { uint32_t count, latestFrame; bool latestWorld, sameController, frozen; };
PeerlinkRestartCacheInfo peerlink_restart_cache_info(uintptr_t controller);
#endif
void peerlink_record_restart_comparison(uint32_t frame, uint16_t local, uint16_t peer);
void peerlink_flush_restart_trace();
