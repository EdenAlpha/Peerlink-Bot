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
inline int64_t stamp() {
    timespec t{};
    if (clock_gettime(CLOCK_MONOTONIC, &t)) return 0;
    return int64_t(t.tv_sec)*1'000'000'000 + t.tv_nsec;
}

// A short scan of this process only. Preserve useful partial readings
// separately from successful full scans. No scan may alter a task.
constexpr int header = 4;
constexpr int output_size = header + max_tasks * 4;
enum Coverage { Complete = 0, Deadline = 1, Capacity = 2, Selected = 3 };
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
    if (count < 2 || duration < 0 || duration >= budget_ns) return 0;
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
    if (total < 0 || total >= budget_ns) return 0;
    dest[1] = total / 1000;
    return used;
}
// Index only PeerLink's own long-lived threads before kickoff. This list
// is for accounting. The priority trial independently verifies all eight.
class PreparedTasks {
    static constexpr int limit = 32;
    workers::Task game_{};
    workers::Task selected_[limit]{};
    int used_ = 0;
    long hz_ = 0;
public:
    void reset(const workers::Task& main, long hz) {
        game_ = main;
        hz_ = hz;
        used_ = 0;
    }
    void add(const workers::Task& t) {
        const int category = group(t,game_.tid);
        if (category == 0 || category == 6 || t.tid <= 1) return;
        // Always reserve space for the numbered workers, even if the media
        // library starts many decoder threads before they appear.
        if (used_ == limit) {
            if (category != 1) return;
            for (int i = used_-1; i >= 0; --i) {
                if (group(selected_[i],game_.tid) != 1) { selected_[i] = t; break; }
            }
        } else selected_[used_++] = t;
    }
    int size() const { return used_; }
    template<class I, class OS> int read(I* dest, int game, const OS& os) const {
        if (game <= 1 || game != game_.tid || hz_ <= 0 || hz_ > 100000 || !used_) return 0;
        const auto start = stamp();
        workers::Task live{};
        if (!start || !os.read(game,live) || !game_.same(live)) return 0;
        Entry rows[limit + 1];
        rows[0] = {game,0,live.birth,live.cpu};
        int n = 1, failed = 0;
        for (int i=0; i<used_ && stamp()-start < budget_ns-350'000; ++i) {
            const auto& saved = selected_[i];
            if (!os.read(saved.tid,live) || !saved.same(live)) { ++failed; continue; }
            rows[n++] = {live.tid,group(live,game),live.birth,live.cpu};
        }
        if (n < 2) return 0;
        std::sort(rows, rows+n, [](const Entry& a, const Entry& b) { return a.tid < b.tid; });
        for (int i=0;i<n;++i) {
            dest[4+i*4]=rows[i].tid; dest[5+i*4]=rows[i].birth;
            dest[6+i*4]=rows[i].ticks; dest[7+i*4]=rows[i].category;
        }
        const auto took = stamp()-start;
        if (took < 0 || took >= budget_ns) return 0;
        dest[0]=hz_; dest[1]=took/1000;
        dest[2]=n-1+failed == used_ ? Selected : Deadline;
        dest[3]=failed;
        return 4 + n*4;
    }
};
} // namespace peerlink::cost
