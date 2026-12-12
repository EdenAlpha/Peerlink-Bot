#pragma once
#include "bot_workers.h"

namespace peerlink::cost {
// Categories are name-based estimates, never a basis for changing scheduling.
inline int group(const workers::Task& t, int game) {
    if (t.tid == game) return 0;
    if (workers::worker_index(t.name) >= 0) return 1;
    if (!strncmp(t.name, "CriMana", 7) || !strncmp(t.name, "CRI Server Mana", 15)) return 2;
    if (!strncmp(t.name, "AudioTrack", 10) || !strncmp(t.name, "CRI Server Atom", 15)) return 3;
    if (!strncmp(t.name, "RenderThread", 12) || !strncmp(t.name, "RHIThread", 9)) return 4;
    if (!strncmp(t.name, "TaskGraph", 9)) return 5;
    return 6;
}

constexpr int max_tasks = 384;
constexpr int64_t budget_ns = 4'000'000;
inline int64_t stamp() {
    timespec t{};
    if (clock_gettime(CLOCK_MONOTONIC, &t)) return 0;
    return int64_t(t.tv_sec)*1'000'000'000 + t.tv_nsec;
}

// Self only. Called a few times on the service's diagnostics worker, never
// on the match thread. Abandon an incomplete scan instead of reporting zeros.
template<typename I>
int snapshot(I* dest, int game) {
    const auto start = stamp();
    const auto hz = sysconf(_SC_CLK_TCK);
    if (!start || hz <= 0 || hz > 100000 || game <= 1) return 0;
    DIR* dir = opendir("/proc/self/task");
    if (!dir) return 0;
    workers::Local source;
    int used = 2;
    bool found = false, complete = false;
    while (stamp() - start < budget_ns) {
        errno = 0;
        auto* entry = readdir(dir);
        if (!entry) { complete = !errno; break; }
        if (entry->d_name[0] == '.') continue;
        if (used >= 2 + max_tasks * 4) break;
        workers::Task t{};
        if (!source.read(atoi(entry->d_name),t)) continue;
        if (t.tid == game) found = true;
        dest[used++] = t.tid;
        dest[used++] = t.birth;
        dest[used++] = t.cpu;
        dest[used++] = group(t,game);
    }
    closedir(dir);
    const auto duration = stamp() - start;
    if (!complete || !found || duration < 0 || duration >= budget_ns) return 0;
    dest[0] = hz;
    dest[1] = duration / 1000;
    return used;
}
}
