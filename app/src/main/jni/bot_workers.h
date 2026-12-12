#pragma once

#include <array>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <cerrno>
#include <cstdlib>
#include <dirent.h>
#include <fcntl.h>
#include <sched.h>
#include <sys/resource.h>
#include <time.h>
#include <unistd.h>

namespace peerlink::workers {
// Only consider the cohort measured on the bot. Never act on a thread
// number alone. There is no caller-provided list of processes or priorities.
constexpr int count = 8;
constexpr int original = -20;
constexpr int balanced = -16;
struct Task {
    int tid{};
    char name[16]{};
    int nice{};
    int64_t birth{}, cpu{};
    bool same(const Task& b) const {
        return tid > 0 && tid == b.tid && birth == b.birth && !strcmp(name, b.name);
    }
};
using Group = std::array<Task, count>;

inline int worker_index(const char* name) {
    for (int i = 0; i < count; ++i) {
        constexpr const char* names[] = {"Thread-6","Thread-7","Thread-8","Thread-9",
                                        "Thread-10","Thread-11","Thread-12","Thread-13"};
        if (!strcmp(name, names[i])) return i;
    }
    return -1;
}
inline bool parse(const char* buf, int tid, Task& out) {
    const char* left = strchr(buf, '(');
    const char* end = strrchr(buf, ')');
    if (!left || !end || end <= left + 1 || end[1] != ' ' || !end[2] || end[3] != ' ') return false;
    const size_t n = end - left - 1;
    if (n >= sizeof(out.name)) return false;
    Task row{};
    row.tid = tid;
    memcpy(row.name, left + 1, n);
    const char* p = end + 4; // field 4, after the one-character state.
    for (int field = 4; field <= 22; ++field) {
        if (!*p) return false;
        if (field == 14 || field == 15 || field == 19 || field == 22) {
            char* next = nullptr;
            errno = 0;
            const auto value = strtoll(p, &next, 10);
            if (next == p || errno || *next != ' ') return false;
            if (field == 19) {
                if (value < -20 || value > 19) return false;
                row.nice = static_cast<int>(value);
            } else if (value < 0 || value > INT64_MAX / 4) return false;
            else if (field == 22) row.birth = value;
            else row.cpu += value;
            p = next + 1;
        } else {
            p = strchr(p, ' ');
            if (!p) return false;
            ++p;
        }
    }
    out = row;
    return row.birth > 0;
}
struct Local {
    bool read(int tid, Task& task) const {
        if (tid <= 1) return false;
        char path[64], buf[640];
        snprintf(path, sizeof(path), "/proc/self/task/%d/stat", tid);
        const int fd = open(path, O_RDONLY | O_CLOEXEC);
        if (fd < 0) return false;
        const auto len = ::read(fd, buf, sizeof(buf)-1);
        close(fd);
        if (len <= 0) return false;
        buf[len] = 0;
        return parse(buf,tid,task);
    }
    bool reversible() const {
        rlimit lim{};
        return getrlimit(RLIMIT_NICE, &lim) == 0 && lim.rlim_cur >= 40;
    }
    bool normal(int tid) const { return sched_getscheduler(tid) == SCHED_OTHER; }
    bool set(int tid, int nice) const { return setpriority(PRIO_PROCESS, tid, nice) == 0; }
};
inline bool cohort(const Group& g, int game, long hz) {
    if (hz <= 0 || game <= 1) return false;
    int64_t first = INT64_MAX, last = 0;
    for (int i = 0; i < count; ++i) {
        const auto& t = g[i];
        if (t.tid <= 1 || t.tid == game || t.birth <= 0 || worker_index(t.name) != i ||
            t.nice != original) return false;
        for (int j = 0; j < i; ++j) if (t.tid == g[j].tid) return false;
        if (t.birth < first) first = t.birth;
        if (t.birth > last) last = t.birth;
    }
    return last - first <= hz;
}

template<class OS> class WorkerPool {
    OS os;
    std::array<bool, count> changed{};
public:
    Group tasks{};
    explicit WorkerPool(OS system) : os(system) {}
    bool owns() const {
        for (auto flag : changed) if (flag) return true;
        return false;
    }
    // A renamed, replaced or externally adjusted thread no longer belongs to
    // this trial. Retain ownership on a transient read/write error for retry.
    bool restore() {
        for (int i = 0; i < count; ++i) {
            if (!changed[i]) continue;
            const Task& saved = tasks[i];
            Task live;
            if (!os.read(saved.tid, live)) continue;
            if (!saved.same(live) || live.nice != balanced) { changed[i] = false; continue; }
            if (os.normal(saved.tid) && os.set(saved.tid, original) &&
                os.read(saved.tid,live) && saved.same(live) && live.nice == original) changed[i]=false;
        }
        return !owns();
    }
    bool matches(bool active) const {
        for (int i = 0; i < count; ++i) {
            const auto& saved = tasks[i];
            Task live;
            if (active != changed[i] || !os.read(saved.tid,live) || !saved.same(live) ||
                live.nice != (active ? balanced : original) || !os.normal(live.tid)) return false;
        }
        return true;
    }
    bool apply(int game, long hz) {
        Task main;
        if (owns() || !cohort(tasks,game,hz) || !os.reversible() ||
            !os.read(game,main) || main.nice!=balanced || !os.normal(game) || !matches(false)) return false;
        for (int i=0; i<count; ++i) {
            const auto& saved = tasks[i];
            Task live;
            if (!os.read(saved.tid,live) || !saved.same(live) || live.nice!=original ||
                !os.normal(saved.tid) || !os.set(saved.tid,balanced)) {
                restore();
                return false;
            }
            changed[i] = true;
        }
        if (matches(true)) return true;
        restore();
        return false;
    }
};
} // namespace peerlink::workers
