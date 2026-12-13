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
    unsigned onTime_ = 0;
    unsigned cooldown_ = 0;
    int64_t backoffStarted_ = 0;
    int64_t backoffNs_ = 0;

public:
    int64_t guard() const { return guard_; }
    unsigned cooling() const { return cooldown_; }

    int64_t plan(int64_t now, int64_t deadline, int64_t coarse, int64_t period) {
        if (now <= 0 || deadline <= now || period < 8'000'000 || period > 42'000'000 ||
            coarse < 3'000'000 || coarse >= period || deadline - now > period + 20 * us)
            return 0;
        if (cooldown_ == UINT32_MAX) return 0;
        if (cooldown_) {
            // The stock coarse sleep may run only a few times per second.
            // Keep the original call limit, but cap the delay by elapsed
            // monotonic time. Only a normal eligible sleep can re-probe.
            if (now < backoffStarted_ || now - backoffStarted_ < backoffNs_) {
                --cooldown_;
                return 0;
            }
            cooldown_ = 0;
        }
        const auto headroom = deadline - now - coarse;
        // Only the verified long-sleep path leaves a 2 ms margin. Never
        // extend an already late call or trust an implausible clock value.
        if (headroom > 2'020 * us || headroom < guard_ + minWin) return 0;
        return deadline - guard_;
    }

    void complete(int64_t target, int64_t woke, int64_t deadline, bool ok) {
        if (!ok || woke < target) {
            // An unsupported timer or invalid clock must never be retried.
            cooldown_ = UINT32_MAX;
            return;
        }
        const auto lateness = woke - target;
        if (woke >= deadline) {
            stable_ = onTime_ = 0;
            guard_ = std::min(maxGuard, lateness + 250 * us);
            // A single scheduler interruption should not consume the whole
            // match's savings. Back off on clusters, then re-probe cautiously.
            if (++strikes_ >= 3 || woke - deadline > 2'000 * us) {
                cooldown_ = strikes_ >= 3 ? 600 : 120;
                backoffStarted_ = woke;
                backoffNs_ = strikes_ >= 3 ? 10'000'000'000LL : 2'000'000'000LL;
                strikes_ = 0;
                guard_ = maxGuard;
            }
            return;
        }
        if (strikes_ && ++onTime_ >= 120) strikes_ = onTime_ = 0;
        if (lateness + 100 * us > guard_) {
            guard_ = std::min(maxGuard, lateness + 200 * us);
            stable_ = 0;
        } else if (++stable_ >= 45) {
            stable_ = 0;
            guard_ = std::max(minGuard, guard_ - 150 * us);
        }
    }
};
} // namespace peerlink
