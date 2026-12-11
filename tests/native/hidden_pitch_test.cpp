#include "hidden_pitch.h"
#include <cassert>

int main() {
    using Action = peerlink::HiddenPitch::Action;
    peerlink::HiddenPitch pitch;
    constexpr uintptr_t first = 101, second = 102;

    assert(pitch.action(first, false, true) == Action::None);
    assert(pitch.action(first, true, false) == Action::None);
    assert(pitch.action(first, false, false) == Action::None);
    assert(pitch.action(first, true, true) == Action::Skip);
    assert(pitch.changed_viewport == 0);  // An unverified write owns nothing.
    pitch.applied(first, Action::Skip);
    assert(pitch.action(first, true, false) == Action::None);
    assert(pitch.action(0, false, false) == Action::None);
    assert(pitch.action(first, false, false) == Action::Restore);
    pitch.applied(first, Action::Restore);
    assert(pitch.action(first, false, true) == Action::None);

    pitch.applied(first, Action::Skip);
    assert(pitch.action(second, false, false) == Action::None);
    assert(pitch.changed_viewport == 0);
    pitch.applied(second, Action::Skip);
    assert(pitch.action(second, false, true) == Action::None);
    assert(pitch.changed_viewport == 0);
}
