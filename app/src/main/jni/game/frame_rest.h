#pragma once

#include <algorithm>
#include <cstdint>

namespace peerlink {
// Game-thread only. The engine still owns the deadline and the final wait.
// All units are ns. A zero plan always means use the unmodified sleep.
class FrameRest {
    static constexpr int64_t us = 1000;
    static constexpr int64_t minGuard = 330 * us;
    static constexpr int64_t maxGuard = 1750 * us;
    static constexpr int64_t minWin = 150 * us;
    int64_t guard_ = 650 * us;
    unsigned stable_ = 0;
    unsigned strikes_ = 0;
    unsigned cooldown_ = 0;

public:
    int64_t guard() const { return guard_; }
    unsigned cooling() const { return cooldown_; }

    int64_t plan(int64_t now, int64_t deadline, int64_t coarse, int64_t period) {
        if (now <= 0 || deadline <= now || period < 8'000'000 || period > 42'000'000 ||
            coarse < 3'000'000 || coarse >= period || deadline - now > period + 20 * us)
            return 0;
        if (cooldown_) { if (cooldown_ != UINT32_MAX) --cooldown_; return 0; }
        const auto headroom = deadline - now - coarse;
        // Only the verified long-sleep path leaves a 2 ms margin. Never
        // extend an already late call or trust an implausible clock value.
        if (headroom > 2'020 * us || headroom < guard_ + minWin) return 0;
        return deadline - guard_;
    }

    void complete(int64_t target, int64_t woke, int64_t deadline, bool ok) {
        if (!ok || woke < target || woke >= deadline) {
            stable_ = 0;
            guard_ = maxGuard;
            // Stay with the stock wait after errors or repeated late wakes.
            if (!ok || woke < target || ++strikes_ >= 3) cooldown_ = UINT32_MAX;
            else cooldown_ = 120;
            return;
        }
        const auto lateness = woke - target;
        if (lateness + 130 * us > guard_) {
            guard_ = std::min(maxGuard, lateness + 250 * us);
            stable_ = 0;
        } else if (++stable_ >= 60) {
            stable_ = 0;
            guard_ = std::max(minGuard, guard_ - 100 * us);
        }
    }
};
} // namespace peerlink
