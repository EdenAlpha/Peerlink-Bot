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
    // Live fallback evidence comes from the ordinary sleep only.
    auto backoff = [&]() {
        FrameRest f;
        for (int i=0; i<3; i++) {
            auto t = f.plan(now,deadline,coarse,period);
            assert(t > 0);
            f.complete(t,deadline+1,deadline,true);
        }
        assert(f.cooling() == 600);
        return f;
    };
    auto evidence = [&](FrameRest& f, int i, int64_t offset=100000,
                        int64_t rate=16666666) {
        const auto start=deadline+period*(i+1);
        const auto end=start+coarse+2000000;
        assert(f.plan(start,end,coarse,rate)==0);
        return f.observeFallback(start,end,coarse,rate,start+coarse+offset);
    };
    {
        auto f=backoff();
        for (int i=0; i<31; ++i) assert(!evidence(f,i));
        assert(evidence(f,31));
        assert(!f.cooling() && f.recoveries()==1);
        const auto ns=deadline+period*33;
        assert(f.recovered(ns) && f.guard() >= 1500000);
        for (int i=0; i<90; ++i) {
            const auto start=ns+i*period;
            const auto end=start+coarse+2000000;
            const auto aim=f.plan(start,end,coarse,period);
            assert(aim >= start+coarse && aim <= end-1500000);
            f.complete(aim,aim+10,end,true);
        }
        const auto start=ns+90*period;
        const auto end=start+coarse+2000000;
        f.complete(f.plan(start,end,coarse,period),end+1,end,true);
        assert(f.cooling()==600 && !f.recovered(end+1));
        for(int i=124;i<240;++i) assert(!evidence(f,i));
        assert(f.recoveries()==1);
    }
    // A slow wake, even one well before the deadline, permanently disables
    // the early restart on this thread. The original timer still recovers.
    {
        auto f=backoff();
        for(int i=0;i<32;++i) assert(evidence(f,i)==(i==31));
        auto start=deadline+period*33;
        auto end=start+coarse+2000000;
        auto aim=f.plan(start,end,coarse,period);
        assert(aim>0 && aim+250001 < end);
        f.complete(aim,aim+250001,end,true);
        assert(f.cooling()==600);
        for(int i=34;i<306;++i) assert(!evidence(f,i));
        start+=11000000000LL;
        end=start+coarse+2000000;
        aim=f.plan(start,end,coarse,period);
        assert(aim>0 && !f.cooling() && !f.recovered(start));
        f.complete(aim,end+2500000,end,true);
        for(int i=0;i<60;++i){
            start+=period;
            end=start+coarse+2000000;
            assert(!f.plan(start,end,coarse,period));
            assert(!f.observeFallback(start,end,coarse,period,start+coarse+10000));
        }
        assert(f.recoveries()==1);
    }
    for (int scenario=0; scenario<7; ++scenario) {
        auto f=backoff();
        for(int i=0;i<31;++i) assert(!evidence(f,i));
        switch(scenario) {
        case 0: assert(!evidence(f,31,250001)); break;
        case 1: assert(!evidence(f,31,-1)); break;
        case 2: assert(!evidence(f,31,2000000)); break;
        case 3: assert(!evidence(f,31,0,33333333)); break;
        case 4: f.resetEvidence(); break;
        case 5: break; // stale history after a gap
        case 6: assert(!evidence(f,31,0,8333333)); break;
        }
        for(int i=36;i<67;++i) assert(!evidence(f,i));
        assert(evidence(f,67));
    }
    for(int i=0;i<40;++i) assert(!evidence(unsupported,i));
    assert(unsupported.cooling()==UINT32_MAX);
}
