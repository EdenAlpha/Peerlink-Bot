#include "game_work_mailbox.h"
#include "diagnostic_journal.h"
#include "engine_version.h"
#include "executable_patch.h"

#include <cerrno>
#include <cstring>
#include <ctime>
#include <jni.h>
#include <sys/mman.h>
#include <unistd.h>

namespace {
peerlink::GameWorkMailbox work;

#if defined(__aarch64__)
struct TimingProfile {
    uintptr_t rate_call, console_manager, game_tick_call, game_tick, frame_counter;
};
constexpr TimingProfile kTiming1111{0x602a328, 0x4291e8c, 0x2883ac8, 0x5d02d3c, 0x9fa9f38};
constexpr TimingProfile kTiming1120{0x617cd44, 0x43e7edc, 0x28ce7a8, 0x5e55758, 0xa264c78};
const TimingProfile *timing = nullptr;
uintptr_t engine_base = 0;

struct PacingBudget {
    uint64_t selection = 0;
    uint64_t frame = 0;
    int64_t nanoseconds = 0;
};
thread_local PacingBudget budget;

uint64_t engine_frame() {
    return *reinterpret_cast<const uint64_t *>(engine_base + timing->frame_counter);
}

int64_t monotonic_ns() {
    timespec now;
    if (clock_gettime(CLOCK_MONOTONIC, &now) != 0) return 0;
    return static_cast<int64_t>(now.tv_sec) * 1'000'000'000 + now.tv_nsec;
}

extern "C" __attribute__((used, noinline, visibility("hidden")))
uintptr_t peerlink_observe_pacing_budget(float frames_per_second) {
    const auto token = work.selection();
    if (peerlink::GameWorkMailbox::thread_id(token) != 0) {
        const int saved_errno = errno;
        if (peerlink::GameWorkMailbox::thread_id(token) == static_cast<uint32_t>(gettid())) {
            // A positive engine-selected rate is required. Some custom
            // timesteps bypass this entire pacing calculation.
            const int64_t period = frames_per_second >= 1.0f && frames_per_second <= 1000.0f
                ? static_cast<int64_t>(1'000'000'000.0 / frames_per_second) : 0;
            budget = {token, engine_frame(), period};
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

using GameTick = void (*)(uintptr_t, float, uint32_t);

extern "C" __attribute__((used, noinline, visibility("hidden")))
void peerlink_observe_game_tick(uintptr_t engine, uint32_t idle, GameTick tick, float delta) {
    const auto token = work.selection();
    if (peerlink::GameWorkMailbox::thread_id(token) == 0 ||
        reinterpret_cast<uintptr_t>(tick) != engine_base + timing->game_tick || idle ||
        budget.selection != token || budget.frame != engine_frame() || !budget.nanoseconds) {
        tick(engine, delta, idle);
        return;
    }
    const auto target = budget.nanoseconds;
    budget = {};
    const int before_errno = errno;
    const auto start = monotonic_ns();
    errno = before_errno;
    tick(engine, delta, idle);
    const int after_errno = errno;
    const auto end = monotonic_ns();
    if (start > 0 && end > start) work.publish(token, {start, end - start, target});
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

bool install_timing(uintptr_t base, const TimingProfile &profile, peerlink::CodePatchFailure &failure) {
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
            return peerlink::replace_executable_bytes(tick, &tick_branch, sizeof(tick_branch), &failure);
        }
    }
    munmap(page, page_size);
    return false;
}
#endif
} // namespace

extern "C" JNIEXPORT jboolean JNICALL Java_com_peerlink_app_bot_EngineRuntime_nativeInstallGameplayTiming(
        JNIEnv *, jobject, jlong base) {
#if defined(__aarch64__)
    static bool attempted = false, installed = false;
    if (!attempted) {
        attempted = true;
        const int version = peerlink_engine_version();
        const auto *profile = version == PEERLINK_ENGINE_1111 ? &kTiming1111 :
            version == PEERLINK_ENGINE_1120 ? &kTiming1120 : nullptr;
        peerlink::CodePatchFailure failure{profile ? "instruction_check" : "engine_version", 0, 0};
        if (profile) installed = install_timing(static_cast<uintptr_t>(base), *profile, failure);
        peerlink_journal("BOT_CPU_HINT_TIMING available=%u operation=%s errno=%d",
            unsigned(installed), failure.operation, failure.error);
    }
    return installed;
#else
    (void)base;
    return JNI_FALSE;
#endif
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
