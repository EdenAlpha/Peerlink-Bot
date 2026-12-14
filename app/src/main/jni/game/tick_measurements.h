#pragma once

#include <algorithm>
#include <atomic>
#include <cstdint>
#include <mutex>

namespace peerlink {

enum class LiveWait : uint8_t { Other, Fallback, Recovered };

struct TickWindow {
    uint32_t fallback_samples = 0, recovered_samples = 0, recovered_late = 0;
    int64_t fallback_pacing_ns = 0, recovered_pacing_ns = 0;
    uint32_t ticks = 0, over_budget = 0, cpu_samples = 0, gap_samples = 0, long_gaps = 0;
    int64_t budget_ns = 0, elapsed_ns = 0, cpu_ns = 0, cpu_sampled_elapsed_ns = 0;
    // Misses on which CPU time alone already exceeded the deadline are a
    // lower bound on what shortening runnable waits alone cannot fix.
    uint32_t late_cpu_samples = 0, late_cpu_over_budget = 0;
    int64_t late_cpu_ns = 0, late_off_cpu_ns = 0;
    int64_t max_elapsed_ns = 0, max_gap_ns = 0, pacing_to_tick_ns = 0;
    uint32_t pacing_samples = 0, runqueue_attempts = 0, runqueue_samples = 0;
    uint32_t pacing_cpu_samples = 0;
    int64_t pacing_cpu_ns = 0, pacing_cpu_elapsed_ns = 0;
    int64_t runqueue_wait_ns = 0, runqueue_sampled_elapsed_ns = 0;
    uint32_t late_queue_samples = 0;
    int64_t late_queue_cpu_ns = 0, late_queue_wait_ns = 0, late_queue_other_ns = 0;
};

// One selected engine thread produces these measurements. A sampler drains
// completed ticks only. A racing read may omit a tick but can never block play.
class TickMeasurements {
public:
    uint64_t selection() const { return selected_.load(std::memory_order_acquire); }

    void select(uint32_t tid) {
        std::lock_guard<std::mutex> lock(mutex_);
        if (static_cast<uint32_t>(selection()) == tid) return;
        window_ = {};
        previous_start_ = 0;
        selected_.store((static_cast<uint64_t>(++generation_) << 32) | tid, std::memory_order_release);
    }

    void record(uint64_t token, uint64_t frame, int64_t pacing, int64_t start,
                int64_t elapsed, int64_t budget, int64_t cpu, bool sampled_wait = false,
                int64_t wait = -1, int64_t pacing_cpu = -1,
                LiveWait kind = LiveWait::Other, bool late_wake = false) {
        if (!static_cast<uint32_t>(token) || start <= 0 || elapsed <= 0 || budget <= 0) return;
        std::unique_lock<std::mutex> lock(mutex_, std::try_to_lock);
        if (!lock || token != selection()) return;
        auto &w = window_;
        ++w.ticks;
        w.elapsed_ns += elapsed;
        w.budget_ns += budget;
        w.max_elapsed_ns = std::max(w.max_elapsed_ns, elapsed);
        if (elapsed > budget) ++w.over_budget;
        if (cpu >= 0 && cpu <= elapsed) {
            ++w.cpu_samples;
            w.cpu_ns += cpu;
            w.cpu_sampled_elapsed_ns += elapsed;
            if (elapsed > budget) {
                ++w.late_cpu_samples;
                if (cpu > budget) ++w.late_cpu_over_budget;
                w.late_cpu_ns += cpu;
                w.late_off_cpu_ns += elapsed - cpu;
            }
        }
        if (sampled_wait) ++w.runqueue_attempts;
        if (sampled_wait && wait >= 0 && wait <= elapsed) {
            ++w.runqueue_samples;
            w.runqueue_wait_ns += wait;
            w.runqueue_sampled_elapsed_ns += elapsed;
            // Use only the same late ticks for all three buckets. A delayed
            // procfs read can straddle a context switch outside this interval.
            // Drop inconsistent samples instead of clamping the residual.
            if (elapsed > budget && cpu >= 0 && cpu <= elapsed && wait <= elapsed - cpu) {
                ++w.late_queue_samples;
                w.late_queue_cpu_ns += cpu;
                w.late_queue_wait_ns += wait;
                w.late_queue_other_ns += elapsed - cpu - wait;
            }
        }
        if (pacing > 0 && start >= pacing) {
            ++w.pacing_samples;
            w.pacing_to_tick_ns += start - pacing;
            // This interval includes the limiter and any other work before
            // the tick. A sleep or a preemption costs wall time, not CPU.
            if (pacing_cpu >= 0 && pacing_cpu <= start - pacing) {
                ++w.pacing_cpu_samples;
                w.pacing_cpu_ns += pacing_cpu;
                w.pacing_cpu_elapsed_ns += start - pacing;
                if (kind == LiveWait::Fallback) {
                    ++w.fallback_samples;
                    w.fallback_pacing_ns += pacing_cpu;
                } else if (kind == LiveWait::Recovered) {
                    ++w.recovered_samples;
                    w.recovered_pacing_ns += pacing_cpu;
                    if (late_wake) ++w.recovered_late;
                }
            }
        }
        if (previous_start_ && frame == previous_frame_ + 1 && start > previous_start_) {
            const int64_t gap = start - previous_start_;
            ++w.gap_samples;
            w.max_gap_ns = std::max(w.max_gap_ns, gap);
            if (gap > previous_budget_ + previous_budget_ / 2) ++w.long_gaps;
        }
        previous_start_ = start;
        previous_frame_ = frame;
        previous_budget_ = budget;
    }

    TickWindow drain(uint32_t tid) {
        std::lock_guard<std::mutex> lock(mutex_);
        if (!tid || tid != static_cast<uint32_t>(selection())) return {};
        const auto result = window_;
        window_ = {};
        return result;
    }
private:
    std::atomic<uint64_t> selected_{0};
    std::mutex mutex_;
    uint32_t generation_ = 0;
    uint64_t previous_frame_ = 0;
    int64_t previous_start_ = 0, previous_budget_ = 0;
    TickWindow window_;
};
} // namespace peerlink
