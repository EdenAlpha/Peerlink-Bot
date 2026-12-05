#pragma once

#include <cstdint>

// A test-only policy for one headless 11.2 handoff. It does not establish
// that the event is appropriate for a stock opponent or a release build.
namespace peerlink::halftime_lab {
constexpr uint64_t kPostWaitMs = 0; // Lab experiment: compare immediate post handoff.

struct State {
    uintptr_t match = 0;
    uint64_t post_ms = 0;
    bool sent = false;
};
struct View {
    uintptr_t match;
    unsigned phase;
    unsigned subphase;
    bool post_flag;
    bool transition_flag;
    bool gate;
    bool headless_ready;
    bool idle_scene;
    uint64_t now_ms;
};

inline void observe_phase(State &state, uintptr_t match, unsigned phase) {
    if (!match || phase != 21 || (state.match && state.match != match)) state = {};
}
inline void observe_post(State &state, uintptr_t match, unsigned phase, uint64_t now) {
    if (!match || phase != 21 || !now) return;
    if (!state.match) { state.match = match; state.post_ms = now; }
}
inline bool ready(const State &state, const View &view) {
    return state.match && state.match == view.match && state.post_ms && !state.sent &&
        view.phase == 21 && view.subphase == 6 && view.post_flag && view.transition_flag &&
        !view.gate && view.headless_ready && view.idle_scene && view.now_ms >= state.post_ms &&
        view.now_ms - state.post_ms >= kPostWaitMs;
}

// This is an experiment, not a claim that changing the game mode is safe.
// Override only the single restart decision following our own observed
// halftime handoff, for this same match and within a bounded time window.
inline bool test_peer_restart(uintptr_t armed_match, uint64_t armed_ms,
                              uintptr_t match, unsigned phase, unsigned mode,
                              uint64_t now_ms) {
    return armed_match && armed_match == match && armed_ms && phase == 17 &&
        mode == 1 && now_ms >= armed_ms && now_ms - armed_ms <= 60000;
}
} // namespace peerlink::halftime_lab
