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
    // Match snapshots arrive every 500 ms. Allow two polls plus jitter.
    static constexpr int64_t staleNs = 1'250'000'000LL;
    int64_t changedAt = 0;
    bool owns = false, blocked = false;
public:
    enum class Event { None, Paused, Resumed, Unavailable, Lost, Stalled, Failed };
    bool held() const { return owns; }
    Event update(const VideoControl& api, uint32_t frame, int64_t now) {
        if (blocked && !owns) return Event::None;
        const bool reset = !frame || frame < last || now <= 0 || now < changedAt;
        if (reset) {
            first = last = 0;
            changedAt = 0;
        } else if (frame != last) {
            if (!first) first = frame;
            last = frame;
            changedAt = now;
        }
        // A missed signal or stopped match must release even when no
        // fresh service snapshots arrive. Never keep retrying a stalled pause.
        const bool stale = !reset && now - changedAt >= staleNs;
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
