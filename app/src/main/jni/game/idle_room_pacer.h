#pragma once

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <mutex>

namespace peerlink {
// This clock is for the unoccupied room only. A confirmed seat check renews
// the short lease. Losing the owner or any session activity restores normal
// pacing. Never skip work or run catch-up iterations after an interruption.
class IdleRoomPacer {
public:
    using Clock = std::chrono::steady_clock;
    // Room occupancy and connection notifications arrive on a separate thread.
    // Releasing the lease interrupts this wait immediately.
    static constexpr int targetHz = 8;
    static constexpr auto period = std::chrono::nanoseconds(1'000'000'000 / targetHz);
    static constexpr auto lifetime = std::chrono::seconds(8);
    struct Stats {
        uint64_t callbacks = 0;
        uint64_t rests = 0;
        int64_t rest_ns = 0;
        int64_t window_ns = 0;
        int64_t thread_cpu_ns = 0;
    };

    bool active() const { return enabled_.load(std::memory_order_acquire); }

    // Return true just once per new interval, not on every seat poll.
    bool renew() {
        std::lock_guard<std::mutex> lock(mutex_);
        if (retired_) return false;
        const auto now = Clock::now();
        until_ = now + lifetime;
        if (active()) return false;
        next_ = {};
        previous_cpu_ = 0;
        start_ = now;
        ++generation_;
        enabled_.store(true, std::memory_order_release);
        return true;
    }

    Stats release(bool retire) {
        std::lock_guard<std::mutex> lock(mutex_);
        retired_ |= retire;
        if (active()) stop(Clock::now());
        const auto out = stats_;
        stats_ = {};
        return out;
    }

    static bool eligible(float hz) { return hz > 30.0f && hz <= 240.0f; }

    // One caller, the bot's own frame scheduler. CPU time comes from that
    // thread, while wall time includes all intervening work and waits.
    void pace(int64_t cpu_ns) {
        std::unique_lock<std::mutex> lock(mutex_);
        if (!active()) return;
        auto now = Clock::now();
        if (now >= until_) { stop(now); return; }
        ++stats_.callbacks;
        if (cpu_ns > 0 && previous_cpu_ > 0 && cpu_ns >= previous_cpu_)
            stats_.thread_cpu_ns += cpu_ns - previous_cpu_;
        previous_cpu_ = cpu_ns;
        if (now < next_) {
            const auto generation = generation_;
            const auto target = next_ < until_ ? next_ : until_;
            changed_.wait_until(lock, target, [&] { return !active() || generation != generation_; });
            if (!active() || generation != generation_) return;
            ++stats_.rests;
            const auto wake = Clock::now();
            stats_.rest_ns += ns(wake - now);
            now = wake;
            if (now >= until_) { stop(now); return; }
        }
        next_ = now + period;
    }

private:
    static int64_t ns(Clock::duration d) {
        return std::chrono::duration_cast<std::chrono::nanoseconds>(d).count();
    }
    void stop(Clock::time_point now) {
        enabled_.store(false, std::memory_order_release);
        stats_.window_ns += ns(now - start_);
        changed_.notify_all();
    }
    std::atomic<bool> enabled_{false};
    std::mutex mutex_;
    std::condition_variable changed_;
    bool retired_ = false;
    uint64_t generation_ = 0;
    Clock::time_point next_{}, start_{}, until_{};
    int64_t previous_cpu_ = 0;
    Stats stats_;
};
} // namespace peerlink
