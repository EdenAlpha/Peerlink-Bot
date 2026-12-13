#include "../../app/src/main/jni/game/match_setup_timeout_lab.h"

#include "../../app/src/main/jni/game/preview_policy.h"

#include <cassert>

int main() {
    constexpr uint64_t start = 12345;
    // Preview 26 held even an actionable menu for the first 95 seconds.
    // Checking for that menu is safe while the original task waits for a peer.
    using peerlink::hold_team_preview;
    using namespace peerlink_preview;
    const View available{true, 7, 6, true, true, true, false, false};
    auto try_menu = [&](const View &view, bool extra, int settings, uint64_t elapsed) {
        return hold_team_preview(extra, settings, start, start + elapsed)
            ? Action::Wait : decide(view);
    };
    assert(try_menu(available, false, 2, 0) == Action::Continue);
    assert(try_menu(available, false, 2, 5000) == Action::Continue);
    assert(try_menu(available, false, 2, 94999) == Action::Continue);
    auto opening = available;
    opening.menu_state = 3;
    assert(try_menu(opening, false, 2, 5000) == Action::Wait);
    assert(try_menu(opening, true, 2, 95000) == Action::Wait);
    auto other = available;
    other.preview_leaf = false;
    assert(try_menu(other, false, 2, 5000) == Action::Wait);
    assert(try_menu(other, false, 4, 95000) == Action::Wait);
    assert(try_menu(available, true, 2, 94999) == Action::Wait);
    assert(try_menu(available, true, 2, 95000) == Action::Continue);
    assert(try_menu(available, true, 4, 12000) == Action::Continue);
    assert(!hold_team_preview(true, 2, start, start - 1));

    // The real opponent may still be in its game-plan countdown after 90 s.
    assert(!peerlink::lab_settings_sync_timed_out(2, start, start + 90000));
    assert(!peerlink::lab_settings_sync_timed_out(2, start, start + 180000));
    assert(!peerlink::lab_settings_sync_timed_out(2, start, start + 239999));
    assert(peerlink::lab_settings_sync_timed_out(2, start, start + 240000));
    // A completed original exchange must never be reported as a timeout.
    assert(!peerlink::lab_settings_sync_timed_out(4, start, start + 240001));
    assert(!peerlink::lab_settings_sync_timed_out(2, start, start - 1));
}
