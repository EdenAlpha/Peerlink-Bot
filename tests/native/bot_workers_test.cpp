#include "bot_workers.h"
#include <cassert>
#include <map>
#include <sys/syscall.h>
using namespace peerlink::workers;

struct Fake {
    std::map<int,Task>* rows;
    int* writes;
    int deny = 0;
    int realtime = 0;
    bool allowed = true;
    bool ignore = false;
    bool normal(int tid) const { return tid != realtime; }
    bool reversible() const { return allowed; }
    bool read(int tid, Task& task) const {
        if (!rows->count(tid)) return false;
        task = rows->at(tid);
        return true;
    }
    bool set(int tid,int value) {
        ++*writes;
        if (tid==deny && value==balanced) return false;
        if (!ignore) rows->at(tid).nice = value;
        return true;
    }
};

int main() {
    Task actual{};
    assert(Local{}.read(static_cast<int>(syscall(SYS_gettid)),actual));
    assert(actual.birth>0 && actual.nice==getpriority(PRIO_PROCESS,0));
    Task p{};
    assert(parse("123 (a b)c) R 1 2 3 4 5 6 7 8 9 10 5 24 9 2 0 -20 2 1 370 0",123,p));
    assert(p.cpu==29 && p.nice==-20 && p.birth==370 && !strcmp(p.name,"a b)c"));
    assert(!parse("123 (a b)c) R 1 2",123,p));
    assert(!parse("123 (Thread-6) S",123,p));
    assert(worker_index("Thread-60")==-1 && worker_index("AudioTrack")==-1);
    Group g{};
    std::map<int,Task> rows;
    int writes=0;
    for(int i=0;i<count;++i) {
        auto& t=g[i];
        t.tid=100+i;
        snprintf(t.name,sizeof(t.name),"Thread-%u",static_cast<unsigned>(i+6)%100);
        t.birth=100+i;
        t.nice=original;
        rows[t.tid]=t;
    }
    rows[999]=Task{999,"GameThread",balanced,10,2};
    assert(cohort(g,999,100) && !cohort(g,101,100));
    auto stale=g;
    stale[3].birth+=200;
    assert(!cohort(stale,999,100));
    stale=g;
    stale[1].tid=g[0].tid;
    assert(!cohort(stale,999,100));
    stale=g;
    stale[2].nice=-18;
    assert(!cohort(stale,999,100));
    auto run=[&](Fake fake) {
        WorkerPool<Fake> pool(fake);
        pool.tasks=g;
        return pool;
    };
    assert(!run({&rows,&writes,0,0,false}).apply(999,100));
    assert(!run({&rows,&writes,0,103}).apply(999,100));
    rows[101].birth++;
    assert(!run({&rows,&writes}).apply(999,100));
    rows[101].birth--;
    rows[999].nice=-14;
    assert(!run({&rows,&writes}).apply(999,100));
    rows[999].nice=balanced;
    assert(writes==0);
    for(int i=0;i<count;++i){
        auto pool=run({&rows,&writes,100+i});
        assert(!pool.apply(999,100));
        assert(!pool.owns() && pool.matches(false));
    }
    auto ignored=run({&rows,&writes,0,0,true,true});
    assert(!ignored.apply(999,100) && !ignored.owns());
    auto pool=run({&rows,&writes});
    assert(pool.apply(999,100) && pool.matches(true));
    assert(!pool.apply(999,100));
    assert(pool.restore() && pool.matches(false));
    assert(pool.apply(999,100));
    rows[102].nice=-17;
    rows[105].birth++;
    rows.erase(103);
    assert(!pool.restore() && pool.owns());
    assert(rows[102].nice==-17 && rows[105].nice==balanced && rows[107].nice==original);
    rows[103]=Task{103,"replacement",balanced,81,3};
    assert(pool.restore() && !pool.owns());
    assert(rows[103].nice==balanced && rows[999].nice==balanced);
}
