#pragma once

#include <cstdint>

namespace peerlink {
// Called only on the game thread. The identity is compared, never dereferenced.
// Only restore a viewport whose enabled flag PeerLink actually changed.
struct HiddenPitch {
    uintptr_t changed_viewport = 0;

    enum class Action { None, Skip, Restore };
    Action action(uintptr_t viewport, bool live, bool drawing) {
        if (!viewport) return Action::None;
        if (changed_viewport != viewport) changed_viewport = 0;
        if (live && drawing) return Action::Skip;
        if (!live && changed_viewport) {
            if (!drawing) return Action::Restore;
            changed_viewport = 0;
        }
        return Action::None;
    }
    void applied(uintptr_t viewport, Action action) {
        changed_viewport = action == Action::Skip ? viewport : 0;
    }
};
} // namespace peerlink
