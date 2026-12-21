#include "game_work_mailbox.h"
#include "tick_measurements.h"
#include "hidden_pitch.h"
#include "frame_rest.h"
#include "idle_room_pacer.h"
#include "diagnostic_journal.h"
#include "engine_version.h"
#include "executable_patch.h"

#include <cerrno>
#include <cinttypes>
#include <cstdio>
#include <cstring>
#include <ctime>
#include <fcntl.h>
#include <jni.h>
#include <sys/mman.h>
#include <unistd.h>

extern "C" bool peerlink_null_client_rhi_ready(uintptr_t base);

namespace {
peerlink::GameWorkMailbox work;
peerlink::TickMeasurements measurements;
std::atomic<bool> sample_runqueue{false};
std::atomic<bool> skip_live_pitch{false};
peerlink::IdleRoomPacer empty_room;
std::atomic<uint32_t> rests{0}, rest_late{0}, rest_errors{0}, rest_guard_us{0}, rest_cooling{0};

#if defined(__aarch64__)
struct TimingProfile {
    uintptr_t rate_call, console_manager, game_tick_call, game_tick, frame_counter;
};
constexpr TimingProfile kTiming1111{0x602a328, 0x4291e8c, 0x2883ac8, 0x5d02d3c, 0x9fa9f38};
constexpr TimingProfile kTiming1120{0x617eef4, 0x43e6704, 0x28cf6e8, 0x5e57908, 0xa267078};
const TimingProfile *timing = nullptr;
uintptr_t engine_base = 0;

struct PacingBudget {
    uint64_t selection = 0;
    uint64_t frame = 0;
    int64_t nanoseconds = 0;
    uint64_t observation = 0;
    int64_t pacing_start_ns = 0;
    int64_t pacing_cpu_start_ns = 0;
    peerlink::LiveWait wait_kind = peerlink::LiveWait::Other;
    bool late_wake = false;
};
thread_local PacingBudget budget;

uint64_t engine_frame() {
    return *reinterpret_cast<const uint64_t *>(engine_base + timing->frame_counter);
}

int64_t read_clock_ns(clockid_t clock) {
    timespec now;
    if (clock_gettime(clock, &now) != 0) return 0;
    return static_cast<int64_t>(now.tv_sec) * 1'000'000'000 + now.tv_nsec;
}

#if defined(PEERLINK_ENGINE_LAB)
// Only the private, pinned 11.2 ARM64 bot process reaches this callback.
// Its long wait receives the coarse seconds in s0. The engine has already
// computed the absolute CLOCK_MONOTONIC deadline in d10. The final time
// check and every simulation step remain in the original loop.
constexpr uintptr_t kCoarseCall = 0x617f07c;
constexpr uintptr_t kOriginalSleep = 0x43f5f08;

// Only the pre-match interval uses this lease. The clock and frame are
// read on the same thread as the original sleep. A missed service poll
// or a switch to active match timing cannot extend it indefinitely.
static std::atomic<int64_t> setup_until_ns{0};
static std::atomic<bool> setup_available{false};
static std::atomic<uint32_t> setup_rests{0}, setup_late{0};
static thread_local uint64_t setup_frame = 0;
static thread_local int64_t setup_period = 0;


extern "C" __attribute__((used, noinline, visibility("hidden")))
void peerlink_rest_before_tick(float seconds, double deadline_seconds) {
    auto original = reinterpret_cast<void (*)(float)>(engine_base + kOriginalSleep);
    const bool active = budget.observation && budget.observation == measurements.selection() &&
                        budget.frame == engine_frame();
    const auto until = !active && setup_period && setup_frame == engine_frame()
        ? setup_until_ns.load(std::memory_order_relaxed) : 0;
    if ((!active && !until) || !(seconds > 0.f && seconds < .042f) ||
        !(deadline_seconds > 0. && deadline_seconds < 4.0e9)) {
        original(seconds);
        return;
    }
    const int saved_errno = errno;
    const auto deadline = static_cast<int64_t>(deadline_seconds * 1.0e9);
    const auto coarse = static_cast<int64_t>(static_cast<double>(seconds) * 1.0e9);
    thread_local peerlink::FrameRest match_rest, setup_rest;
    auto& rest = active ? match_rest : setup_rest;
    const auto now = read_clock_ns(CLOCK_MONOTONIC);
    if (!active && (now <= 0 || now >= until || deadline >= until || empty_room.active() ||
        static_cast<uint32_t>(measurements.selection()) || static_cast<uint32_t>(work.selection()))) {
        errno = saved_errno;
        original(seconds);
        return;
    }
    const bool live = active && budget.nanoseconds == 16'666'666 &&
                      skip_live_pitch.load(std::memory_order_relaxed);
    if (active && !live) rest.resetEvidence();
    const auto target = rest.plan(now, deadline, coarse, active ? budget.nanoseconds : setup_period);
    if (!target) {
        const bool observe = live && rest.cooling() && rest.cooling() != UINT32_MAX;
        errno = saved_errno;
        original(seconds);
        const int result_errno = errno;
        if (observe) {
            const auto woke = read_clock_ns(CLOCK_MONOTONIC);
            if (budget.observation == measurements.selection() &&
                skip_live_pitch.load(std::memory_order_relaxed)) {
                budget.wait_kind = peerlink::LiveWait::Fallback;
                rest.observeFallback(now, deadline, coarse, budget.nanoseconds, woke);
            } else rest.resetEvidence();
        }
        if (active) rest_cooling.store(rest.cooling(), std::memory_order_relaxed);
        errno = result_errno;
        return;
    }
    const timespec wake{static_cast<time_t>(target / 1'000'000'000), static_cast<long>(target % 1'000'000'000)};
    const auto status = clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &wake, nullptr);
    const auto woke = read_clock_ns(CLOCK_MONOTONIC);
    if (live && rest.recovered(now) && !status && woke >= target) {
        budget.wait_kind = peerlink::LiveWait::Recovered;
        budget.late_wake = woke >= deadline;
    }
    rest.complete(target, woke, deadline, status == 0);
    if (active) {
        rests.fetch_add(1, std::memory_order_relaxed);
        if (woke >= deadline) rest_late.fetch_add(1, std::memory_order_relaxed);
        rest_guard_us.store(static_cast<uint32_t>(rest.guard() / 1000), std::memory_order_relaxed);
        rest_cooling.store(rest.cooling(), std::memory_order_relaxed);
    } else {
        setup_rests.fetch_add(1, std::memory_order_relaxed);
        if (woke >= deadline) setup_late.fetch_add(1, std::memory_order_relaxed);
    }
    errno = saved_errno;
    if (status || woke < target) {
        rest_errors.fetch_add(1, std::memory_order_relaxed);
        // If interrupted, only finish the unelapsed portion of the stock
        // coarse wait. The engine independently rechecks its deadline.
        if (woke >= now && woke - now < coarse)
            original(static_cast<float>((coarse - (woke - now)) * 1.0e-9));
    }
}

__attribute__((naked)) void rest_before_tick() {
    __asm__ volatile("fmov d1, d10\nb peerlink_rest_before_tick");
}
#endif

// Linux schedstat field 2 is time runnable on a run queue, in nanoseconds.
// Procfs never writes to storage. Unavailable or malformed counters are omitted.
int64_t read_runqueue_ns(int fd) {
    if (fd < 0) return -1;
    char buf[120];
    const auto n = pread(fd, buf, sizeof(buf) - 1, 0);
    if (n <= 0) return -1;
    buf[n] = 0;
    uint64_t running, waiting;
    return std::sscanf(buf, "%" SCNu64 " %" SCNu64, &running, &waiting) == 2 && waiting <= INT64_MAX
        ? static_cast<int64_t>(waiting) : -1;
}

extern "C" __attribute__((used, noinline, visibility("hidden")))
uintptr_t peerlink_observe_pacing_budget(float frames_per_second) {
    const auto token = work.selection();
    const auto observation = measurements.selection();
#if defined(PEERLINK_ENGINE_LAB)
    setup_period = 0;
    if (!static_cast<uint32_t>(token) && !static_cast<uint32_t>(observation) &&
        setup_until_ns.load(std::memory_order_relaxed) && !empty_room.active() &&
        frames_per_second == 60.0f) {
        setup_frame = engine_frame();
        setup_period = 1'000'000'000LL / 60;
    }
#endif
    if (!static_cast<uint32_t>(token) && !static_cast<uint32_t>(observation) &&
        empty_room.active() && peerlink::IdleRoomPacer::eligible(frames_per_second)) {
        const int saved_errno = errno;
        empty_room.pace(read_clock_ns(CLOCK_THREAD_CPUTIME_ID));
        errno = saved_errno;
    }
    if (static_cast<uint32_t>(token) || static_cast<uint32_t>(observation)) {
        const int saved_errno = errno;
        const auto tid = static_cast<uint32_t>(gettid());
        const bool to_hint = static_cast<uint32_t>(token) == tid;
        const bool to_measure = static_cast<uint32_t>(observation) == tid;
        if (to_hint || to_measure) {
            // A positive engine-selected rate is required. Custom timesteps
            // can bypass this pacing path entirely.
            const int64_t period = frames_per_second >= 1.0f && frames_per_second <= 1000.0f
                ? static_cast<int64_t>(1'000'000'000.0 / frames_per_second) : 0;
            budget = {to_hint ? token : 0, engine_frame(), period, to_measure ? observation : 0,
                      to_measure ? read_clock_ns(CLOCK_MONOTONIC) : 0,
                      to_measure ? read_clock_ns(CLOCK_THREAD_CPUTIME_ID) : 0};
        }
        errno = saved_errno;
    }
    return reinterpret_cast<uintptr_t (*)()>(engine_base + timing->console_manager)();
}

// s8 contains the live max tick rate or its fixed-rate override. The replaced
// BL takes no arguments and still returns the original console manager.
__attribute__((naked)) void observe_pacing_budget() {
    __asm__ volatile("fmov s0, s8\nb peerlink_observe_pacing_budget");
}

// Unreal's world and viewport may change at travel. Reacquire both on the
// game thread; never call an engine function on a previously saved pointer.
void update_hidden_pitch(uintptr_t game_engine) {
    if (timing != &kTiming1120) return;
    static peerlink::HiddenPitch policy;
    static unsigned until_probe = 0;
    static bool last_live = false;
    static uintptr_t last_reported_viewport = 0;
    const bool live = skip_live_pitch.load(std::memory_order_relaxed);
    const bool transition = live != last_live;
    last_live = live;
    if (transition) last_reported_viewport = 0;
    if (!live && !policy.changed_viewport) return;
    if (!transition && until_probe) { --until_probe; return; }
    until_probe = 26;
    const int saved_errno = errno;
    // These UGameplayStatics accessors and UWorld::GetGameViewport belong to
    // the SHA-verified 11.2.1 engine. The timing hook is headless-only.
    const uintptr_t world = *reinterpret_cast<const uintptr_t *>(engine_base + 0xa62a260);
    const uintptr_t active_engine = *reinterpret_cast<const uintptr_t *>(engine_base + 0xa621e00);
    if (world && active_engine == game_engine && peerlink_null_client_rhi_ready(engine_base)) {
        const auto viewport_for = reinterpret_cast<uintptr_t (*)(uintptr_t)>(engine_base + 0x61bba34);
        const auto drawing = reinterpret_cast<bool (*)(uintptr_t)>(engine_base + 0x5e6b89c);
        const auto set_drawing = reinterpret_cast<void (*)(uintptr_t, bool)>(engine_base + 0x5e6b840);
        const uintptr_t viewport = viewport_for(world);
        if (viewport) {
            const bool before = drawing(world);
            const auto action = policy.action(viewport, live, before);
            if (action != peerlink::HiddenPitch::Action::None) {
                const bool enable = action == peerlink::HiddenPitch::Action::Restore;
                set_drawing(world, enable);
                const bool after = drawing(world);
                if (after == enable) policy.applied(viewport, action);
                if (after == enable || last_reported_viewport != viewport)
                    peerlink_journal("BOT_PITCH_DRAW live=%u before=%u after=%u verified=%u",
                        unsigned(live), unsigned(before), unsigned(after), unsigned(after == enable));
            } else if (last_reported_viewport != viewport) {
                peerlink_journal("BOT_PITCH_DRAW live=%u alreadyDrawing=%u", unsigned(live), unsigned(before));
            }
            last_reported_viewport = viewport;
        } else if (transition) {
            peerlink_journal("BOT_PITCH_DRAW live=%u waitingForViewport=1", unsigned(live));
        }
    } else if (transition) {
        peerlink_journal("BOT_PITCH_DRAW live=%u waitingForWorld=1", unsigned(live));
    }
    errno = saved_errno;
}

using GameTick = void (*)(uintptr_t, float, uint32_t);

extern "C" __attribute__((used, noinline, visibility("hidden")))
void peerlink_observe_game_tick(uintptr_t engine, uint32_t idle, GameTick tick, float delta) {
    if (!idle && reinterpret_cast<uintptr_t>(tick) == engine_base + timing->game_tick)
        update_hidden_pitch(engine);
    const auto timing_sample = budget;
    const bool hint = timing_sample.selection && timing_sample.selection == work.selection();
    const bool observe = timing_sample.observation && timing_sample.observation == measurements.selection();
    if ((!hint && !observe) || reinterpret_cast<uintptr_t>(tick) != engine_base + timing->game_tick ||
        idle || timing_sample.frame != engine_frame() || !timing_sample.nanoseconds) {
        tick(engine, delta, idle);
        return;
    }
    budget = {};
    const int before_errno = errno;
    // Sample only the bot's own thread. An uneven interval avoids locking
    // onto one phase of the match. Ordinary rooms need no system-wide scan.
    thread_local int64_t next_queue_ns = 0;
    const bool check_queue = observe && timing_sample.pacing_start_ns >= next_queue_ns &&
        (sample_runqueue.load(std::memory_order_relaxed) ||
         (timing == &kTiming1120 && skip_live_pitch.load(std::memory_order_relaxed)));
    int queue_fd = -1;
    const auto probe_start = check_queue ? read_clock_ns(CLOCK_MONOTONIC) : 0;
    if (check_queue) {
        next_queue_ns = timing_sample.pacing_start_ns + 200'000'000 +
            static_cast<int64_t>(timing_sample.frame % 7) * 11'000'000;
        queue_fd = open("/proc/thread-self/schedstat", O_RDONLY | O_CLOEXEC);
    }
    const int64_t queue_before = read_runqueue_ns(queue_fd);
    const auto start = read_clock_ns(CLOCK_MONOTONIC);
    const auto cpu_start = observe ? read_clock_ns(CLOCK_THREAD_CPUTIME_ID) : 0;
    errno = before_errno;
    tick(engine, delta, idle);
    const int after_errno = errno;
    const auto cpu_end = observe ? read_clock_ns(CLOCK_THREAD_CPUTIME_ID) : 0;
    const auto end = read_clock_ns(CLOCK_MONOTONIC);
    const int64_t queue_after = read_runqueue_ns(queue_fd);
    if (queue_fd >= 0) close(queue_fd);
    bool valid_probe = false;
    if (check_queue) {
        const auto probe_end = read_clock_ns(CLOCK_MONOTONIC);
        valid_probe = queue_before >= 0 && queue_after >= queue_before && probe_start > 0 &&
            probe_end >= end && start >= probe_start && start - probe_start <= 250'000 &&
            probe_end - end <= 250'000;
        if (!valid_probe) {
            // Do not keep probing at frame cadence on unsupported or slow kernels.
            next_queue_ns = end + 15'000'000'000LL;
        }
    }
    if (start > 0 && end > start) {
        if (hint) work.publish(timing_sample.selection, {start, end - start, timing_sample.nanoseconds});
        if (observe) measurements.record(timing_sample.observation, timing_sample.frame, timing_sample.pacing_start_ns,
            start, end - start, timing_sample.nanoseconds, cpu_start && cpu_end >= cpu_start ? cpu_end - cpu_start : -1,
            check_queue, valid_probe ? queue_after - queue_before : -1,
            timing_sample.pacing_cpu_start_ns > 0 && cpu_start >= timing_sample.pacing_cpu_start_ns
                ? cpu_start - timing_sample.pacing_cpu_start_ns : -1,
            timing_sample.wait_kind, timing_sample.late_wake);
    }
    errno = after_errno;
}

// Pass through the existing vtable target and preserve x0, w1 and s0.
__attribute__((naked)) void observe_game_tick() {
    __asm__ volatile("mov x2, x8\nb peerlink_observe_game_tick");
}

struct Thunk {
    uint32_t load = 0x58000050;   // ldr x16, [pc, #8]
    uint32_t branch = 0xd61f0200; // br x16
    uintptr_t target;
};
static_assert(sizeof(Thunk) == 16);
static_assert(std::atomic<uint64_t>::is_always_lock_free);

constexpr uintptr_t kBranchRange = 1U << 27;
constexpr uint32_t branch_link(uintptr_t from, uintptr_t to) {
    const auto distance = static_cast<intptr_t>(to) - static_cast<intptr_t>(from);
    if (distance % 4 || distance < -static_cast<intptr_t>(kBranchRange) ||
        distance >= static_cast<intptr_t>(kBranchRange)) return 0;
    return 0x94000000 | (static_cast<uint32_t>(distance / 4) & 0x03ffffff);
}

#if defined(PEERLINK_ENGINE_LAB)
bool install_rest(uintptr_t base, uintptr_t thunk, peerlink::CodePatchFailure &failure) {
    // Verify the monotonic clock reads, deadline addition, >5 ms condition,
    // 2 ms reserve and both distinct calls. Never change the final yield.
    constexpr uint32_t setup[] = {
        0x529ae148,0x1e22c160,0x72a77468,0x1e270101,0x1e60294a,0x1e212160,0x540000cd,
        0x52824de8,0x72b76068,0x1e270100,0x1e202960,branch_link(kCoarseCall, kOriginalSleep),
        0x910063e1,0x52800020,branch_link(0x617f088,0x8e58aa0)
    };
    constexpr uint32_t tail[] = {0x1e6a2000,0x54000225,0xd2d9acb7,0xf2e839b7,0x2f00e400,
        branch_link(0x617f0c4,kOriginalSleep)};
    constexpr uint32_t clock[] = {0x52800020,branch_link(0x617efec,0x8e58aa0)};
    const uint32_t call = branch_link(base + kCoarseCall, thunk);
    if (!call || std::memcmp(reinterpret_cast<const void *>(base + 0x617f050), setup, sizeof(setup)) ||
        std::memcmp(reinterpret_cast<const void *>(base + 0x617f0b0), tail, sizeof(tail)) ||
        std::memcmp(reinterpret_cast<const void *>(base + 0x617efe8), clock, sizeof(clock))) return false;
    return peerlink::replace_executable_bytes(base + kCoarseCall, &call, sizeof(call), &failure);
}
#endif

bool install_timing(uintptr_t base, const TimingProfile &profile, peerlink::CodePatchFailure &failure,
                    bool frame_rest) {
    const uint32_t rate_code[] = {0x395e9268, 0x2f00e40b, 0xbd47aa61, 0x721a011f,
        0x1e210c08, 0x1e202108, 0x540000ed, 0x1e2e1000, 0x2f00e401,
        0x1e281800, 0x1e293800, 0x1e202008, 0x1e21ac0b, branch_link(profile.rate_call, profile.console_manager)};
    constexpr uint32_t tick_code[] = {0xf9400320, 0x2a1f03e1, 0xfd400380, 0xf9400008,
        0x1e624000, 0xf9415d08, 0xd63f0100};
    const auto rate = base + profile.rate_call;
    const auto tick = base + profile.game_tick_call;
    if (!base || std::memcmp(reinterpret_cast<const void *>(rate + 4 - sizeof(rate_code)), rate_code, sizeof(rate_code)) ||
        std::memcmp(reinterpret_cast<const void *>(tick + 4 - sizeof(tick_code)), tick_code, sizeof(tick_code))) return false;
    const long page_size = sysconf(_SC_PAGESIZE);
    if (page_size < 4096 || page_size > 65536 || (page_size & (page_size - 1))) return false;
    const auto lower = rate > kBranchRange ? rate - kBranchRange + 4 : 0x10000;
    void *page = peerlink::reserve_writable_page(lower, tick + kBranchRange, page_size);
    if (page == MAP_FAILED) {
        failure = {"timing_mapping", errno, static_cast<size_t>(page_size)};
        return false;
    }
    const Thunk thunks[] = {
        {0x58000050, 0xd61f0200, reinterpret_cast<uintptr_t>(&observe_pacing_budget)},
        {0x58000050, 0xd61f0200, reinterpret_cast<uintptr_t>(&observe_game_tick)},
#if defined(PEERLINK_ENGINE_LAB)
        {0x58000050, 0xd61f0200, reinterpret_cast<uintptr_t>(&rest_before_tick)},
#endif
    };
    std::memcpy(page, thunks, sizeof(thunks));
    const auto entry = reinterpret_cast<uintptr_t>(page);
    const uint32_t pacing_branch = branch_link(rate, entry);
    const uint32_t tick_branch = branch_link(tick, entry + sizeof(Thunk));
    if (!pacing_branch || !tick_branch) {
        failure = {"timing_branch_range", 0, static_cast<size_t>(page_size)};
    } else if (mprotect(page, page_size, PROT_READ | PROT_EXEC) != 0) {
        failure = {"timing_execute", errno, static_cast<size_t>(page_size)};
    } else {
        __builtin___clear_cache(static_cast<char *>(page), static_cast<char *>(page) + sizeof(thunks));
        engine_base = base;
        timing = &profile;
        if (peerlink::replace_executable_bytes(rate, &pacing_branch, sizeof(pacing_branch), &failure)) {
            // The first branch owns this mapping. If the second fails, no
            // samples are requested and the first wrapper only forwards.
            if (!peerlink::replace_executable_bytes(tick, &tick_branch, sizeof(tick_branch), &failure))
                return false;
#if defined(PEERLINK_ENGINE_LAB)
            if (frame_rest && &profile == &kTiming1120) {
                peerlink::CodePatchFailure reason{"wait_instruction_check", 0, 0};
                const bool ok = install_rest(base, entry + 2 * sizeof(Thunk), reason);
                setup_available.store(ok, std::memory_order_release);
                peerlink_journal("BOT_FRAME_REST installed=%u operation=%s errno=%d",
                                 unsigned(ok), ok ? "none" : reason.operation, reason.error);
            }
#else
            (void)frame_rest;
#endif
            return true;
        }
    }
    munmap(page, page_size);
    return false;
}
#endif
} // namespace

extern "C" JNIEXPORT jboolean JNICALL Java_com_peerlink_app_bot_EngineRuntime_nativeInstallGameplayTiming(
        JNIEnv *, jobject, jlong base, jboolean frame_rest) {
#if defined(__aarch64__)
    static bool attempted = false, installed = false;
    if (!attempted) {
        attempted = true;
        const int version = peerlink_engine_version();
        const auto *profile = version == PEERLINK_ENGINE_1111 ? &kTiming1111 :
            version == PEERLINK_ENGINE_1121 ? &kTiming1120 : nullptr;
        peerlink::CodePatchFailure failure{profile ? "instruction_check" : "engine_version", 0, 0};
        if (profile) installed = install_timing(static_cast<uintptr_t>(base), *profile, failure, frame_rest == JNI_TRUE);
        peerlink_journal("BOT_CPU_HINT_TIMING available=%u operation=%s errno=%d",
            unsigned(installed), failure.operation, failure.error);
    }
    return installed;
#else
    (void)base;
    return JNI_FALSE;
#endif
}

extern "C" JNIEXPORT void JNICALL Java_com_peerlink_app_bot_EngineRuntime_nativeSetupRest(
        JNIEnv *, jobject, jboolean waiting) {
#if defined(PEERLINK_ENGINE_LAB) && defined(__aarch64__)
    if (!setup_available.load(std::memory_order_acquire)) return;
    const auto now = waiting == JNI_TRUE ? read_clock_ns(CLOCK_MONOTONIC) : 0;
    const auto until = now > 0 ? now + 1'500'000'000LL : 0;
    const auto previous = setup_until_ns.exchange(until, std::memory_order_relaxed);
    if (!previous && until) peerlink_journal("BOT_FRAME_SETUP enabled=1");
    if (previous && !until)
        peerlink_journal("BOT_FRAME_SETUP enabled=0 rests=%u late=%u",
            setup_rests.load(std::memory_order_relaxed), setup_late.load(std::memory_order_relaxed));
#else
    (void)waiting;
#endif
}

extern "C" JNIEXPORT void JNICALL Java_com_peerlink_app_bot_EngineRuntime_nativeRoomWaiting(
        JNIEnv *, jobject, jboolean alone, jboolean retiring) {
    if (alone && !retiring) {
        if (empty_room.renew()) peerlink_journal("BOT_ROOM_IDLE state=waiting targetHz=30");
    } else {
        const auto s = empty_room.release(retiring);
        if (s.window_ns > 0)
            peerlink_journal("BOT_ROOM_IDLE state=released elapsedMs=%" PRId64
                             " callbacks=%" PRIu64 " rests=%" PRIu64 " restMs=%" PRId64
                             " threadCpuMs=%" PRId64 " retired=%d",
                             s.window_ns / 1000000, s.callbacks, s.rests, s.rest_ns / 1000000,
                             s.thread_cpu_ns / 1000000, int(retiring));
    }
}

extern "C" JNIEXPORT void JNICALL Java_com_peerlink_app_bot_EngineRuntime_nativeSetHiddenPitchPlay(
        JNIEnv *, jobject, jboolean active) {
    // Drawing and video decoding have separate clocks. Pausing the global
    // movie clock here can force the decoder to catch up after each break.
    skip_live_pitch.store(active == JNI_TRUE, std::memory_order_relaxed);
}

extern "C" JNIEXPORT void JNICALL Java_com_peerlink_app_bot_EngineRuntime_nativeSelectTickThread(
        JNIEnv *, jobject, jint tid, jboolean detailed) {
    sample_runqueue.store(detailed == JNI_TRUE, std::memory_order_relaxed);
    measurements.select(tid > 0 ? static_cast<uint32_t>(tid) : 0);
}

extern "C" JNIEXPORT jstring JNICALL Java_com_peerlink_app_bot_EngineRuntime_nativeDrainTickTiming(
        JNIEnv *env, jobject, jint tid) {
    const auto w = measurements.drain(tid > 0 ? static_cast<uint32_t>(tid) : 0);
    if (!w.ticks) return nullptr;
    char line[1536];
    std::snprintf(line, sizeof(line), "ticks=%u overBudget=%u tickWallUs=%" PRId64
        " tickBudgetUs=%" PRId64 " maxTickUs=%" PRId64 " cpuTicks=%u tickCpuUs=%" PRId64
        " tickOffCpuUs=%" PRId64 " gapSamples=%u startGapsOver1p5Budget=%u maxStartGapUs=%" PRId64
        " pacingSamples=%u pacingToTickUs=%" PRId64 " queueAttempts=%u queueTicks=%u"
        " queueSampledWallUs=%" PRId64 " tickRunnableWaitUs=%" PRId64
        " lateCpuTicks=%u lateCpuOverBudget=%u lateCpuUs=%" PRId64 " lateOffCpuUs=%" PRId64
        " pacingCpuTicks=%u pacingCpuUs=%" PRId64 " pacingSampledWallUs=%" PRId64
        " lateQueueTicks=%u lateQueueCpuUs=%" PRId64 " lateQueueWaitUs=%" PRId64
        " lateQueueOtherUs=%" PRId64
        " restsTotal=%u lateRestsTotal=%u restErrorsTotal=%u restGuardUs=%u restCooldown=%u"
        " fallbackSteps=%u fallbackPacingCpuUs=%" PRId64
        " recoveredSteps=%u recoveredPacingCpuUs=%" PRId64 " recoveredLate=%u",
        w.ticks, w.over_budget, w.elapsed_ns / 1000,
        w.budget_ns / 1000, w.max_elapsed_ns / 1000, w.cpu_samples, w.cpu_ns / 1000,
        (w.cpu_sampled_elapsed_ns - w.cpu_ns) / 1000, w.gap_samples, w.long_gaps, w.max_gap_ns / 1000,
        w.pacing_samples, w.pacing_to_tick_ns / 1000, w.runqueue_attempts, w.runqueue_samples,
        w.runqueue_sampled_elapsed_ns / 1000, w.runqueue_wait_ns / 1000,
        w.late_cpu_samples, w.late_cpu_over_budget, w.late_cpu_ns / 1000, w.late_off_cpu_ns / 1000,
        w.pacing_cpu_samples, w.pacing_cpu_ns / 1000, w.pacing_cpu_elapsed_ns / 1000,
        w.late_queue_samples, w.late_queue_cpu_ns / 1000, w.late_queue_wait_ns / 1000,
        w.late_queue_other_ns / 1000,
        rests.load(std::memory_order_relaxed), rest_late.load(std::memory_order_relaxed),
        rest_errors.load(std::memory_order_relaxed), rest_guard_us.load(std::memory_order_relaxed),
        rest_cooling.load(std::memory_order_relaxed),
        w.fallback_samples, w.fallback_pacing_ns / 1000,
        w.recovered_samples, w.recovered_pacing_ns / 1000, w.recovered_late);
    return env->NewStringUTF(line);
}

extern "C" JNIEXPORT jlong JNICALL Java_com_peerlink_app_bot_BotPerformanceHints_nativeSelectThread(
        JNIEnv *, jobject, jint tid) {
    return static_cast<jlong>(work.select_thread(tid > 0 ? static_cast<uint32_t>(tid) : 0));
}

extern "C" JNIEXPORT jint JNICALL Java_com_peerlink_app_bot_BotPerformanceHints_nativeWaitForWork(
        JNIEnv *env, jobject, jlong token, jlongArray result) {
    peerlink::GameWorkSample sample;
    const auto status = work.wait(static_cast<uint64_t>(token), sample, std::chrono::seconds(2));
    if (status == peerlink::GameWorkMailbox::Sample) {
        const jlong values[] = {sample.start_ns, sample.elapsed_ns, sample.budget_ns};
        env->SetLongArrayRegion(result, 0, 3, values);
    }
    return status;
}
