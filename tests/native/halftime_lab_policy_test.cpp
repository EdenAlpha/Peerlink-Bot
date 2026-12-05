#include "../../app/src/main/jni/game/halftime_lab_policy.h"
#include <cassert>

using namespace peerlink::halftime_lab;
int main() {
    State s{};
    View v{123, 21, 6, true, true, false, true, true, 6000};
    assert(!ready(s, v));
    observe_post(s, 123, 17, 1000);
    assert(!s.match);
    observe_post(s, 123, 21, 1000);
    assert(ready(s, v));
    auto bad = v; bad.match = 124; assert(!ready(s, bad));
    bad = v; bad.phase = 17; assert(!ready(s, bad));
    bad = v; bad.subphase = 5; assert(!ready(s, bad));
    bad = v; bad.post_flag = false; assert(!ready(s, bad));
    bad = v; bad.transition_flag = false; assert(!ready(s, bad));
    bad = v; bad.gate = true; assert(!ready(s, bad));
    bad = v; bad.headless_ready = false; assert(!ready(s, bad));
    bad = v; bad.idle_scene = false; assert(!ready(s, bad));
    bad = v; bad.now_ms = 1000; assert(ready(s, bad));
    bad = v; bad.now_ms = 999; assert(!ready(s, bad));
    s.sent = true;
    observe_post(s, 123, 21, 2000); // duplicate post must not rearm
    assert(!ready(s, v));
    observe_phase(s, 123, 17); // normal play starts a fresh epoch
    assert(!s.match && !s.sent);
    observe_post(s, 123, 21, 1000);
    assert(ready(s, v));
    observe_phase(s, 124, 21); // never apply a previous match's event
    assert(!s.match && !ready(s, v));

    assert(test_peer_restart(123, 1000, 123, 17, 1, 2000));
    assert(!test_peer_restart(0, 1000, 123, 17, 1, 2000));
    assert(!test_peer_restart(123, 0, 123, 17, 1, 2000));
    assert(!test_peer_restart(123, 1000, 124, 17, 1, 2000));
    assert(!test_peer_restart(123, 1000, 123, 21, 1, 2000));
    assert(!test_peer_restart(123, 1000, 123, 17, 37, 2000));
    assert(!test_peer_restart(123, 1000, 123, 17, 1, 999));
    assert(test_peer_restart(123, 1000, 123, 17, 1, 61000));
    assert(!test_peer_restart(123, 1000, 123, 17, 1, 61001));
}
