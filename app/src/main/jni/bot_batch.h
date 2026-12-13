#pragma once

#include <array>
#include <cstdint>
#include <cstring>

namespace peerlink::batch {
// This limit is sampled only when the next job batch is dispatched. Zero
// selects the engine default. Do not touch an in-progress batch's counters,
// a job list, a thread's priority or the engine's executable pages.
class Limit {
    uint64_t* selected = nullptr;
public:
    bool owned() const { return selected != nullptr; }
    bool start(uint64_t* slot) {
        if (selected || !slot || reinterpret_cast<uintptr_t>(slot) % 8) return false;
        uint64_t expected = 0;
        if (!__atomic_compare_exchange_n(slot, &expected, uint64_t(1), false,
                                         __ATOMIC_ACQ_REL, __ATOMIC_ACQUIRE)) return false;
        selected = slot;
        return true;
    }
    bool matches(uint64_t* slot) const {
        return slot && (!selected || slot == selected) &&
            __atomic_load_n(slot, __ATOMIC_ACQUIRE) == (selected ? 1u : 0u);
    }
    bool restore() {
        if (!selected) return true;
        uint64_t expected = 1;
        bool ok = __atomic_compare_exchange_n(selected, &expected, uint64_t(0), false,
                                              __ATOMIC_ACQ_REL, __ATOMIC_ACQUIRE);
        // If another owner took control never overwrite its decision.
        selected = nullptr;
        return ok || expected == 0;
    }
};

constexpr unsigned maxWorkers = 16;
struct Pool {
    uintptr_t address = 0;
    unsigned size = 0;
    unsigned issued = 0;
    std::array<int, maxWorkers> ids{};
    bool same(const Pool& b) const { return address == b.address && size == b.size && ids == b.ids; }
};

// Layout of the bot's private, lifetime-pinned 11.2 ARM64 engine. The
// in-process loader verifies SHA-256 before this optional feature is bound.
constexpr uintptr_t limitOffset = 0xa7edac0;
constexpr uintptr_t ownerOffset = 0xa7edac8;
constexpr uintptr_t ownerType = 0x9b2a588;
constexpr uintptr_t workerType = 0x9b2a528;

// The dispatch table is immutable after startup. Read the registered OS
// thread IDs, independent of Android names or scheduler weights. A malformed
// or changing table never provides a baseline.
template<class Memory>
bool inspect(Memory& m, uintptr_t image, int game, Pool& out, const char*& issue) {
    issue = "pool_layout";
    if (!image || game <= 1) return false;
    auto link = m.ptr(image + ownerOffset);
    if (!link) { issue = "owner_pending"; return false; }
    auto owner = m.ptr(link);
    if (!owner || m.ptr(owner) != image + ownerType) return false;
    auto pool = m.ptr(owner + 0x48);
    if (!pool || m.ptr(pool) != link) return false;
    auto begin = m.ptr(pool + 0x10);
    auto end = m.ptr(pool + 0x18);
    if (!begin || end <= begin || (end - begin) % 16 || (end - begin) / 16 > maxWorkers) return false;
    Pool result;
    result.address = pool;
    result.size = (end - begin) / 16;
    if (result.size < 2) return false;
    for (unsigned i = 0; i < result.size; ++i) {
        const auto worker = m.ptr(begin + i * 16);
        if (!worker || m.ptr(worker) != image + workerType || m.ptr(worker + 0x48) != link ||
            m.ptr(worker + 0x58) != pool || m.u32(worker + 0x60) != i) return false;
        int id = static_cast<int>(m.u32(worker + 0x64));
        if (id == 0) { issue = "id_pending"; return false; }
        if (id <= 1 || id == game) { issue = "invalid_id"; return false; }
        for (unsigned j = 0; j < i; ++j) if (result.ids[j] == id) { issue = "duplicate_id"; return false; }
        result.ids[i] = id;
    }
    const auto issued = m.ptr(owner + 0x18);
    if (issued > result.size || m.ptr(image + ownerOffset) != link ||
        m.ptr(owner + 0x48) != pool || m.ptr(pool + 0x10) != begin || m.ptr(pool + 0x18) != end) return false;
    if (!issued) { issue = "first_job_pending"; return false; }
    result.issued = static_cast<unsigned>(issued);
    out = result;
    issue = "ok";
    return true;
}
} // namespace peerlink::batch
