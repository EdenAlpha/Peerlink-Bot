#include "game_work_mailbox.h"
#include "tick_measurements.h"

#include <cassert>
#include <future>
#include <thread>

using peerlink::GameWorkMailbox;
using peerlink::GameWorkSample;
using namespace std::chrono_literals;

static void test_tick_measurements() {
    {
        peerlink::TickMeasurements meter;
        meter.select(12);
        const auto token=meter.selection();
        using peerlink::LiveWait;
        meter.record(token, 1, 100, 190, 4, 100, 4, false, -1, 19, LiveWait::Fallback);
        meter.record(token, 2, 200, 290, 5, 100, 5, false, -1, 10, LiveWait::Recovered, true);
        meter.record(token, 3, 300, 390, 5, 100, 5, false, -1, 9, LiveWait::Recovered);
        meter.record(token, 4, 400, 490, 5, 100, 5, false, -1, 91, LiveWait::Recovered);
        meter.record(token, 5, 500, 590, 5, 100, 5, false, -1, 6);
        const auto w=meter.drain(12);
        assert(w.pacing_cpu_samples==4 && w.pacing_cpu_ns==44);
        assert(w.recovered_samples==2 && w.recovered_late==1 && w.recovered_pacing_ns==19);
        assert(w.fallback_samples==1 && w.fallback_pacing_ns==19);
        assert(meter.drain(12).recovered_samples==0);
    }
    peerlink::TickMeasurements timing;
    timing.select(19);
    const auto first = timing.selection();
    timing.record(first, 40, 80, 100, 8, 20, 6, true, 1, 0);
    timing.record(first, 41, 110, 130, 22, 20, 12, false, -1, 9);
    assert(!timing.drain(20).ticks);
    auto w = timing.drain(19);
    assert(w.ticks == 2 && w.over_budget == 1 && w.elapsed_ns == 30 && w.budget_ns == 40);
    assert(w.max_elapsed_ns == 22 && w.cpu_ns == 18 && w.cpu_sampled_elapsed_ns == 30 && w.cpu_samples == 2);
    assert(w.gap_samples == 1 && w.long_gaps == 0 && w.max_gap_ns == 30);
    assert(w.runqueue_samples == 1 && w.runqueue_attempts == 1 && w.runqueue_wait_ns == 1 && w.runqueue_sampled_elapsed_ns == 8);
    assert(w.late_cpu_samples == 1 && w.late_cpu_over_budget == 0);
    assert(w.late_cpu_ns == 12 && w.late_off_cpu_ns == 10);
    assert(!w.late_queue_samples); // the only sampled tick was on time
    peerlink::TickMeasurements split;
    split.select(91);
    for (auto wait : {6, 10, 11, -1}) {
        split.record(split.selection(), 50, 100, 200, 22, 20, 12, true, wait);
    }
    split.record(split.selection(), 51, 200, 300, 22, 20, -1, true, 5);
    split.record(split.selection(), 52, 300, 400, 22, 20, 12, false, 5);
    split.record(split.selection(), 53, 400, 500, 20, 20, 12, true, 5);
    auto sample = split.drain(91);
    assert(sample.late_queue_samples == 2);
    assert(sample.late_queue_cpu_ns == 24 && sample.late_queue_wait_ns == 16);
    assert(sample.late_queue_other_ns == 4);
    assert(split.drain(91).late_queue_samples == 0);
    assert(w.pacing_samples == 2 && w.pacing_to_tick_ns == 40);
    assert(w.pacing_cpu_samples == 2 && w.pacing_cpu_ns == 9 && w.pacing_cpu_elapsed_ns == 40);
    assert(!timing.drain(19).ticks);

    timing.select(19);
    assert(timing.selection() == first);
    // A drain preserves the previous start and budget. Missing engine frames
    // are excluded from gap counts. An invalid CPU clock cannot alter wall statistics.
    timing.record(first, 42, 0, 161, 5, 40, -1, true, -1, 3);
    timing.record(first, 44, 300, 200, 17, 35, 18, true, 18);
    w = timing.drain(19);
    assert(w.ticks == 2 && !w.cpu_samples && !w.pacing_samples);
    assert(!w.pacing_cpu_samples && !w.pacing_cpu_ns && !w.pacing_cpu_elapsed_ns);
    assert(w.runqueue_attempts == 2 && !w.runqueue_samples && !w.runqueue_wait_ns);
    assert(w.gap_samples == 1 && w.long_gaps == 1 && w.max_gap_ns == 31);

    timing.select(0);
    timing.record(first, 45, 220, 230, 9, 20, 6);
    timing.select(19);
    const auto second = timing.selection();
    assert(second != first && !timing.drain(19).ticks);
    timing.record(first, 45, 220, 230, 9, 20, 6);
    timing.record(second, 46, 240, 260, 9, 15, 6, false, -1, 21);
    w = timing.drain(19);
    assert(w.ticks == 1 && !w.gap_samples && w.cpu_ns == 6);
    assert(!w.pacing_cpu_samples && w.pacing_samples == 1);
    assert(!w.late_cpu_samples && !w.late_cpu_ns && !w.late_off_cpu_ns);

    // Equal to budget is on time. A missing or impossible CPU clock must
    // never turn a late tick into an inferred CPU or scheduling problem.
    timing.record(second, 47, 0, 300, 15, 15, 15);
    timing.record(second, 48, 0, 320, 16, 15, 15);
    timing.record(second, 49, 0, 340, 22, 15, 17);
    timing.record(second, 50, 0, 370, 17, 15, -1);
    timing.record(second, 51, 0, 390, 17, 15, 18);
    w = timing.drain(19);
    assert(w.ticks == 5 && w.over_budget == 4 && w.cpu_samples == 3);
    assert(w.late_cpu_samples == 2 && w.late_cpu_over_budget == 1);
    assert(w.late_cpu_ns == 32 && w.late_off_cpu_ns == 6);
}

int main() {
    test_tick_measurements();
    GameWorkMailbox mailbox;
    GameWorkSample sample;
    assert(mailbox.wait(0, sample, 0ms) == GameWorkMailbox::Stopped);

    const auto first = mailbox.select_thread(42);
    assert(GameWorkMailbox::thread_id(first) == 42);
    assert(mailbox.wait(first, sample, 0ms) == GameWorkMailbox::Idle);
    mailbox.publish(first, {10, 8, 30});
    mailbox.publish(first, {20, 11, 35});
    assert(mailbox.wait(first, sample, 0ms) == GameWorkMailbox::Sample);
    assert(sample.start_ns == 20 && sample.elapsed_ns == 11 && sample.budget_ns == 35);
    assert(mailbox.wait(first, sample, 0ms) == GameWorkMailbox::Idle);

    auto awaiting_frame = std::async(std::launch::async, [&] {
        GameWorkSample local;
        return mailbox.wait(first, local, 5s);
    });
    const auto second = mailbox.select_thread(42);
    assert(second != first);
    mailbox.publish(first, {50, 8, 35});
    assert(mailbox.wait(second, sample, 0ms) == GameWorkMailbox::Idle);
    assert(awaiting_frame.wait_for(1s) == std::future_status::ready);
    assert(awaiting_frame.get() == GameWorkMailbox::Stopped);

    mailbox.publish(second, {60, 9, 35});
    mailbox.select_thread(0);
    assert(mailbox.wait(second, sample, 0ms) == GameWorkMailbox::Stopped);
    assert(mailbox.wait(mailbox.selection(), sample, 0ms) == GameWorkMailbox::Stopped);
}
