#pragma once

#include <cerrno>
#include <string>
#include <sys/resource.h>

namespace packet_priority {

constexpr int kTarget = -16;
constexpr int kFallback = -8;

struct Reading {
    int nice;
    int error;
    bool is(int value) const { return error == 0 && nice == value; }
    std::string text() const { return error ? "unknown" : std::to_string(nice); }
};

// Linux/Android nice is per thread. Only the worker itself changes its priority.
// A successful getpriority can return -1, so check errno independently.
inline Reading read(int tid) {
    errno = 0;
    const int value = getpriority(PRIO_PROCESS, tid);
    return {value, value == -1 ? errno : 0};
}

inline int set_self(int target) {
    return setpriority(PRIO_PROCESS, 0, target) == 0 ? 0 : errno;
}

struct Outcome {
    int set_error;
    Reading primary;
    bool tried_fallback;
    int fallback_error;
    Reading actual;

    std::string report(const char *name, int tid) const {
        const char *result = actual.is(kTarget) ? "target" :
                             actual.is(kFallback) ? "fallback" :
                             actual.error ? "unverified" : "other";
        std::string line = std::string("[WIFI-PRIORITY] start thread=") + name +
                " tid=" + std::to_string(tid) + " requestedNice=" + std::to_string(kTarget) +
                " actualNice=" + actual.text() + " result=" + result;
        if (tried_fallback) {
            line += " firstNice=" + primary.text() +
                    " fallbackNice=" + std::to_string(kFallback);
        }
        if (set_error) line += " setErrno=" + std::to_string(set_error);
        if (primary.error) line += " readErrno=" + std::to_string(primary.error);
        if (fallback_error) line += " fallbackSetErrno=" + std::to_string(fallback_error);
        if (actual.error) line += " finalReadErrno=" + std::to_string(actual.error);
        return line;
    }
};

template<typename Setter, typename Reader>
Outcome apply(Setter set, Reader current) {
    const int error = set(kTarget);
    const Reading first = current();
    // The observed priority is authoritative, including when already at target.
    if (first.is(kTarget)) return {error, first, false, 0, first};
    const int fallback_error = set(kFallback);
    return {error, first, true, fallback_error, current()};
}

} // namespace packet_priority
