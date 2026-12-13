#include "bot_cpu_snapshot.h"
#include <cassert>
#include <atomic>
#include <chrono>
#include <thread>
#include <sys/syscall.h>
int main() {
    using namespace peerlink;
    workers::Task t{31,"Thread-6"};
    assert(cost::group(t,31)==0);
    assert(cost::group(t,32)==1);
    strcpy(t.name,"CriManaDecodeTh"); assert(cost::group(t,32)==2);
    strcpy(t.name,"AudioTrack"); assert(cost::group(t,32)==3);
    strcpy(t.name,"RenderThread"); assert(cost::group(t,32)==4);
    strcpy(t.name,"TaskGraphHP 2"); assert(cost::group(t,32)==5);
    strcpy(t.name,"Thread-600"); assert(cost::group(t,32)==6);
    int64_t data[cost::output_size];
    assert(!cost::snapshot(data,0));
    const int tid = static_cast<int>(syscall(SYS_gettid));
    strcpy(t.name,"bot-memory-samp"); assert(cost::group(t,32)==7);
    strcpy(t.name,"engine-runtime"); assert(cost::group(t,32)==8);
    std::atomic<bool> done{false};
    std::atomic<int> ready{0};
    std::thread threads[3];
    for (auto& thread:threads) thread = std::thread([&] {
        ++ready;
        while (!done) std::this_thread::sleep_for(std::chrono::milliseconds(1));
    });
    while (ready != 3) std::this_thread::yield();
    for (int limit : {2, cost::max_tasks}) {
        bool seen = false;
        for (int attempt=0; attempt<8 && !seen; ++attempt) {
            int n=cost::snapshot(data,tid,limit);
            if (!n || data[2]==cost::Deadline) continue;
            assert(n>=12 && data[0]>0 && data[1]<4000 && data[3]==0);
            if (limit==2) assert(n==12 && data[2]==cost::Capacity);
            else assert(n>=20 && data[2]==cost::Complete);
            for (int i=cost::header;i<n;i+=4) {
                if (i>cost::header) assert(data[i]>data[i-4]);
                if (data[i]==tid && data[i+3]==0) seen=true;
            }
        }
        assert(seen);
    }
    done = true;
    for (auto& thread:threads) thread.join();
    return 0;
}
