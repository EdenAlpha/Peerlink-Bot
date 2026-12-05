#include "../../app/src/main/jni/game/room_mode_lab_policy.h"
#include <cassert>
int main() {
    using peerlink::room_mode_lab::allowed;
    assert(allowed(10, 1, 37));
    assert(allowed(10, 37, 37));
    assert(!allowed(9, 1, 37));
    assert(!allowed(11, 1, 37));
    assert(!allowed(10, 8, 37));
    assert(!allowed(10, 1, 1));
}
