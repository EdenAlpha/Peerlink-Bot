#pragma once

#include <atomic>
#include <cstddef>
#include <cstdint>

// One writer per direction (TUN reader or peer reader). No packet contents,
// storage, clock calls, locking or callbacks. Only published ticks cross threads.
// These are UDP payload sizes. For ordinary IPv4 a 54-byte IP packet contains
// a 26-byte UDP payload. The cadence is empirical and also occurs on errors.
struct alignas(64) MatchPacketPattern {
    std::atomic<uint64_t> phase_ms{0};
    std::atomic<uint64_t> closing_ms{0};

    // Opening pattern learned from room captures. Both phones must report
    // complementary roles before either can rely on these observations.
    std::atomic<uint64_t> short_ms{0}, long_ms{0};

    void observe(size_t bytes, uint64_t now) noexcept {
        ++index;
        if (bytes == 256) {
            setup_time = now;
            short_start = 0;
            setup_ready = false;
        } else if (setup_time && now - setup_time <= 8'000) {
            if (bytes == 64) setup_ready = true;
            if (setup_ready) {
                if (bytes == 14) short_start = now;
                if ((bytes == 27 || bytes == 37) && short_start && now - short_start <= 2'000) {
                    short_ms.store(short_start, std::memory_order_relaxed);
                    setup_time = 0;
                }
                if (bytes == 266 || bytes == 272) {
                    long_ms.store(now, std::memory_order_relaxed);
                    setup_time = 0;
                }
            }
        }
        if (bytes == 63) ++base_count;
        if (bytes == 76 || bytes == 77 || bytes == 82) {
            const auto span = index - last_index;
            const auto elapsed = now - last_time;
            if (last_index && span >= 12 && span <= 16 &&
                base_count - last_base >= 9 && elapsed >= 300 && elapsed <= 770) {
                phase_ms.store(now, std::memory_order_relaxed);
            }
            last_index = index;
            last_time = now;
            last_base = base_count;
        }
        if (bytes == 26) {
            if (now - first_close > 650 || index - first_index > 14 || !close_count) {
                first_close = now;
                first_index = index;
                close_count = 0;
            }
            if (++close_count == 6) closing_ms.store(now, std::memory_order_relaxed);
        }
    }

private:
    uint64_t index = 0, last_index = 0, base_count = 0, last_base = 0, last_time = 0;
    uint64_t first_close = 0, first_index = 0;
    uint64_t setup_time = 0, short_start = 0;
    bool setup_ready = false;
    unsigned close_count = 0;
};
