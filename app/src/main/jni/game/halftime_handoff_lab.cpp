// Experimental 11.2 headless halftime handoff for the disposable lab build.
// This invokes an original event sender after a specifically observed game
// event. It is not enabled in a release and is not verified against stock.
#include "engine_version.h"
#include "halftime_lab_policy.h"

#if defined(PEERLINK_ENGINE_LAB) && defined(__aarch64__)
#include "diagnostic_journal.h"
#include "executable_patch.h"
#include <algorithm>
#include <cerrno>
#include <cstring>
#include <mutex>
#include <sys/mman.h>
#include <time.h>
#include <unistd.h>

extern "C" bool peerlink_null_client_rhi_ready(uintptr_t);
extern "C" int peerlink_halftime_menu_state(uintptr_t);
extern "C" bool peerlink_intro_lab_ready(uintptr_t);

namespace {
using namespace peerlink::halftime_lab;
constexpr uintptr_t kPostCall = 0x6bd5cf4, kPost = 0x6bd8cd4;
constexpr uintptr_t kTickCall = 0x6b9ba38, kTick = 0x6bcb7e8;
constexpr uintptr_t kSignal = 0x753d240, kMatch = 0xa7eec10;
constexpr uintptr_t kRestartModeCall = 0x6b9b11c, kRestartModeTest = 0x8460b7c;
constexpr intptr_t kBranchRange = 1 << 27;
uintptr_t engine = 0;
State state;
std::mutex state_mutex;
uintptr_t restart_armed_match = 0;
uint64_t restart_armed_ms = 0;

uint64_t now_ms() {
    timespec t{};
    if (clock_gettime(CLOCK_MONOTONIC, &t)) return 0;
    return uint64_t(t.tv_sec) * 1000 + uint64_t(t.tv_nsec) / 1000000;
}
uintptr_t current_match() { return *reinterpret_cast<const uintptr_t *>(engine + kMatch); }
unsigned byte(uintptr_t p, uintptr_t offset) { return *reinterpret_cast<const uint8_t *>(p + offset); }

// Replace only the verified call for direct event 0x1050038. Preserve the
// original event handler and record its completion; do not emit anything here.
void observe_post(uintptr_t match) {
    reinterpret_cast<void (*)(uintptr_t)>(engine + kPost)(match);
    const int saved_errno = errno;
    bool recorded = false;
    if (match && match == current_match() && byte(match, 0x138) == 21) {
        std::lock_guard<std::mutex> lock(state_mutex);
        const uintptr_t before = state.match;
        peerlink::halftime_lab::observe_post(state, match, 21, now_ms());
        recorded = !before && state.match;
    }
    if (recorded) peerlink_journal("LAB_HALFTIME_POST observed=1 original_event=0x1050038");
    errno = saved_errno;
}

// The original handler executes on the game thread. Wait for the post event,
// the observed idle scene, and the same flags used by the successful lab test.
// Calling this sender remains an experimental substitute for the absent task.
void observe_tick(uintptr_t match, uintptr_t context) {
    reinterpret_cast<void (*)(uintptr_t, uintptr_t)>(engine + kTick)(match, context);
    const int saved_errno = errno;
    if (!match || match != current_match() || byte(match, 0x138) != 21 ||
        byte(match, 0x139) != 6 || !byte(match, 0x14e) || !byte(match, 0x159) ||
        byte(match, 0x169a4) || !peerlink_intro_lab_ready(engine)) { errno = saved_errno; return; }
    const View view{match, 21, 6, true, true, false,
        peerlink_null_client_rhi_ready(engine), peerlink_halftime_menu_state(engine) == 1, now_ms()};
    bool send = false;
    {
        std::lock_guard<std::mutex> lock(state_mutex);
        if (ready(state, view)) { state.sent = true; send = true; }
    }
    if (send && byte(match, 0x138) == 21 && !byte(match, 0x169a4)) {
        {
            std::lock_guard<std::mutex> lock(state_mutex);
            restart_armed_match = match;
            restart_armed_ms = now_ms();
        }
        const int result = reinterpret_cast<int (*)()>(engine + kSignal)();
        // This engine function returns 1 unconditionally. Its return value
        // alone does not confirm that the match received the event.
        peerlink_journal("LAB_HALFTIME_HANDOFF event=0x10500fa sender_return=%d delivery=UNVERIFIED", result);
    }
    errno = saved_errno;
}

// In the paired stock-game recording, mode 37 entered the original restart
// exchange while mode 1 skipped it. For this isolated hypothesis test only,
// exercise that exchange once after this match's halftime handoff. The game
// still creates and completes the real exchange; no completion is faked.
uint32_t test_restart_decision(uintptr_t context) {
    const uint32_t original = reinterpret_cast<uint32_t (*)(uintptr_t)>(engine + kRestartModeTest)(context);
    const int saved_errno = errno;
    if ((original & 1) || !context) return original;
    const uintptr_t match = current_match();
    if (!match) return original;
    const unsigned phase = byte(match, 0x138);
    const unsigned mode = byte(context, 0);
    bool forced = false;
    {
        std::lock_guard<std::mutex> lock(state_mutex);
        if (test_peer_restart(restart_armed_match, restart_armed_ms, match, phase, mode, now_ms())) {
            restart_armed_match = 0;
            restart_armed_ms = 0;
            forced = true;
        }
    }
    if (forced) peerlink_journal("LAB_RESTART_EXCHANGE_TEST original=0 selected=1 mode=1 phase=17");
    errno = saved_errno;
    return forced ? (original | 1u) : original;
}

struct Thunk { uint32_t load = 0x58000050, branch = 0xd61f0200; uintptr_t target; };
static_assert(sizeof(Thunk) == 16);
uint32_t branch(uintptr_t from, uintptr_t to) {
    const intptr_t delta = static_cast<intptr_t>(to) - static_cast<intptr_t>(from);
    if (delta % 4 || delta < -kBranchRange || delta >= kBranchRange) return 0;
    return 0x94000000 | (static_cast<uint32_t>(delta / 4) & 0x03ffffff);
}
bool words(uintptr_t address, const uint32_t *expected, size_t count) {
    return std::memcmp(reinterpret_cast<const void *>(address), expected, count * sizeof(uint32_t)) == 0;
}

bool install_restart_decision(uintptr_t base) {
    // Verify both the original call and surrounding instructions before
    // replacing anything; the previous installer already pinned the build ID.
    constexpr uint32_t expected[] = {0xaa1603e0, 0x94631698, 0x360001c0, 0xf9400288};
    if (!words(base + kRestartModeCall - 4, expected, 4)) return false;
    const long page_size = sysconf(_SC_PAGESIZE);
    if (page_size < 4096 || page_size > 65536 || (page_size & (page_size - 1))) return false;
    const uintptr_t call = base + kRestartModeCall;
    const uintptr_t lower = call > uintptr_t(kBranchRange) ? call - kBranchRange + 4 : 0x10000;
    void *page = peerlink::reserve_writable_page(lower, call + kBranchRange, size_t(page_size));
    if (page == MAP_FAILED) return false;
    const Thunk thunk{0x58000050, 0xd61f0200, reinterpret_cast<uintptr_t>(&test_restart_decision)};
    std::memcpy(page, &thunk, sizeof(thunk));
    const uint32_t call_branch = branch(call, reinterpret_cast<uintptr_t>(page));
    if (!call_branch || mprotect(page, size_t(page_size), PROT_READ | PROT_EXEC)) {
        munmap(page, size_t(page_size)); return false;
    }
    __builtin___clear_cache(static_cast<char *>(page), static_cast<char *>(page) + sizeof(thunk));
    if (!peerlink::replace_executable_bytes(call, &call_branch, sizeof(call_branch))) {
        munmap(page, size_t(page_size)); return false;
    }
    return true;
}

bool install(uintptr_t base) {
    constexpr uint8_t build[] = {0xfc,0x7a,0x6e,0x42,0x48,0x3e,0xda,0x80,
        0x87,0x2b,0x78,0x4c,0x69,0xf7,0xb5,0xe4};
    constexpr uint32_t post[] = {0xaa1303e0, 0x94000bf8};
    constexpr uint32_t tick[] = {0xaa1403e0, 0xaa1303e1, 0x9400bf6c};
    constexpr uint32_t signal[] = {0xa9bf7bfd,0x910003fd,0x2a1f03e0,0x943c90fc,
        0x52801f41,0xaa1f03e2,0x72a020a1,0x943c91f7};
    if (std::memcmp(reinterpret_cast<const void *>(base + 0x318), build, sizeof(build)) ||
        !words(base + kPostCall - 4, post, 2) || !words(base + kTickCall - 8, tick, 3) ||
        !words(base + kSignal, signal, 8)) return false;
    const long page_size = sysconf(_SC_PAGESIZE);
    if (page_size < 4096 || page_size > 65536 || (page_size & (page_size - 1))) return false;
    const uintptr_t first = std::min(base + kPostCall, base + kTickCall);
    const uintptr_t last = std::max(base + kPostCall, base + kTickCall);
    const uintptr_t lower = last > uintptr_t(kBranchRange) ? last - kBranchRange + 4 : 0x10000;
    void *page = peerlink::reserve_writable_page(lower, first + kBranchRange, size_t(page_size));
    if (page == MAP_FAILED) return false;
    const Thunk thunks[] = {{0x58000050,0xd61f0200,reinterpret_cast<uintptr_t>(&observe_post)},
                            {0x58000050,0xd61f0200,reinterpret_cast<uintptr_t>(&observe_tick)}};
    std::memcpy(page, thunks, sizeof(thunks));
    const uintptr_t target = reinterpret_cast<uintptr_t>(page);
    const uint32_t post_branch = branch(base + kPostCall, target);
    const uint32_t tick_branch = branch(base + kTickCall, target + sizeof(Thunk));
    if (!post_branch || !tick_branch || mprotect(page, size_t(page_size), PROT_READ | PROT_EXEC)) {
        munmap(page, size_t(page_size)); return false;
    }
    __builtin___clear_cache(static_cast<char *>(page), static_cast<char *>(page) + sizeof(thunks));
    engine = base;
    if (!peerlink::replace_executable_bytes(base + kPostCall, &post_branch, sizeof(post_branch))) {
        engine = 0; munmap(page, size_t(page_size)); return false;
    }
    if (!peerlink::replace_executable_bytes(base + kTickCall, &tick_branch, sizeof(tick_branch))) {
        const uint32_t original_post = 0x94000bf8;
        // Keep the thunk mapped if rollback itself fails: the existing branch
        // must never point at unmapped memory, even on an aborted startup.
        if (peerlink::replace_executable_bytes(base + kPostCall, &original_post, sizeof(original_post))) {
            engine = 0; munmap(page, size_t(page_size));
        }
        return false;
    }
    return true;
}
} // namespace

extern "C" bool peerlink_install_halftime_handoff_lab(uintptr_t base) {
    static bool attempted = false, installed = false;
    if (!attempted) {
        attempted = true;
        installed = base && peerlink_engine_version() == PEERLINK_ENGINE_1120 && install(base);
        peerlink_journal("LAB_HALFTIME_HANDOFF installed=%u", unsigned(installed));
        if (installed) {
            installed = install_restart_decision(base);
            peerlink_journal("LAB_RESTART_EXCHANGE_TEST installed=%u", unsigned(installed));
        }
    }
    return installed;
}
extern "C" void peerlink_halftime_handoff_poll_lab(uintptr_t base) {
    if (!base || base != engine) return;
    const uintptr_t match = current_match();
    const unsigned phase = match ? byte(match, 0x138) : 0;
    std::lock_guard<std::mutex> lock(state_mutex);
    observe_phase(state, match, phase);
    if (!match || (restart_armed_match && restart_armed_match != match)) {
        restart_armed_match = 0;
        restart_armed_ms = 0;
    }
}
#elif defined(PEERLINK_ENGINE_LAB)
extern "C" bool peerlink_install_halftime_handoff_lab(uintptr_t) { return false; }
extern "C" void peerlink_halftime_handoff_poll_lab(uintptr_t) {}
#endif
