#pragma once

#include <cstdint>

namespace peerlink {
// Publish one value so the game thread cannot observe a new phase with
// an old expiry. The default and invalid clock readings restore drawing.
struct PitchRequest {
    enum class Mode { Restore, Live, Retain };
    static constexpr int64_t live = -1;
    static int64_t encode(bool active, int64_t until_ms) {
        return active ? live : (until_ms > 0 ? until_ms : 0);
    }
    static Mode read(int64_t request, int64_t now_ms) {
        if (request == live) return Mode::Live;
        if (now_ms > 0 && request > now_ms) return Mode::Retain;
        return Mode::Restore;
    }
};

// Called only on the game thread. The identity is compared, never dereferenced.
// Only restore a viewport whose enabled flag PeerLink actually changed.
struct HiddenPitch {
    uintptr_t changed_viewport = 0;

    enum class Action { None, Skip, Restore };
    Action action(uintptr_t viewport, bool live, bool drawing, bool retain = false) {
        if (!viewport) return Action::None;
        if (changed_viewport != viewport) changed_viewport = 0;
        if (live && drawing) return Action::Skip;
        if (!live && changed_viewport) {
            // Retention never starts a skip or fights a scene that resumed drawing.
            if (!drawing) return retain ? Action::None : Action::Restore;
            changed_viewport = 0;
        }
        return Action::None;
    }
    void applied(uintptr_t viewport, Action action) {
        changed_viewport = action == Action::Skip ? viewport : 0;
    }
};
} // namespace peerlink
