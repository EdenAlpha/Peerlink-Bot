#include "idle_room_pacer.h"
#include <cassert>
#include <cmath>
#include <future>
#include <thread>
using namespace std::chrono_literals;
using Pacer = peerlink::IdleRoomPacer;

int main() {
    assert(!Pacer::eligible(0) && !Pacer::eligible(30) && !Pacer::eligible(NAN));
    assert(Pacer::eligible(60) && Pacer::eligible(120) && !Pacer::eligible(241));
    static_assert(Pacer::period == 66666667ns);
    Pacer room;
    assert(!room.active());
    room.pace(1);
    assert(room.renew());
    room.pace(10);
    assert(!room.renew()); // refreshing the lease never resets a frame deadline
    room.pace(90);
    const auto first = room.release(false);
    assert(first.callbacks == 2 && first.thread_cpu_ns == 80);
    assert(first.window_ns >= Pacer::period.count());
    assert(!room.active());
    assert(room.renew());
    room.pace(123);
    auto waiting = std::async(std::launch::async, [&] { room.pace(234); });
    std::this_thread::sleep_for(3ms);
    room.release(true);
    assert(waiting.wait_for(1s) == std::future_status::ready);
    assert(!room.active() && !room.renew());
    room.pace(235);
    assert(room.release(false).callbacks == 0);

    // A lost room process must not depend on another message for recovery.
    Pacer expired;
    assert(expired.renew());
    expired.pace(1);
    std::this_thread::sleep_for(Pacer::lifetime + 1ms);
    expired.pace(2);
    assert(!expired.active() && expired.release(false).callbacks == 1);
    assert(expired.renew());
    expired.release(true);
    assert(!expired.renew());
}
