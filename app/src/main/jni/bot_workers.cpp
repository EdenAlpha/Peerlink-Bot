#include "bot_cpu_snapshot.h"
#include <jni.h>
#include <mutex>
#include "bot_workers.h"

namespace {
using namespace peerlink::workers;
std::mutex guard;
Local local;
WorkerPool<Local> pool(local);
long hz;
int owner;
Task main_thread;
int64_t monotonic_ns() {
    timespec t{};
    if (clock_gettime(CLOCK_MONOTONIC,&t)) return 0;
    return int64_t(t.tv_sec)*1000000000LL+t.tv_nsec;
}
// One bounded lookup on the diagnostics thread. Subsequent samples read
// only the eight known task IDs, and never walk the rest of the phone.
bool discover(int game) {
    if (pool.owns()) return false;
    owner = 0;
    hz = sysconf(_SC_CLK_TCK);
    const int64_t start = monotonic_ns();
    if (hz <= 0 || hz > 100000 || !start || !local.read(game,main_thread)) return false;
    DIR* d = opendir("/proc/self/task");
    if (!d) return false;
    Group fresh{};
    int entries = 0;
    bool success = false;
    while (++entries <= 512 && monotonic_ns() - start < 25000000) {
        errno=0;
        auto* e = readdir(d);
        if (!e) { success = !errno; break; }
        if (e->d_name[0] == '.') continue;
        const int tid = atoi(e->d_name);
        Task live;
        if (!local.read(tid,live)) continue;
        const int i = worker_index(live.name);
        if (i < 0) continue;
        if (fresh[i].tid) break;
        fresh[i] = live;
    }
    closedir(d);
    if (!success || !cohort(fresh,game,hz)) return false;
    pool.tasks = fresh;
    owner = game;
    return true;
}
bool valid_main(int game) {
    Task live;
    return owner > 1 && owner == game && local.read(game,live) && live.same(main_thread) &&
           live.nice == balanced && local.normal(game);
}
}
extern "C" JNIEXPORT jlongArray JNICALL
Java_com_peerlink_app_bot_LocalBotWorkers_counters(JNIEnv *env, jobject, jint game, jboolean first, jboolean active) {
    const std::lock_guard<std::mutex> lock(guard);
    if ((first && !discover(game)) || !valid_main(game) || bool(active)!=pool.owns()) return nullptr;
    jlong values[count+1];
    values[0]=hz;
    for (int i=0; i<count; ++i) {
        const Task& saved = pool.tasks[i];
        Task live;
        if (!local.read(saved.tid,live) || !saved.same(live) ||
            live.nice != (active ? balanced : original) || !local.normal(live.tid)) return nullptr;
        values[i+1]=live.cpu;
    }
    auto result=env->NewLongArray(count+1);
    if (result) env->SetLongArrayRegion(result,0,count+1,values);
    return result;
}
extern "C" JNIEXPORT jboolean JNICALL
Java_com_peerlink_app_bot_LocalBotWorkers_equalize(JNIEnv *, jobject, jint game) {
    const std::lock_guard<std::mutex> lock(guard);
    return valid_main(game) && pool.apply(game,hz);
}
extern "C" JNIEXPORT jboolean JNICALL
Java_com_peerlink_app_bot_LocalBotWorkers_restore(JNIEnv *, jobject) {
    const std::lock_guard<std::mutex> lock(guard);
    return pool.restore();
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_com_peerlink_app_bot_EngineRuntime_nativeBotCpuSnapshot(JNIEnv *env, jobject, jint tid) {
    jlong result[2 + peerlink::cost::max_tasks * 4];
    const int size = peerlink::cost::snapshot(result,tid);
    if (!size) return nullptr;
    jlongArray data = env->NewLongArray(size);
    if (data) env->SetLongArrayRegion(data,0,size,result);
    return data;
}
