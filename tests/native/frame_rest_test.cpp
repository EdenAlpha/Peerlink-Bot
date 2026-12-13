#include "../../app/src/main/jni/game/frame_rest.h"
#include <cassert>
#include <limits>

int main() {
    using peerlink::FrameRest;
    constexpr int64_t now = 100000000000000LL;
    constexpr int64_t period = 16666666;
    constexpr int64_t deadline = now + 15000000;
    constexpr int64_t coarse = 13000000;
    FrameRest r;
    assert(!r.plan(0, deadline, coarse, period));
    assert(!r.plan(now, now, coarse, period));
    assert(!r.plan(now, deadline, coarse, 0));
    assert(!r.plan(now, deadline, coarse, 1000000000));
    assert(!r.plan(now, deadline, coarse, 14000000));
    assert(!r.plan(now, deadline, 1000000, period));
    assert(!r.plan(now, deadline, coarse + 1900000, period));
    assert(!r.plan(now, deadline, coarse - 100000, period));
    assert(!r.plan(now, std::numeric_limits<int64_t>::max(), coarse, period));
    for (int i=0;i<500;i++) {
        const auto t = r.plan(now, deadline, coarse, period);
        assert(t >= now + coarse + 150000 && t <= deadline - 330000);
        r.complete(t,t + 80000,deadline,true);
    }
    assert(r.guard()==330000);
    auto t=r.plan(now,deadline,coarse,period);
    r.complete(t,deadline-10000,deadline,true);
    assert(r.guard()>330000);
    for (int miss=1;miss<=20;++miss) {
        t=r.plan(now,deadline,coarse,period);
        assert(t>0);
        r.complete(t,deadline+1,deadline,true);
        assert(!r.cooling());
        for(int n=0;n<120;++n) {
            t=r.plan(now,deadline,coarse,period);
            assert(t>0);
            r.complete(t,t+50'000,deadline,true);
        }
    }
    for (int miss=1;miss<=3;++miss) {
        t=r.plan(now,deadline,coarse,period);
        assert(t>0);
        r.complete(t,deadline+1,deadline,true);
        if (miss<3) assert(!r.cooling());
    }
    assert(r.cooling()==600 && r.guard()==1750000);
    for (int n=0;n<600;++n) assert(!r.plan(now,deadline,coarse,period));
    t=r.plan(now,deadline,coarse,period);
    assert(t>0);
    r.complete(t,deadline+2'000'001,deadline,true);
    for (int n=0;n<120;++n) assert(!r.plan(now,deadline,coarse,period));
    assert(r.plan(now,deadline,coarse,period)>0);
    for (int failure=0;failure<2;++failure) {
        FrameRest f;
        const auto target=f.plan(now,deadline,coarse,period);
        f.complete(target,failure ? target-1 : target+10,deadline,failure!=0);
        assert(f.cooling()==UINT32_MAX);
        assert(!f.plan(now,deadline,coarse,period));
    }
    // A busy phone can go for many seconds without reaching the long sleep.
    // Test both paths with a monotonic clock and sparse eligible calls.
    for (int misses : {1,3}) {
        FrameRest sparse;
        const auto woke = deadline + (misses == 1 ? 2'000'001 : 1);
        for (int i=0; i<misses; ++i) {
            const auto planned = sparse.plan(now,deadline,coarse,period);
            assert(planned > 0);
            sparse.complete(planned,woke,deadline,true);
        }
        const auto duration = misses == 1 ? 2'000'000'000LL : 10'000'000'000LL;
        const auto due = woke + duration;
        const auto wait = deadline - now;
        assert(!sparse.plan(due-1,due+wait-1,coarse,period));
        assert(!sparse.plan(due,due+wait,coarse,200'000'000));
        assert(sparse.plan(due+1,due+1+wait,coarse,period) == due+1+wait-1'750'000);
        assert(!sparse.cooling());
    }
    FrameRest unsupported;
    const auto first = unsupported.plan(now,deadline,coarse,period);
    unsupported.complete(first,first,deadline,false);
    assert(!unsupported.plan(now+70'000'000'000LL,deadline+70'000'000'000LL,coarse,period));
    assert(unsupported.cooling() == UINT32_MAX);
    for (int i=0;i<40000;i+=7) {
        FrameRest f;
        for (int jitter=0;jitter<2200;jitter+=53) {
            const auto req=static_cast<int64_t>(i)*1000;
            const auto end=now+req+2000000;
            const auto t=f.plan(now+jitter*1000,end,req,period);
            if(t) assert(t>=now+jitter*1000+req+150000 && t<=end-330000 && end<=now+jitter*1000+period+20000);
        }
    }
}
