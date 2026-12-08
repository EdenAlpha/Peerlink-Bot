// Pinned engine menu inputs, dispatched on the original menu actor's tick.
// The temporary slot is restored before calling the original tick. No engine
// readiness, network verdict or match-progress field is assigned here.
#include "preview_engine_profile.h"
#include "preview_policy.h"
#include "diagnostic_journal.h"
#ifdef PEERLINK_ENGINE_LAB
#include "executable_patch.h"
#include <android/log.h>
#include <array>
#include <cerrno>
#endif
#include <atomic>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <ctime>
#include <unistd.h>
#include <sys/mman.h>

extern "C" long peerlink_original_preview_proceed_v271(uintptr_t);
extern "C" long peerlink_original_preview_finish(uintptr_t);
extern "C" long peerlink_original_demo_proceed(uintptr_t);
extern "C" long peerlink_original_demo_finish(uintptr_t);
extern "C" bool peerlink_null_client_rhi_ready(uintptr_t);
#ifdef PEERLINK_ENGINE_LAB
extern "C" bool peerlink_intro_lab_ready(uintptr_t);
#endif
namespace {
using uptr = uintptr_t;
using Tick = void (*)(uptr, float);
uptr base_address = 0, target = 0;
uptr *slot = nullptr;
Tick original = nullptr;
const PeerlinkPreviewProfile *active_profile = nullptr;
std::atomic<int> active{0}, mode{0}, sent{0}, retry_count{0}, restored{1};
std::atomic<int> demo_sent{0};
std::atomic<int> demo_finished{0};
std::atomic<int> visual_start_sent{0};
std::atomic<bool> match_scene_requested{false}, match_scene_seen{false};
std::atomic<int> probe_done{0}, request_tid{0}, callback_tid{0};
std::atomic<int> last_flow{-1}, last_menu{-1}, last_requested{-1}, last_current{-1};
std::atomic<unsigned> last_busy{0};
std::atomic<uint64_t> idle_since{0}, started{0};
std::atomic<uint64_t> visual_ready_since{0};
std::atomic<uint64_t> graphics_wait_since{0};
std::atomic<int> inputs_synchronized{0}, last_headless_ready{0}, headless_continue{0}, proceed_result{0};
std::atomic<int> preview_finished{0}, preview_finish_result{0};
std::atomic<int> reference_visual_stop_requested{0}, reference_visual_start_sent{0};
std::atomic<uint64_t> reference_visual_idle_since{0};
#ifdef PEERLINK_ENGINE_LAB
std::atomic<bool> lab_visual_stop_requested{false};
#endif

bool preview_inputs_ready(uptr base) {
    const auto *profile = peerlink_preview_engine_profile();
    if (!profile || !inputs_synchronized.load(std::memory_order_acquire)) return false;
    uptr model = *reinterpret_cast<uptr *>(base + profile->input_model);
    if (!model || *reinterpret_cast<unsigned *>(model + 0x7b8) != 5 ||
        !*reinterpret_cast<unsigned char *>(model + 0x7f1) ||
        *reinterpret_cast<unsigned char *>(model + 0x7f2)) return false;
    uptr handler = *reinterpret_cast<uptr *>(model + 0x848);
    uptr first = *reinterpret_cast<uptr *>(model + 8), end = *reinterpret_cast<uptr *>(model + 16);
    return handler && *reinterpret_cast<uptr *>(handler) && first && end >= first && end - first == 2 * 0x510;
}
bool headless_preview_inputs_ready(uptr base) {
    return peerlink_null_client_rhi_ready(base) && preview_inputs_ready(base);
}

uint64_t now_ms() {
    timespec value{}; clock_gettime(CLOCK_MONOTONIC, &value);
    return static_cast<uint64_t>(value.tv_sec) * 1000 + value.tv_nsec / 1000000;
}
bool exact16(uptr object, const char *text) {
    auto *data = *reinterpret_cast<const uint16_t **>(object);
    unsigned length = *reinterpret_cast<const unsigned *>(object + 8);
    size_t expected = strlen(text);
    if (!data || length != expected + 1 || length > 64) return false;
    for (unsigned i = 0; i < length; ++i)
        if (data[i] != static_cast<unsigned char>(text[i])) return false;
    return true;
}
bool flow_leaf(uptr base, const char *name, unsigned &flow_state, bool *completed = nullptr) {
    const auto *profile = peerlink_preview_engine_profile();
    if (!profile) return false;
    uptr flow = *reinterpret_cast<uptr *>(base + profile->flow);
    uptr task = flow ? *reinterpret_cast<uptr *>(flow + 0x190) : 0;
    if (!task) return false;
    flow_state = *reinterpret_cast<unsigned *>(flow + 0x120);
    uptr first = *reinterpret_cast<uptr *>(task + 0x70), end = *reinterpret_cast<uptr *>(task + 0x78);
    if (!first || end < first + 0xe0 || (end - first) % 0xe0 || end - first > 0x1c00) return false;
    auto *leaf = reinterpret_cast<const unsigned char *>(end - 0xe0);
    auto *words = reinterpret_cast<const uptr *>(leaf);
    size_t count = leaf[0] & 1 ? words[1] : leaf[0] >> 1;
    const char *text = leaf[0] & 1 ? reinterpret_cast<const char *>(words[2]) : reinterpret_cast<const char *>(leaf + 1);
    bool matches = count == strlen(name) && text && !memcmp(text, name, count);
    if (matches && completed) *completed = leaf[0x50] != 0;
    return matches;
}
bool preview_leaf(uptr base, unsigned &flow_state) {
    return flow_leaf(base, "Match/Settings/MatchPreview", flow_state);
}

#if defined(PEERLINK_ENGINE_LAB) && defined(__aarch64__)
// The state can enter and leave 7 in one engine update. Observe the original
// setter on the engine thread so the normal proceed action can be queued there.
uptr lab_intro_base = 0;
void lab_intro_state_change(uptr controller, unsigned state) {
    reinterpret_cast<void (*)(uptr, unsigned)>(lab_intro_base + 0x6bf5138)(controller, state);
    if (state != 7 || demo_sent.load(std::memory_order_acquire) ||
        !peerlink_intro_lab_ready(lab_intro_base) || !peerlink_null_client_rhi_ready(lab_intro_base)) return;
    const uptr flow = *reinterpret_cast<const uptr *>(lab_intro_base + 0xa7f6438);
    unsigned observed = 0;
    if (!flow || controller != flow + 0x118 ||
        !flow_leaf(lab_intro_base, "Match/Enter/MatchEnterDemoOnline", observed) || observed != 7) return;
    const long result = peerlink_original_demo_proceed(lab_intro_base);
    if (result == 1) demo_sent.store(1, std::memory_order_release);
    dprintf(2, "LAB_INTRO_PROCEED_ON_TRANSITION result=%ld gameThreadTid=%d\n", result, gettid());
}

constexpr uptr kIntroCallSites[] = {0x6bf8ea0, 0x6bf93cc, 0x6bf93f4};
constexpr uptr kIntroBranchRange = 1U << 27;
uint32_t intro_branch(uptr from, uptr to) {
    const auto delta = static_cast<intptr_t>(to) - static_cast<intptr_t>(from);
    if (delta % 4 || delta < -static_cast<intptr_t>(kIntroBranchRange) ||
        delta >= static_cast<intptr_t>(kIntroBranchRange)) return 0;
    return 0x94000000 | (static_cast<uint32_t>(delta / 4) & 0x03ffffff);
}

bool install_intro_handoff(uptr base) {
    constexpr uptr first = kIntroCallSites[0];
    constexpr uptr last = kIntroCallSites[2];
    constexpr size_t count = (last - first) / sizeof(uint32_t) + 1;
    std::array<uint32_t, count> instructions{};
    std::memcpy(instructions.data(), reinterpret_cast<const void *>(base + first), sizeof(instructions));
    for (uptr offset : kIntroCallSites) {
        const auto *call = reinterpret_cast<const uint32_t *>(base + offset);
        if (call[-2] != 0xaa1303e0 || call[-1] != 0x528000e1 ||
            *call != intro_branch(offset, 0x6bf5138)) return false;
    }
    const long page_size = sysconf(_SC_PAGESIZE);
    if (page_size < 4096 || page_size > 65536 || (page_size & (page_size - 1))) return false;
    const uptr final_call = base + last;
    const uptr lower = final_call > kIntroBranchRange ? final_call - kIntroBranchRange + 4 : 0x10000;
    void *page = peerlink::reserve_writable_page(lower, base + first + kIntroBranchRange,
                                                 static_cast<size_t>(page_size));
    if (page == MAP_FAILED) return false;
    struct Thunk { uint32_t load, branch; uptr target; };
    const Thunk thunk{0x58000050, 0xd61f0200, reinterpret_cast<uptr>(&lab_intro_state_change)};
    std::memcpy(page, &thunk, sizeof(thunk));
    const uptr destination = reinterpret_cast<uptr>(page);
    for (uptr offset : kIntroCallSites) {
        const uint32_t branch = intro_branch(base + offset, destination);
        if (!branch) { munmap(page, static_cast<size_t>(page_size)); return false; }
        instructions[(offset - first) / sizeof(uint32_t)] = branch;
    }
    if (mprotect(page, static_cast<size_t>(page_size), PROT_READ | PROT_EXEC)) {
        munmap(page, static_cast<size_t>(page_size));
        return false;
    }
    __builtin___clear_cache(static_cast<char *>(page), static_cast<char *>(page) + sizeof(thunk));
    lab_intro_base = base;
    if (!peerlink::replace_executable_bytes(base + first, instructions.data(), sizeof(instructions))) {
        lab_intro_base = 0;
        munmap(page, static_cast<size_t>(page_size));
        return false;
    }
    return true;
}
#endif

#ifdef PEERLINK_ENGINE_LAB
bool lab_intro_can_finish(uptr base, bool allow_completed) {
    if (!peerlink_intro_lab_ready(base) || !peerlink_null_client_rhi_ready(base) ||
        !demo_sent.load(std::memory_order_acquire)) return false;
    unsigned state = 0;
    bool completed = false;
    if (!flow_leaf(base, "Match/Enter/MatchEnterDemoOnline", state, &completed) ||
        state != 0 || (!allow_completed && completed)) return false;
    const auto *profile = peerlink_preview_engine_profile();
    const uptr flow = *reinterpret_cast<const uptr *>(base + profile->flow);
    const uptr task = flow ? *reinterpret_cast<const uptr *>(flow + 0x190) : 0;
    const uptr match = *reinterpret_cast<const uptr *>(base + profile->match);
    const uptr hud = match ? *reinterpret_cast<const uptr *>(match + profile->match_hud) : 0;
    return task && task == *reinterpret_cast<const uptr *>(base + profile->scene_task) &&
        match && *reinterpret_cast<const unsigned char *>(match + 0x138) == 12 &&
        !*reinterpret_cast<const unsigned char *>(match + 0x140) &&
        *reinterpret_cast<const unsigned char *>(match + 0x149) &&
        hud && *reinterpret_cast<const unsigned char *>(hud + 0x4a1b);
}
#endif
bool match_scene_handoff_ready(uptr base) {
    const auto *profile = peerlink_preview_engine_profile();
    if (!profile) return false;
    const uptr controller = *reinterpret_cast<uptr *>(base + profile->flow);
    if (!controller || *reinterpret_cast<uptr *>(controller + 0x178) !=
                       *reinterpret_cast<uptr *>(controller + 0x180)) return false;
    unsigned flow = 0;
    bool completed = false;
    const bool intro = flow_leaf(base, "Match/Enter/MatchEnterDemoOnline", flow, &completed);
    const uptr match = *reinterpret_cast<uptr *>(base + profile->match);
    return match && peerlink_preview::should_enter_match_scene(
        visual_start_sent.load(std::memory_order_acquire), intro && completed, flow,
        *reinterpret_cast<unsigned char *>(match + 0x138));
}
peerlink_preview::VisualStartView visual_start_view(uptr base, bool settled) {
    const auto *profile = peerlink_preview_engine_profile();
    if (!profile) return {};
    unsigned flow = 0;
    bool completed = false;
    bool intro = flow_leaf(base, "Match/Enter/MatchEnterDemoOnline", flow, &completed);
    uptr match = *reinterpret_cast<uptr *>(base + profile->match);
    uptr hud = match ? *reinterpret_cast<uptr *>(match + profile->match_hud) : 0;
    uptr visual = *reinterpret_cast<uptr *>(base + profile->visual);
    uptr events = *reinterpret_cast<uptr *>(base + profile->event_slots);
    return {
        demo_finished.load(std::memory_order_acquire) != 0,
        intro && completed,
        match ? static_cast<unsigned>(*reinterpret_cast<unsigned char *>(match + 0x138)) : 0U,
        match && *reinterpret_cast<unsigned char *>(match + 0x140),
        match && *reinterpret_cast<unsigned char *>(match + 0x149),
        hud && *reinterpret_cast<unsigned char *>(hud + 0x4a1b),
        visual && *reinterpret_cast<unsigned *>(visual + 0x59c) == 0,
        events != 0,
        settled
    };
}
bool visual_start_ready(uptr base, bool settled) {
    return peerlink_preview::should_complete_visual_start(visual_start_view(base, settled));
}
bool reference_visual_start_ready(uptr base, bool settled) {
    const auto *profile = peerlink_preview_engine_profile();
    if (!profile) return false;
    unsigned flow = 0;
    const bool intro = flow_leaf(base, "Match/Enter/MatchEnterDemoOnline", flow);
    uptr match = *reinterpret_cast<uptr *>(base + profile->match);
    uptr hud = match ? *reinterpret_cast<uptr *>(match + profile->match_hud) : 0;
    uptr visual = *reinterpret_cast<uptr *>(base + profile->visual);
    uptr rhi = *reinterpret_cast<uptr *>(base + profile->rhi);
    uptr holder = *reinterpret_cast<uptr *>(base + profile->menu_actor_slot);
    uptr actor = holder ? *reinterpret_cast<uptr *>(holder) : 0;
    uptr manager = actor ? *reinterpret_cast<uptr *>(actor + 0x290) : 0;
    bool stranded = actor && *reinterpret_cast<unsigned *>(actor + 0x28c) == 0 &&
        exact16(actor + 0x298, "Match/Enter/MatchEnterDemoOnline") && exact16(actor + 0x2b0, "nil") &&
        manager && !*reinterpret_cast<unsigned *>(manager + 0x398) &&
        !*reinterpret_cast<unsigned *>(manager + 0x4d0) && !*reinterpret_cast<unsigned *>(manager + 0x4e0);
    return peerlink_preview::should_drive_rendered_start({
        rhi && *reinterpret_cast<uptr *>(rhi) != base + profile->null_vtable,
        preview_inputs_ready(base), intro, flow,
        match ? static_cast<unsigned>(*reinterpret_cast<unsigned char *>(match + 0x138)) : 0U,
        match && *reinterpret_cast<unsigned char *>(match + 0x140),
        match && *reinterpret_cast<unsigned char *>(match + 0x149),
        hud && *reinterpret_cast<unsigned char *>(hud + 0x4a1b),
        visual ? *reinterpret_cast<unsigned *>(visual + 0x59c) : ~0U,
        *reinterpret_cast<uptr *>(base + profile->event_slots) != 0,
        stranded, reference_visual_stop_requested.load() != 0, settled
    });
}
void reopen_requested_menu(uptr actor) {
    uint16_t copy[64];
    auto *requested_text = *reinterpret_cast<const uint16_t **>(actor + 0x298);
    unsigned count = *reinterpret_cast<unsigned *>(actor + 0x2a0);
    for (unsigned i = 0; i < count; ++i) copy[i] = requested_text[i];
    struct { uint16_t *data; unsigned length, capacity; } saved{copy, count, count};
    unsigned first = *reinterpret_cast<unsigned char *>(actor + 0x2a8);
    unsigned second = *reinterpret_cast<unsigned char *>(actor + 0x2a9);
    reinterpret_cast<void (*)(uptr, unsigned)>(base_address + active_profile->close_menu)(actor, first);
    reinterpret_cast<void (*)(uptr, void *, unsigned, unsigned)>(base_address + active_profile->open_menu)(actor, &saved, first, second);
}
bool writable(bool yes) {
    long size = sysconf(_SC_PAGESIZE);
    if (!slot || size < 4096 || size > 65536 || (size & (size - 1))) return false;
    return !mprotect(reinterpret_cast<void *>(reinterpret_cast<uptr>(slot) & ~(static_cast<uptr>(size) - 1)),
                     static_cast<size_t>(size), yes ? PROT_READ | PROT_WRITE : PROT_READ);
}
bool restore() {
    if (!slot || !original) return false;
    if (!writable(true)) return false;
    __atomic_store_n(slot, reinterpret_cast<uptr>(original), __ATOMIC_RELEASE);
    bool ok = writable(false);
    restored.store(ok ? 1 : 0, std::memory_order_release);
    return ok;
}
struct Lock {
    uptr manager;
    Lock() : manager(reinterpret_cast<uptr (*)(unsigned)>(base_address + active_profile->task_manager)(1)) {
        if (manager) reinterpret_cast<void (*)(uptr)>(base_address + active_profile->task_lock)(manager);
    }
    ~Lock() { if (manager) reinterpret_cast<void (*)(uptr)>(base_address + active_profile->task_unlock)(manager); }
};
void menu_tick(uptr actor, float delta) {
    Tick tick = original;
    if (actor != target || active.load(std::memory_order_acquire) != 1) { tick(actor, delta); return; }
    // Retain the executing state until the callback ends so the host cannot
    // install a second request while this callback is still using its inputs.
    active.store(2, std::memory_order_release);
    bool restore_ok = false;
    {
        // arm() is called under this same recursive lock. Serialize the two
        // protection changes so one thread cannot make the page read-only
        // while the other is restoring the pointer.
        Lock lock;
        restore_ok = lock.manager && restore();
    }
    if (!restore_ok) { active.store(-1, std::memory_order_release); tick(actor, delta); return; }
    tick(actor, delta);
    Lock lock;
    if (!lock.manager) { active.store(0, std::memory_order_release); return; }
    callback_tid.store(gettid(), std::memory_order_relaxed);
    unsigned flow_state = 0;
#ifdef PEERLINK_ENGINE_LAB
    if (mode.load() == 8) {
        if (lab_intro_can_finish(base_address, true)) {
            const uptr flow = *reinterpret_cast<const uptr *>(base_address + active_profile->flow);
            const uptr task = *reinterpret_cast<const uptr *>(flow + 0x190);
            const uptr leaf = *reinterpret_cast<const uptr *>(task + 0x78) - 0xe0;
            if (!demo_finished.load(std::memory_order_acquire) &&
                !*reinterpret_cast<const unsigned char *>(leaf + 0x50)) {
                reinterpret_cast<void (*)(uptr)>(base_address + active_profile->finish_leaf)(leaf);
                reinterpret_cast<void (*)(uptr, uptr)>(base_address + active_profile->finish_transition)
                    (flow + 0x118, leaf);
                if (*reinterpret_cast<const unsigned char *>(leaf + 0x50) &&
                    (*reinterpret_cast<const uptr *>(flow + 0x170) & 4)) {
                    demo_finished.store(1, std::memory_order_release);
                    dprintf(2, "LAB_INTRO_FINISHED original_callbacks=1 gameThreadTid=%d\n", gettid());
                }
            }
            const uptr visual = *reinterpret_cast<const uptr *>(base_address + active_profile->visual);
            if (demo_finished.load(std::memory_order_acquire) && visual &&
                *reinterpret_cast<const unsigned *>(visual + 0x59c) == 8 &&
                !lab_visual_stop_requested.load(std::memory_order_acquire)) {
                reinterpret_cast<void (*)()>(base_address + active_profile->visual_stop)();
                reinterpret_cast<void (*)()>(base_address + active_profile->visual_stop2)();
                lab_visual_stop_requested.store(true, std::memory_order_release);
                dprintf(2, "LAB_INTRO_PRESENTATION_STOP original_calls=1 gameThreadTid=%d\n", gettid());
            }
        }
        active.store(0, std::memory_order_release); return;
    }
#endif
    if (mode.load() == 7) {
        if (!match_scene_requested.load(std::memory_order_acquire) &&
            peerlink_null_client_rhi_ready(base_address) && match_scene_handoff_ready(base_address)) {
            // The intro's normal proceed maps to MatchIdle. The idle flow
            // has no pending transition to rename, so request the scene via
            // the original routing entry used by the recovered preview.
            const uptr controller = *reinterpret_cast<uptr *>(base_address + active_profile->flow);
            auto route = reinterpret_cast<void (*)(uptr, const char *)>(base_address + active_profile->route_scene);
            route(controller + 0x118, reinterpret_cast<const char *>(base_address + active_profile->match_idle_name));
            match_scene_requested.store(true, std::memory_order_release);
            peerlink_journal("MATCH_SCENE_REQUEST scene=Match/MatchIdle from=completed_headless_intro gameThreadTid=%d", gettid());
        }
        active.store(0, std::memory_order_release); return;
    }
    if (mode.load() == 6) {
        uint64_t since = reference_visual_idle_since.load(std::memory_order_acquire);
        if (!reference_visual_start_sent.load() && since && now_ms() - since >= 2000 &&
            reference_visual_start_ready(base_address, true)) {
            if (!reference_visual_stop_requested.load()) {
                // Exact calls made by the original visual-start task's
                // start/tick methods at 33c8620 and 33c872c. They request
                // completion of the presentation; they do not start play.
                reinterpret_cast<void (*)()>(base_address + active_profile->visual_stop)();
                reinterpret_cast<void (*)()>(base_address + active_profile->visual_stop2)();
                reference_visual_stop_requested.store(1, std::memory_order_release);
                dprintf(2, "REFERENCE_VISUAL_STOP_REQUESTED original_ui_task=1 gameThreadTid=%d\n", gettid());
            }
            uptr visual = *reinterpret_cast<uptr *>(base_address + active_profile->visual);
            if (visual && *reinterpret_cast<unsigned *>(visual + 0x59c) == 0) {
                uptr events = reinterpret_cast<uptr (*)(unsigned)>(base_address + active_profile->task_manager)(0);
                if (events) {
                    reinterpret_cast<void (*)(uptr, unsigned, uptr)>(base_address + active_profile->enqueue_event)
                        (events, 0x105001d, 0);
                    reference_visual_start_sent.store(1, std::memory_order_release);
                    dprintf(2, "REFERENCE_VISUAL_START_EVENT original_idle_ack=1 original_ui_task=1 gameThreadTid=%d\n", gettid());
                }
            }
        }
        active.store(0, std::memory_order_release); return;
    }
    if (mode.load() == 5) {
        if (sent.load() && preview_inputs_ready(base_address) &&
            (!headless_continue.load() || peerlink_null_client_rhi_ready(base_address))) {
            const long result = peerlink_original_preview_finish(base_address);
            preview_finish_result.store(static_cast<int>(result));
            if (result == 2) preview_finished.store(1, std::memory_order_release);
        }
        active.store(0, std::memory_order_release); return;
    }
    if (mode.load() == 4) {
        uint64_t since = visual_ready_since.load(std::memory_order_acquire);
        if (!visual_start_sent.load(std::memory_order_acquire) && since &&
            now_ms() - since >= 3000 && visual_start_ready(base_address, true)) {
            uptr events = reinterpret_cast<uptr (*)(unsigned)>(base_address + active_profile->task_manager)(0);
            if (events) {
                // Same UI event emitted by the original visual-start task at
                // 0x33c880c. The original match handler checks its own ready
                // value; no player, transport or match state is assigned here.
                reinterpret_cast<void (*)(uptr, unsigned, uptr)>(base_address + active_profile->enqueue_event)
                    (events, 0x105001d, 0);
                visual_start_sent.store(1, std::memory_order_release);
                dprintf(2, "HEADLESS_VISUAL_START_EVENT original_event=1 gameThreadTid=%d\n", gettid());
            }
        }
        active.store(0, std::memory_order_release); return;
    }
    if (mode.load() == 3) {
        bool demo = flow_leaf(base_address, "Match/Enter/MatchEnterDemoOnline", flow_state);
        if (demo && flow_state == 7) {
            if (!demo_sent.load() && peerlink_original_demo_proceed(base_address) == 1) {
                demo_sent.store(1, std::memory_order_release);
                dprintf(2, "HEADLESS_INTRO_PROCEED original_event=1 gameThreadTid=%d\n", gettid());
            }
            if (demo_sent.load() && peerlink_original_demo_finish(base_address) == 1) {
                demo_finished.store(1, std::memory_order_release);
                dprintf(2, "HEADLESS_INTRO_FINISHED original_callbacks=1 gameThreadTid=%d\n", gettid());
            }
        }
        active.store(0, std::memory_order_release); return;
    }
    bool leaf = preview_leaf(base_address, flow_state);
    uptr manager = *reinterpret_cast<uptr *>(actor + 0x290);
    unsigned state = *reinterpret_cast<unsigned *>(actor + 0x28c);
    bool requested = exact16(actor + 0x298, "Match/Settings/MatchPreview");
    bool current = exact16(actor + 0x2b0, "nil");
    unsigned busy = manager ?
        (*reinterpret_cast<unsigned *>(manager + 0x398) ? 1 : 0) |
        (*reinterpret_cast<unsigned *>(manager + 0x4d0) ? 2 : 0) |
        (*reinterpret_cast<unsigned *>(manager + 0x4e0) ? 4 : 0) : 8;
    last_flow.store(static_cast<int>(flow_state)); last_menu.store(static_cast<int>(state));
    last_requested.store(requested); last_current.store(current); last_busy.store(busy);
    if (mode.load() == 1) {
        probe_done.store(1, std::memory_order_release);
        active.store(0, std::memory_order_release); return;
    }
    if (!manager) { active.store(0, std::memory_order_release); return; }
    uint64_t now = now_ms();
    bool idle = leaf && flow_state == 7 && state == 0 && requested && current && !busy;
    uint64_t since = idle_since.load();
    if (!idle) idle_since.store(0);
    else if (!since) { since = now; idle_since.store(now); }
    const bool headless_ready = headless_preview_inputs_ready(base_address);
    last_headless_ready.store(headless_ready);
    const bool graphics_wait = leaf && flow_state == 7 && state == 5 && requested && current &&
        busy == 1 && headless_ready;
    uint64_t graphics_since = graphics_wait_since.load();
    if (!graphics_wait) graphics_wait_since.store(0);
    else if (!graphics_since) { graphics_since = now; graphics_wait_since.store(now); }
    auto action = peerlink_preview::decide({leaf, flow_state, state, requested, current,
        manager && !busy, retry_count.load() != 0, idle && now - since >= 2000,
        headless_ready, busy, graphics_wait && now - graphics_since >= 2000});
    if (action == peerlink_preview::Action::RetryMenu) {
        // Same original close/request pair used by the successful QEMU host.
        reopen_requested_menu(actor);
        retry_count.fetch_add(1);
        dprintf(2, "PREVIEW_MENU_RETRY original_api=1 gameThreadTid=%d\n", gettid());
    } else if (action == peerlink_preview::Action::Continue || action == peerlink_preview::Action::ContinueHeadless) {
        const long result = peerlink_original_preview_proceed_v271(base_address);
        proceed_result.store(static_cast<int>(result));
        if (result == 1) {
            const bool headless = action == peerlink_preview::Action::ContinueHeadless;
            headless_continue.store(headless ? 1 : 0, std::memory_order_release);
            sent.store(1, std::memory_order_release);
            if (preview_inputs_ready(base_address)) {
                const long finished = peerlink_original_preview_finish(base_address);
                preview_finish_result.store(static_cast<int>(finished));
                if (finished == 2) preview_finished.store(1, std::memory_order_release);
            }
            dprintf(2, "PREVIEW_CONTINUE_QUEUED menuState=%u flowState=7 headless=%d gameThreadTid=%d\n", state, headless, gettid());
        }
    }
    active.store(0, std::memory_order_release);
}
int arm(uptr base, int requested_mode, bool user_data_synchronized = false) {
    const auto *profile = peerlink_preview_engine_profile();
    if (!profile) return -1;
    int state = active.load(std::memory_order_acquire);
    if (state < 0) return -1;
    if (state) return 0;
    uptr holder = *reinterpret_cast<uptr *>(base + profile->menu_actor_slot);
    uptr actor = holder ? *reinterpret_cast<uptr *>(holder) : 0;
    if (!actor || (*reinterpret_cast<unsigned *>(actor + 8) & 0x30)) return 0;
    auto *candidate = reinterpret_cast<uptr *>(*reinterpret_cast<uptr *>(actor) + 0x460);
    if (__atomic_load_n(candidate, __ATOMIC_ACQUIRE) != base + profile->menu_tick) return -1;
    base_address = base; target = actor; slot = candidate;
    active_profile = profile;
    original = reinterpret_cast<Tick>(base + profile->menu_tick);
    inputs_synchronized.store(user_data_synchronized ? 1 : 0, std::memory_order_release);
    mode.store(requested_mode); request_tid.store(gettid());
    if (!writable(true)) return -1;
    restored.store(0); active.store(1, std::memory_order_release);
    __atomic_store_n(slot, reinterpret_cast<uptr>(menu_tick), __ATOMIC_RELEASE);
    if (!writable(false)) { restore(); active.store(-1); return -1; }
    return 0;
}
}
extern "C" int peerlink_game_thread_tid() {
    return callback_tid.load(std::memory_order_relaxed);
}

#ifdef PEERLINK_ENGINE_LAB
extern "C" bool peerlink_install_intro_handoff_lab(uptr base) {
#if defined(__aarch64__)
    static bool attempted = false, installed = false;
    if (!attempted) {
        attempted = true;
        installed = base && peerlink_engine_version() == PEERLINK_ENGINE_1120 && install_intro_handoff(base);
        __android_log_print(ANDROID_LOG_INFO, "PeerlinkEngineHost", "LAB_INTRO_TRANSITION_HOOK installed=%d", installed);
    }
    return installed;
#else
    (void)base;
    return false;
#endif
}
#endif

// Called under the task lock. Read both the navigation scene and the menu
// actor: the scene may still be MatchIdle while the actor opens its menu.
extern "C" int peerlink_halftime_menu_state(uintptr_t base) {
    const auto *profile = peerlink_preview_engine_profile();
    if (!profile) return 0;
    constexpr char menu[] = "Match/HalfTime/MatchHalfTime";
    unsigned flow = 0;
    bool complete = false;
    if (flow_leaf(base, "Match/HalfTime/MatchHalfTimePost", flow)) return 4;
    if (flow_leaf(base, "Match/HalfTime/MatchHalfTimeTimeUpDemo", flow)) return 6;
    const bool halftime = flow_leaf(base, menu, flow, &complete);
    if (halftime && complete) return 4;
    const uptr holder = *reinterpret_cast<const uptr *>(base + profile->menu_actor_slot);
    const uptr actor = holder ? *reinterpret_cast<const uptr *>(holder) : 0;
    const bool open = actor && !(*reinterpret_cast<const unsigned *>(actor + 8) & 0x30) &&
        *reinterpret_cast<const unsigned *>(actor + 0x28c) == 6 && exact16(actor + 0x2b0, menu);
    if (open) return 5;
    if (halftime && flow == 7) return 3;
    if (halftime) return 2;
    return flow_leaf(base, "Match/MatchIdle", flow) ? 1 : 0;
}
extern "C" long peerlink_preview_drive(uintptr_t base, bool user_data_synchronized) {
    if (!base) return -1;
    if (sent.load(std::memory_order_acquire)) {
        if (preview_finished.load(std::memory_order_acquire)) return 1;
        return arm(base, 5, user_data_synchronized);
    }
    unsigned flow = 0;
    if (!preview_leaf(base, flow)) return 0;
    if (!started.load()) started.store(now_ms());
    if (now_ms() - started.load() > 300000) return -2;
    return arm(base, 2, user_data_synchronized);
}
extern "C" long peerlink_demo_drive(uintptr_t base) {
    const auto *profile = peerlink_preview_engine_profile();
    if (!base || !profile) return -1;
    if (demo_finished.load(std::memory_order_acquire)) return 1;
    unsigned flow = 0;
    if (!flow_leaf(base, "Match/Enter/MatchEnterDemoOnline", flow)) return 0;
#ifdef PEERLINK_ENGINE_LAB
    if (flow == 0 && lab_intro_can_finish(base, false)) return arm(base, 8);
#endif
    if (flow != 7) return 0;
    if (demo_sent.load(std::memory_order_acquire)) {
        uptr match = *reinterpret_cast<uptr *>(base + profile->match);
        if (!match) return 0;
        unsigned phase = *reinterpret_cast<unsigned char *>(match + 0x138);
        if (phase != 13 && phase != 12) return 0;
    }
    return arm(base, 3);
}
extern "C" long peerlink_visual_start_drive(uintptr_t base) {
    if (!base) return -1;
    if (visual_start_sent.load(std::memory_order_acquire)) {
        if (match_scene_seen.load(std::memory_order_acquire)) return 1;
        unsigned flow = 0;
        if (flow_leaf(base, "Match/MatchIdle", flow)) {
            match_scene_seen.store(true, std::memory_order_release);
            peerlink_journal("MATCH_SCENE_ENTERED scene=Match/MatchIdle flowState=%u requestedByHost=%d",
                flow, match_scene_requested.load(std::memory_order_acquire));
            return 1;
        }
        if (!match_scene_requested.load(std::memory_order_acquire) && match_scene_handoff_ready(base)) {
            // A scene-observer failure after successful kickoff should not
            // abort a running match. Keep the original match handler alive.
            if (arm(base, 7) < 0) {
                match_scene_requested.store(true, std::memory_order_release);
                peerlink_journal("MATCH_SCENE_REQUEST_FAILED scene=Match/MatchIdle");
            }
        }
        return 1;
    }
    if (!visual_start_ready(base, true)) {
        visual_ready_since.store(0, std::memory_order_release);
#ifdef PEERLINK_ENGINE_LAB
        const auto *profile = peerlink_preview_engine_profile();
        const uptr visual = profile ? *reinterpret_cast<const uptr *>(base + profile->visual) : 0;
        if (lab_intro_can_finish(base, true) && demo_finished.load(std::memory_order_acquire) &&
            !lab_visual_stop_requested.load(std::memory_order_acquire) && visual &&
            *reinterpret_cast<const unsigned *>(visual + 0x59c) == 8) return arm(base, 8);
#endif
        return 0;
    }
    uint64_t since = visual_ready_since.load(std::memory_order_acquire);
    if (!since) {
        visual_ready_since.store(now_ms(), std::memory_order_release);
        return 0;
    }
    if (now_ms() - since < 3000) return 0;
    return arm(base, 4);
}
#ifdef PEERLINK_ENGINE_LAB
extern "C" void peerlink_visual_start_lab_diagnostics(uptr base, char *text, size_t size) {
    const auto state = visual_start_view(base, true);
    snprintf(text, size, "introFinished=%d sceneComplete=%d phase=%u gateOpen=%d ready=%d "
        "hudComplete=%d visualIdle=%d taskReady=%d eventQueued=%d",
        state.intro_finished, state.intro_leaf_completed, state.match_phase, state.match_gate_open,
        state.original_ready, state.hud_complete, state.visual_idle, state.event_manager_present,
        visual_start_sent.load(std::memory_order_acquire));
}
#endif
extern "C" long peerlink_reference_intro_drive(uintptr_t base, bool user_data_synchronized) {
    if (!base || !user_data_synchronized) return 0;
    if (reference_visual_start_sent.load(std::memory_order_acquire)) return 1;
    if (!reference_visual_start_ready(base, true)) {
        reference_visual_idle_since.store(0, std::memory_order_release);
        return 0;
    }
    uint64_t since = reference_visual_idle_since.load(std::memory_order_acquire);
    if (!since) {
        reference_visual_idle_since.store(now_ms(), std::memory_order_release);
        return 0;
    }
    if (now_ms() - since < 2000) return 0;
    return arm(base, 6, user_data_synchronized);
}
extern "C" long peerlink_preview_probe(uintptr_t base) {
    if (probe_done.load(std::memory_order_acquire)) return 1;
    return base ? arm(base, 1) : -1;
}
extern "C" void peerlink_preview_stop() {
    if (!base_address) return;
    Lock lock;
    if (!lock.manager) return;
    if (active.load() == 1) { restore(); active.store(0); }
}
extern "C" bool peerlink_preview_ready_sent() {
    return sent.load(std::memory_order_acquire) != 0;
}

extern "C" void peerlink_preview_diagnostics(char *text, size_t size) {
    snprintf(text, size, "previewMenuState=%d previewMenuFlow=%d previewRequested=%d previewCurrentNil=%d previewManagerBusy=%u previewMenuRetries=%d previewContinueQueued=%d headlessPreviewInputsReady=%d headlessPreviewContinueQueued=%d previewProceedResult=%d headlessPreviewFinished=%d previewFinishResult=%d introProceedQueued=%d introFinished=%d visualStartEventQueued=%d referenceVisualStopRequested=%d referenceVisualStartQueued=%d previewCallbackActive=%d previewCallbackRestored=%d previewProbeDone=%d previewRequestTid=%d previewCallbackTid=%d",
        last_menu.load(), last_flow.load(), last_requested.load(), last_current.load(), last_busy.load(),
        retry_count.load(), sent.load(), last_headless_ready.load(), headless_continue.load(), proceed_result.load(), preview_finished.load(), preview_finish_result.load(),
        demo_sent.load(), demo_finished.load(), visual_start_sent.load(), reference_visual_stop_requested.load(), reference_visual_start_sent.load(), active.load(), restored.load(), probe_done.load(), request_tid.load(), callback_tid.load());
}
