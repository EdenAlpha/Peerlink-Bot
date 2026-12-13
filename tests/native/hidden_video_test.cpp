#include "../../app/src/main/jni/game/hidden_video.h"
#include <cassert>
#include <climits>
using peerlink::HiddenVideo;
using peerlink::VideoControl;
using Event = HiddenVideo::Event;

static int ready = 1, paused = 0, writes = 0;
static bool refuse = false;
static VideoControl api{
    []() { return ready; },
    []() { return paused; },
    [](int value) { ++writes; if (!refuse) paused = value; }
};
static constexpr int64_t ms = 1000000;

int main() {
    HiddenVideo h;
    assert(h.update({}, 0, 0) == Event::None);
    assert(h.update(api, 109, ms) == Event::None);
    assert(h.update(api, 116, 251*ms) == Event::None);
    assert(h.update(api, 122, 501*ms) == Event::Paused);
    assert(h.held() && paused == 1 && writes == 1);
    // An ordinary 500 ms poll interval must never end the trial.
    for (int i=1; i<=65; ++i)
        assert(h.update(api, 122, (501+16*i)*ms) == Event::None);
    assert(h.update(api, 149, 1571*ms) == Event::None && h.held());
    assert(h.update(api, 0, 1600*ms) == Event::Resumed && !h.held());
    assert(writes == 2 && !paused);
    assert(h.update(api, 150, 1620*ms) == Event::None);
    assert(h.update(api, 163, 2130*ms) == Event::Paused);
    assert(h.update(api, 1, 2140*ms) == Event::Resumed && !paused);
    assert(h.update(api, 25, 2200*ms) == Event::None);
    assert(h.update(api, 38, 2700*ms) == Event::Paused);
    assert(h.update(api, 38, 3950*ms) == Event::Stalled && !paused);
    assert(h.update(api, 52, 4500*ms) == Event::None);
    assert(h.update(api, 64, 5000*ms) == Event::None && !paused);
    assert(writes == 6);
    HiddenVideo external;
    paused = 1;
    external.update(api, 1, ms);
    assert(external.update(api, 15, 500*ms) == Event::Unavailable);
    assert(external.update(api, 0, 502*ms) == Event::None && paused && writes == 6);
    HiddenVideo missing;
    missing.update({}, 1, ms);
    assert(missing.update({}, 9, 12*ms) == Event::Unavailable);
    HiddenVideo lost;
    paused = 0;
    lost.update(api, 1, ms);
    assert(lost.update(api, 9, 501*ms) == Event::Paused);
    paused = 0;
    assert(lost.update(api, 9, 511*ms) == Event::Lost && !lost.held());
    assert(lost.update(api, 17, 1012*ms) == Event::None && writes == 7);
    HiddenVideo failed;
    refuse = true;
    failed.update(api, 1, ms);
    assert(failed.update(api, 11, 501*ms) == Event::Failed && !failed.held());
    assert(failed.update(api, 27, 1000*ms) == Event::None && writes == 8);
    HiddenVideo clock;
    refuse = false;
    clock.update(api, 1, ms);
    assert(clock.update(api, 10, 100*ms) == Event::Paused);
    assert(clock.update(api, 11, 0) == Event::Resumed && !paused);
}
