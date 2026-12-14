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
    unsigned consecutive_ = 0;
    bool recoveryBlocked_ = false;
    int64_t lastClean_ = 0;
    int64_t conservativeUntil_ = 0;
    uint32_t recoveries_ = 0;
    static constexpr int64_t recoveryGuard = 1500 * us;

public:
    int64_t guard() const { return guard_; }
    unsigned cooling() const { return cooldown_; }

    bool recovered(int64_t now) const { return now > 0 && now < conservativeUntil_ && !cooldown_; }
    void resetEvidence() { consecutive_ = 0; }
    uint32_t recoveries() const { return recoveries_; }

    // Only the live 60 Hz path calls this, after the original, unmodified
    // sleep. No extra sleep or timer is scheduled while collecting evidence.
    bool observeFallback(int64_t now, int64_t deadline, int64_t coarse, int64_t period, int64_t woke) {
        if (!cooldown_ || cooldown_ == UINT32_MAX || recoveryBlocked_) return false;
        // Do not learn from a previous slowdown, a clock discontinuity, a
        // short wait, a missed deadline or a change in the engine's rate.
        if (period != 16'666'666 || now <= 0 || now < backoffStarted_ ||
            now < conservativeUntil_ || backoffStarted_ > INT64_MAX - backoffNs_ ||
            deadline <= now || deadline - now > period + 20 * us ||
            coarse < 3'000'000 || coarse >= period ||
            deadline - now - coarse < 1850 * us || deadline - now - coarse > 2020 * us ||
            woke < now || woke >= deadline || woke - now < coarse ||
            woke - now - coarse > 250 * us) {
            consecutive_ = 0;
            return false;
        }
        if (now <= lastClean_ || now - lastClean_ > 40'000'000) consecutive_ = 0;
        lastClean_ = woke;
        if (++consecutive_ < 32) return false;
        // One early recovery per original backoff interval. Preserve a
        // larger safety margin and immediately return to fallback on a miss.
        consecutive_ = cooldown_ = stable_ = onTime_ = strikes_ = 0;
        conservativeUntil_ = backoffStarted_ + backoffNs_;
        guard_ = recoveryGuard;
        ++recoveries_;
        return true;
    }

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
        // If the first sign of scheduling pressure returns during a recovery,
        // use the original fallback for the rest of this thread's lifetime.
        // The regular policy still runs when its cooldown expires.
        if (target < conservativeUntil_ && lateness > 250 * us) {
            recoveryBlocked_ = true;
            cooldown_ = 600;
            backoffStarted_ = woke;
            backoffNs_ = 10'000'000'000LL;
            guard_ = maxGuard;
            stable_ = onTime_ = consecutive_ = strikes_ = 0;
            return;
        }
        if (woke >= deadline) {
            stable_ = onTime_ = 0;
            guard_ = std::min(maxGuard, lateness + 250 * us);
            // A single scheduler interruption should not consume the whole
            // match's savings. Back off on clusters, then re-probe cautiously.
            if (++strikes_ >= 3 || woke < conservativeUntil_ || woke - deadline > 2'000 * us) {
                consecutive_ = 0;
                cooldown_ = strikes_ >= 3 || woke < conservativeUntil_ ? 600 : 120;
                backoffStarted_ = woke;
                backoffNs_ = cooldown_ == 600 ? 10'000'000'000LL : 2'000'000'000LL;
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
            guard_ = std::max(woke < conservativeUntil_ ? recoveryGuard : minGuard, guard_ - 150 * us);
        }
    }
};
} // namespace peerlink
