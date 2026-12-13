#pragma once
#include <cstdint>

namespace peerlink {
struct VideoControl {
    int32_t (*ready)(){};
    int32_t (*paused)(){};
    void (*pause)(int32_t){};
    bool available() const { return ready && paused && pause && ready() == 1; }
};

// The service publishes a command frame only during controllable play.
// Only the game thread reads or changes the bot's movie subsystem.
class HiddenVideo {
    uint32_t first = 0, last = 0;
    unsigned unchanged = 0;
    bool owns = false, blocked = false;
public:
    enum class Event { None, Paused, Resumed, Unavailable, Lost, Stalled, Failed };
    bool held() const { return owns; }
    Event update(const VideoControl& api, uint32_t frame) {
        if (blocked && !owns) return Event::None;
        const bool reset = !frame || frame < last;
        if (reset) {
            first = last = unchanged = 0;
        } else if (frame == last) {
            if (unchanged < 15) ++unchanged;
        } else {
            if (!first) first = frame;
            last = frame;
            unchanged = 0;
        }
        // A missed signal or stopped match must release even when no
        // fresh service snapshots arrive. Never keep retrying a stalled pause.
        const bool stale = unchanged >= 15;
        if (stale && !owns) { first = 0; return Event::None; }
        if (!owns && (reset || frame - first < 8)) return Event::None;
        if (!api.available()) {
            blocked = true;
            owns = false;
            return Event::Unavailable;
        }
        if (!owns) {
            if (api.paused() != 0) { blocked = true; return Event::Unavailable; }
            api.pause(1);
            if (api.paused() != 1) { blocked = true; return Event::Failed; }
            owns = true;
            return Event::Paused;
        }
        if (api.paused() != 1) {
            owns = false;
            blocked = true;
            return Event::Lost;
        }
        if (!reset && !stale) return Event::None;
        api.pause(0);
        owns = false;
        if (api.paused() != 0) { blocked = true; return Event::Failed; }
        if (stale) { blocked = true; return Event::Stalled; }
        return Event::Resumed;
    }
};
} // namespace peerlink
