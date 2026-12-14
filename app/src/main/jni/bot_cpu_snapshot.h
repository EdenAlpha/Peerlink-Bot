#pragma once
#include "bot_workers.h"
#include <algorithm>

namespace peerlink::cost {
// Categories are name-based estimates, never a basis for changing scheduling.
inline int group(const workers::Task& t, int game) {
    if (t.tid == game) return 0;
    if (workers::worker_index(t.name) >= 0) return 1;
    if (!strncmp(t.name, "CriMana", 7) || !strncmp(t.name, "CRI Server Mana", 15)) return 2;
    if (!strncmp(t.name, "AudioTrack", 10) || !strncmp(t.name, "CRI Server Atom", 15)) return 3;
    if (!strncmp(t.name, "RenderThread", 12) || !strncmp(t.name, "RHIThread", 9)) return 4;
    if (!strncmp(t.name, "TaskGraph", 9)) return 5;
    // Some Android releases preserve the tail of a long Java thread name.
    if (!strcmp(t.name, "bot-memory-samp") || !strcmp(t.name, "-memory-sampler") ||
        !strcmp(t.name, "bot-performance") || !strcmp(t.name, "rformance-hints")) return 7;
    if (!strcmp(t.name, "engine-runtime")) return 8;
    return 6;
}

constexpr int max_tasks = 384;
constexpr int64_t budget_ns = 4'000'000;
// Never extend the read loop. A task read or descheduling may finish after
// the cutoff. Keep the rows already gathered, with explicit partial coverage,
// only while their timestamp skew is below 0.5% of the shortest 4 s sample.
constexpr int64_t max_age_ns = 20'000'000;
inline int64_t stamp() {
    timespec t{};
    if (clock_gettime(CLOCK_MONOTONIC, &t)) return 0;
    return int64_t(t.tv_sec)*1'000'000'000 + t.tv_nsec;
}

// A short scan of this process only. Preserve useful partial readings
// separately from successful full scans. No scan may alter a task.
constexpr int header = 4;
constexpr int output_size = header + max_tasks * 4;
enum Coverage { Complete = 0, Deadline = 1, Capacity = 2 };
struct Entry { int tid, category; int64_t birth, ticks; };

template<class I>
int snapshot(I* dest, int game, int max_rows = max_tasks) {
    const auto start = stamp();
    const auto hz = sysconf(_SC_CLK_TCK);
    if (!start || hz <= 0 || hz > 100000 || game <= 1 ||
        max_rows < 2 || max_rows > max_tasks) return 0;
    workers::Task primary{};
    if (!workers::Local{}.read(game,primary) || stamp() - start >= budget_ns) return 0;
    DIR* dir = opendir("/proc/self/task");
    if (!dir) return 0;
    const auto root = dirfd(dir);
    Entry entries[max_tasks];
    entries[0] = {game, 0, primary.birth, primary.cpu};
    int count = 1, failures = 0;
    int coverage = Deadline;
    while (stamp() - start < budget_ns - 350'000) {
        errno = 0;
        auto* entry = readdir(dir);
        if (!entry) {
            if (!errno) coverage = Complete;
            else ++failures;
            break;
        }
        if (entry->d_name[0] == '.') continue;
        const int id = atoi(entry->d_name);
        if (id <= 1 || id == game) continue;
        if (count == max_rows) { coverage = Capacity; break; }
        // Reuse the task directory fd instead of resolving /proc/self/task
        // from scratch and formatting a numeric tid for each entry.
        char path[32], buf[640];
        const auto len = strlen(entry->d_name);
        if (len + sizeof("/stat") > sizeof(path)) { ++failures; continue; }
        memcpy(path,entry->d_name,len);
        memcpy(path+len,"/stat",sizeof("/stat"));
        const int fd = openat(root,path,O_RDONLY|O_CLOEXEC);
        if (fd < 0) { ++failures; continue; }
        const auto size = read(fd,buf,sizeof(buf)-1);
        close(fd);
        workers::Task t{};
        if (size <= 0) { ++failures; continue; }
        buf[size] = 0;
        if (!workers::parse(buf,id,t)) { ++failures; continue; }
        entries[count++] = {id,group(t,game),t.birth,t.cpu};
    }
    closedir(dir);
    const auto duration = stamp() - start;
    if (count < 2 || duration < 0 || duration >= max_age_ns) return 0;
    std::sort(entries, entries+count, [](const Entry& l,const Entry& r) { return l.tid < r.tid; });
    dest[0] = hz;
    dest[2] = coverage;
    dest[3] = failures;
    int used = header;
    for (int i=0; i<count; ++i) {
        dest[used++] = entries[i].tid;
        dest[used++] = entries[i].birth;
        dest[used++] = entries[i].ticks;
        dest[used++] = entries[i].category;
    }
    const auto total = stamp() - start;
    if (total < duration || total >= max_age_ns) return 0;
    if (total >= budget_ns) dest[2] = Deadline;
    dest[1] = total / 1000;
    return used;
}
} // namespace peerlink::cost
