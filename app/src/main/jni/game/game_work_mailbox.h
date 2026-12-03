#pragma once

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <mutex>

namespace peerlink {

struct GameWorkSample {
    int64_t start_ns = 0;
    int64_t elapsed_ns = 0;
    int64_t budget_ns = 0;
};

// The main game thread never waits for the hint worker. A stalled worker
// receives the newest completed tick when it catches up.
class GameWorkMailbox {
public:
    enum WaitResult { Stopped, Sample, Idle };

    uint64_t select_thread(uint32_t tid) {
        const std::lock_guard<std::mutex> lock(mutex_);
        const uint64_t next = (static_cast<uint64_t>(++generation_) << 32) | tid;
        sample_ = {};
        selection_.store(next, std::memory_order_release);
        changed_.notify_one();
        return next;
    }

    uint64_t selection() const { return selection_.load(std::memory_order_acquire); }
    static uint32_t thread_id(uint64_t token) { return static_cast<uint32_t>(token); }

    void publish(uint64_t token, GameWorkSample sample) {
        {
            const std::unique_lock<std::mutex> lock(mutex_, std::try_to_lock);
            if (!lock || token != selection() || thread_id(token) == 0) return;
            sample_ = sample;
        }
        changed_.notify_one();
    }

    WaitResult wait(uint64_t token, GameWorkSample &out, std::chrono::milliseconds timeout) {
        const auto stopped = [&] { return thread_id(token) == 0 || token != selection(); };
        std::unique_lock<std::mutex> lock(mutex_);
        if (!changed_.wait_for(lock, timeout, [&] { return stopped() || sample_.start_ns != 0; }))
            return Idle;
        if (stopped()) return Stopped;
        out = sample_;
        sample_ = {};
        return Sample;
    }

private:
    std::mutex mutex_;
    std::condition_variable changed_;
    std::atomic<uint64_t> selection_{0};
    uint32_t generation_ = 0;
    GameWorkSample sample_;
};

} // namespace peerlink
