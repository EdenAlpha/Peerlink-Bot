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

    using Request = peerlink::PitchRequest;
    using Mode = Request::Mode;
    assert(Request::read(Request::encode(true, 500), 500) == Mode::Live);
    assert(Request::read(Request::encode(false, -1), 500) == Mode::Restore);
    assert(Request::read(Request::encode(false, 750), 749) == Mode::Retain);
    assert(Request::read(Request::encode(false, 750), 750) == Mode::Restore);
    assert(Request::read(Request::encode(false, 750), 0) == Mode::Restore);
    assert(Request::read(Request::encode(false, 0), 500) == Mode::Restore);
    assert(pitch.action(first, false, true, true) == Action::None);
    pitch.applied(first, Action::Skip);
    for (int i=0; i<600; ++i) assert(pitch.action(first, false, false, true)==Action::None);
    assert(pitch.action(first, true, false)==Action::None);
    assert(pitch.action(first, false, false)==Action::Restore);
    pitch.applied(first,Action::Restore);
    assert(pitch.changed_viewport==0);
    pitch.applied(first, Action::Skip);
    assert(pitch.action(first, false, true, true)==Action::None);
    assert(pitch.changed_viewport==0); // a scene restored drawing
    pitch.applied(first, Action::Skip);
    assert(pitch.action(second, false, true, true)==Action::None);
    assert(pitch.changed_viewport==0); // never hide or restore a new viewport
}
