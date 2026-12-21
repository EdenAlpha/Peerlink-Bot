#pragma once

#include <cstdint>
#include <cstring>
#include "executable_patch.h"

namespace peerlink::match_worker {

// The private, SHA-256 checked 11.2 ARM64 image only. Allocate the engine's
// own minimum pool before its first use. Reducing dispatch width later still
// broadcasts to the full vector of sleeping workers.
constexpr uintptr_t constructor = 0x6aba064;
constexpr uintptr_t wake = 0x6abc118;
constexpr uintptr_t dispatch = 0x6abe8a4;
constexpr uintptr_t initialized = 0xa7efeb8;
constexpr uintptr_t linkSlot = 0xa7efec8;
constexpr uint32_t single = 0x52800023; // mov w3, #1
constexpr uint32_t setup[] = {
    0x97132a4f, 0x7100001f, 0xaa1303e1, 0x1a9f1403, 0xaa1403e0, 0xaa1503e2, 0x94000022
};
constexpr uint32_t notify[] = {0xf100411f, 0x54000061, 0x948e7e68, 0x14000002, 0x948e889a};
constexpr uint32_t serial[] = {0x7100045f, 0x54000048};
constexpr uint8_t build[] = {
    0x17,0xf4,0xe4,0x1c,0xd1,0xe4,0xb8,0xc9,0x25,0x3b,0x8d,0xc6,0x5a,0x21,0xd2,0x10
};

template<class T> inline T field(uintptr_t address) {
    return __atomic_load_n(reinterpret_cast<const T*>(address), __ATOMIC_ACQUIRE);
}
template<class T> inline bool matches(uintptr_t address, const T& expected) {
    return std::memcmp(reinterpret_cast<const void*>(address), &expected, sizeof expected) == 0;
}

enum Result { Unavailable = -1, UnexpectedImage = -2, Started = -3, Unchanged = -4, Installed = 1 };

// The service serializes preparation. Opening this window twice, including
// after a failed startup or a preference change, cannot resize a running pool.
class Startup {
    enum class State { Cold, Headless, Sealed, Compact };
    State state = State::Cold;
public:
    void headless() { if (state == State::Cold) state = State::Headless; }
    void seal() { if (state != State::Compact) state = State::Sealed; }

    Result install(uintptr_t image) {
        if (state != State::Headless || !image) return Unavailable;
        seal();
        if (!matches(image + 0x318, build) || !matches(image + constructor, setup) ||
            !matches(image + wake, notify) || !matches(image + dispatch, serial)) return UnexpectedImage;
        if (field<uint8_t>(image + initialized) || field<uint64_t>(image + initialized + 8) ||
            field<uintptr_t>(image + linkSlot) || field<uintptr_t>(image + linkSlot + 8)) return Started;
        // The hardware count and all other consumers are unchanged. Replace
        // just the pool argument in the bot process's private mapping.
        if (!replace_executable_bytes(image + constructor + 12, &single, sizeof single)) return Unchanged;
        state = State::Compact;
        return Installed;
    }

    // Only during stable gameplay, on the existing sampler. The table is
    // immutable from initialization to engine process exit. Validate the
    // actual allocation, back-links and thread, independent of thread names.
    int registeredThread(uintptr_t image, int game) const {
        if (state != State::Compact || !image || game <= 1 ||
            !(field<uint8_t>(image + initialized) & 1)) return 0;
        auto ptr = field<uintptr_t>;
        auto link = ptr(image + linkSlot);
        if (!link) return 0;
        auto owner = ptr(link);
        if (!owner || ptr(owner) != image + 0x9b2c9a8) return 0;
        auto pool = ptr(owner + 0x48);
        if (!pool || ptr(pool) != link) return 0;
        auto begin = ptr(pool + 0x10);
        if (!begin || ptr(pool + 0x18) != begin + 16) return 0;
        auto thread = ptr(begin);
        if (!thread || ptr(thread) != image + 0x9b2c948 || ptr(thread + 0x48) != link ||
            ptr(thread + 0x58) != pool || field<uint32_t>(thread + 0x60) != 0) return 0;
        const int tid = field<int>(thread + 0x64);
        if (tid <= 1 || tid == game || ptr(owner + 0x18) != 1 ||
            ptr(image + linkSlot) != link || ptr(owner + 0x48) != pool) return 0;
        return tid;
    }
};
} // namespace peerlink::match_worker
