#include "bot_cpu_snapshot.h"
#include <cassert>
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
    int64_t data[2+cost::max_tasks*4];
    assert(!cost::snapshot(data,0));
    const int tid = static_cast<int>(syscall(SYS_gettid));
    for (int attempt=0;attempt<4;++attempt) {
        int n=cost::snapshot(data,tid);
        if (!n) continue;
        assert(n>=6 && data[0]>0 && data[1]<4000);
        for (int i=2;i<n;i+=4) if (data[i]==tid && data[i+3]==0) return 0;
    }
    return 1;
}
