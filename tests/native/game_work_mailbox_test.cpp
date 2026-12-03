#include "game_work_mailbox.h"

#include <cassert>
#include <future>
#include <thread>

using peerlink::GameWorkMailbox;
using peerlink::GameWorkSample;
using namespace std::chrono_literals;

int main() {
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
