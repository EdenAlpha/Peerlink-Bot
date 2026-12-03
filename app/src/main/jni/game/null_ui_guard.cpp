// Pinned eFootball client with the original NullDrv backend.
// Install before NativeActivity startup. This does not modify game flow,
// native packet handling, simulation state, or input handling.
#include <android/log.h>
#include <atomic>
#include <cerrno>
#include <cstddef>
#include <cstdio>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <unistd.h>
#include "executable_patch.h"
#include "engine_version.h"
#include "fallback_cut_clock.h"
namespace {
using Address = uintptr_t;
using Init = void (*)(Address);
struct RhiProfile {
    Address factory_call, platform_factory, null_factory, null_init, null_vtable;
    Address rhi_instance, client_initialized, client_override;
    Address platform_slot, feature_slot, mapping_slot, null_flag_slot;
    Address factory_allocate, factory_construct, texture_size, hud_wait;
    Address visual_call, visual_resource, mesh_wait, texture_bind;
    Address manager_body_first, manager_body_second, name_to_string;
    uint32_t body_offset;
};
constexpr RhiProfile kRhi1111{
    0x496aa4c, 0x4967a84, 0x4965a40, 0x4965e78, 0x93b6e98,
    0xa0111f8, 0x9a95a70, 0x9a95a68,
    0x99e4e30, 0x99e50e0, 0x99e50e8, 0x99e4e50,
    0x8c1bbd0, 0x4965da0, 0x5431af8, 0x2fc27f4,
    0x39cebfc, 0x39cf3a0, 0x39d06f4, 0x5f46d78,
    0x39d2520, 0x39d1f34, 0x4415ac8, 0x1900,
};
constexpr RhiProfile kRhi1120{
    0x4abd3ac, 0x4aba3e4, 0x4ab83a0, 0x4ab87d8, 0x964db78,
    0xa2cbf38, 0x9d22930, 0x9d22928,
    0x9c82908, 0x9c82bb8, 0x9c82bc0, 0x9c82928,
    0x8e56750, 0x4ab8700, 0x5584458, 0x300d8b8,
    0x3aca6e0, 0x3acae84, 0x3acc1d8, 0x6099794,
    0x3ace004, 0x3acda18, 0x456bc08, 0x1910,
};
// This is a different global from GUsingNullRHI. The original NullDrv
// initializer sets it, and render resources require it to remain set.
constexpr Address kRhiInitializedSlot1120 = 0x9c82c18;
constexpr Address kAndroidWindowUnlock1120 = 0x28beb30;
constexpr Address kAndroidWindowReady1120 = 0x9d127fc;
constexpr Address kAndroidGameThreadId1120 = 0xa264c90;
const RhiProfile *profile = nullptr;
Address engine = 0;
Init original_init = nullptr;
std::atomic<bool> applied{false};
std::atomic<bool> failed{false};
std::atomic<bool> installed{false};
bool skip_missing_mesh_wait = false;
std::mutex error_lock;
std::string last_error = "none";
void record_error(const std::string &detail) {
    { std::lock_guard<std::mutex> lock(error_lock); last_error = detail; }
    __android_log_print(ANDROID_LOG_ERROR, "PeerlinkEngineHost", "HEADLESS_SETUP %s", detail.c_str());
}
Address pointer(Address offset) { return *reinterpret_cast<Address *>(engine + offset); }
bool protect(Address address, int flags) {
    long size = sysconf(_SC_PAGESIZE);
    if (size < 4096 || size > 65536 || (size & (size - 1))) return false;
    return mprotect(reinterpret_cast<void *>(address & ~(static_cast<Address>(size) - 1)),
                    static_cast<size_t>(size), flags) == 0;
}
bool set_slot(Address value) {
    auto *slot = reinterpret_cast<Address *>(engine + profile->null_vtable + 16);
    Address previous = __atomic_load_n(slot, __ATOMIC_ACQUIRE);
    if (!protect(reinterpret_cast<Address>(slot), PROT_READ | PROT_WRITE)) {
        record_error("operation=initializer_write errno=" + std::to_string(errno));
        return false;
    }
    __atomic_store_n(slot, value, __ATOMIC_RELEASE);
    if (protect(reinterpret_cast<Address>(slot), PROT_READ)) return true;
    const int error = errno;
    __atomic_store_n(slot, previous, __ATOMIC_RELEASE);
    protect(reinterpret_cast<Address>(slot), PROT_READ);
    record_error("operation=initializer_restore errno=" + std::to_string(error));
    return false;
}
bool set_code(Address offset, const uint32_t *words, size_t length) {
    peerlink::CodePatchFailure failure;
    if (peerlink::replace_executable_bytes(engine + offset, words, length, &failure)) return true;
    char detail[256];
    snprintf(detail, sizeof(detail), "operation=%s offset=0x%lx errno=%d pageSize=%zu memory=anonymous_rx",
             failure.operation, static_cast<unsigned long>(offset), failure.error, failure.page_size);
    record_error(detail);
    return false;
}
constexpr uint32_t branch(Address from, Address to, bool link = false) {
    const auto delta = static_cast<intptr_t>(to) - static_cast<intptr_t>(from);
    return (link ? 0x94000000 : 0x14000000) | (static_cast<uint32_t>(delta / 4) & 0x03ffffff);
}

uint32_t checked_branch(Address from, Address to) {
    constexpr intptr_t range = 1 << 27;
    const auto delta = static_cast<intptr_t>(to) - static_cast<intptr_t>(from);
    if ((delta % 4) || delta < -range || delta >= range) return 0;
    return branch(from, to);
}

// The Android renderer factory normally releases the window lock before it
// returns. Our NullDrv factory replaces that call, so use the game's original
// release on the same GameThread once the headless patches are installed.
bool verify_updated_window_release() {
    constexpr uint32_t original[] = {
        0x9003a2a8, 0x9003a2a0, 0x911f5000,
        0x52800029, 0x391ff109, 0x15965f0b,
    };
    if (std::memcmp(reinterpret_cast<const void *>(engine + kAndroidWindowUnlock1120),
                    original, sizeof(original))) {
        record_error("operation=window_release_verify result=unexpected_instructions");
        return false;
    }
    const auto game_thread = *reinterpret_cast<const uint32_t *>(engine + kAndroidGameThreadId1120);
    const long caller = syscall(SYS_gettid);
    const auto ready = *reinterpret_cast<const uint8_t *>(engine + kAndroidWindowReady1120);
    if (!game_thread || caller <= 0 || static_cast<unsigned long>(caller) != game_thread || ready != 0) {
        record_error("operation=window_release_verify result=unexpected_thread_or_state");
        return false;
    }
    return true;
}

bool release_updated_android_window() {
    // The verified six-instruction helper tail-calls pthread_mutex_unlock,
    // whose AArch64 return register carries the unlock result.
    using Unlock = int (*)();
    const int result = reinterpret_cast<Unlock>(engine + kAndroidWindowUnlock1120)();
    if (result != 0 || *reinterpret_cast<const uint8_t *>(engine + kAndroidWindowReady1120) != 1) {
        record_error("operation=window_release result=failed code=" + std::to_string(result));
        return false;
    }
    __android_log_print(ANDROID_LOG_INFO, "PeerlinkEngineHost", "ANDROID_WINDOW_RELEASED version=11.2.0");
    return true;
}

// On 11.2.0 a deferred render-target update can arrive when either of the
// two render textures is absent. The native function has already unlinked
// the pending update by this point. Follow its own bookkeeping cleanup in
// that case; otherwise execute the displaced ADRP and continue unchanged.
bool install_updated_mip_guard() {
    constexpr Address site_offset = 0x614d3c4;
    constexpr Address cleanup_offset = 0x614d53c;
    constexpr Address page_offset = 0x9c87000;
    constexpr uint32_t expected[] = {
        0x91018260, 0xf9002be8, 0x97fffb22, // unlink deferred update
        0xd001d9c8, 0x9101a3e0, 0x9100e3e2, 0xaa1403e1, 0xf947a108, 0xf9400103,
    };
    constexpr uint32_t cleanup[] = {0x394163e8, 0x35000248};
    if (std::memcmp(reinterpret_cast<const void *>(engine + site_offset - 12), expected, sizeof(expected)) ||
        std::memcmp(reinterpret_cast<const void *>(engine + cleanup_offset), cleanup, sizeof(cleanup))) {
        record_error("operation=mip_guard_verify result=unexpected_instructions");
        return false;
    }
    const long size = sysconf(_SC_PAGESIZE);
    if (size < 4096 || size > 65536 || (size & (size - 1))) {
        record_error("operation=mip_guard_page_size result=invalid");
        return false;
    }
    constexpr Address range = 1U << 27;
    const Address site = engine + site_offset;
    const Address margin = static_cast<Address>(size);
    if (site <= range || site > UINTPTR_MAX - range) {
        record_error("operation=mip_guard_range result=invalid");
        return false;
    }
    void *page = peerlink::reserve_writable_page(site - range + margin, site + range - margin,
                                                static_cast<size_t>(size));
    if (page == MAP_FAILED) {
        record_error("operation=mip_guard_mapping errno=" + std::to_string(errno));
        return false;
    }
    const Address entry = reinterpret_cast<Address>(page);
    struct Code {
        uint32_t words[8];
        Address original_page;
    };
    static_assert(offsetof(Code, original_page) == 32);
    const uint32_t enter = checked_branch(site, entry);
    const Code code{{
        0xf9402e68, // ldr x8, [x19, #0x58]
        0xb4000088, // cbz x8, missing
        0xf9400a68, // ldr x8, [x19, #0x10]
        0xb4000048, // cbz x8, missing
        0x14000002, // b present
        checked_branch(entry + 20, engine + cleanup_offset),
        0x58000048, // present: ldr x8, [pc, #8]
        checked_branch(entry + 28, site + 4),
    }, engine + page_offset};
    if (!enter || !code.words[5] || !code.words[7]) {
        munmap(page, static_cast<size_t>(size));
        record_error("operation=mip_guard_branch result=out_of_range");
        return false;
    }
    std::memcpy(page, &code, sizeof(code));
    if (mprotect(page, static_cast<size_t>(size), PROT_READ | PROT_EXEC)) {
        const int error = errno;
        munmap(page, static_cast<size_t>(size));
        record_error("operation=mip_guard_execute errno=" + std::to_string(error));
        return false;
    }
    __builtin___clear_cache(static_cast<char *>(page), static_cast<char *>(page) + sizeof(code));
    if (!set_code(site_offset, &enter, sizeof(enter))) {
        munmap(page, static_cast<size_t>(size));
        return false;
    }
    __android_log_print(ANDROID_LOG_INFO, "PeerlinkEngineHost", "MIP_GUARD installed=1 version=11.2.0");
    return true;
}

// Reuse the already-returned factory for the three small rendering guards.
// Check every original instruction before changing any of these sites.
bool install_graphics_guards() {
    struct Patch {
        Address offset;
        size_t words;
        uint32_t before[14];
        uint32_t after[14];
        bool sparse_only = false;
        bool updated_only = false;
    };
    const auto &rhi = *profile;
    const Address factory = rhi.null_factory;
    const uint32_t visual_load = 0xf9400008 | (rhi.body_offset / 8 << 10);
    const uint32_t manager_load = 0xf9400268 | (rhi.body_offset / 8 << 10);
    const Patch patches[] = {
        // Skip texture dimension queries only when the optional texture is absent.
        {factory, 4,
         {0xa9be7bfd, 0xf9000bf3, 0x910003fd, 0x52802c00},
         {0xb5000054, branch(factory + 4, rhi.texture_size + 0x2c),
          0xf9400288, branch(factory + 12, rhi.texture_size + 4)}},
        {rhi.texture_size, 1, {0xf9400288}, {branch(rhi.texture_size, factory)}},
        // A graphics-free host has no HUD widgets to finish loading.
        {rhi.hud_wait, 1, {0x36000200}, {0xd503201f}},
        // Forward material setup when the body mesh exists.
        {factory + 16, 4,
         {branch(factory + 16, rhi.factory_allocate, true), 0xaa0003f3,
          branch(factory + 24, rhi.factory_construct, true), 0xaa1303e0},
         {visual_load, 0xb4000048, branch(factory + 24, rhi.visual_resource), 0xd65f03c0}},
        {rhi.visual_call, 1, {branch(rhi.visual_call, rhi.visual_resource, true)},
         {branch(rhi.visual_call, factory + 16, true)}},
        // Sparse packs leave the optional SkeletalMesh callback without a resource.
        {rhi.mesh_wait, 1, {0x34000069}, {0x14000003}, true},
        // Return before creating a stack frame only when the texture is absent.
        {factory + 32, 3, {0xf9400bf3, 0xa8c27bfd, 0xd65f03c0},
         {0xb4ffffe2, 0xd10243ff, branch(factory + 40, rhi.texture_bind + 4)}},
        {rhi.texture_bind, 1, {0xd10243ff}, {branch(rhi.texture_bind, factory + 32)}},
        // Manager outfit readers continue to the original actor update and cleanup
        // when their optional body mesh is missing.
        {rhi.manager_body_first, 6,
         {manager_load, 0x9100a3e0, 0x910283e1, 0xf9400d08, 0xf90017e8,
          branch(rhi.manager_body_first + 20, rhi.name_to_string, true)},
         {manager_load & ~31U, 0xb4000720, 0xf8418c08, 0x910283e1, 0xf90017e8,
          branch(rhi.manager_body_first + 20, rhi.name_to_string, true)}, true},
        {rhi.manager_body_second, 6,
         {manager_load, 0x910283e0, 0x9100a3e1, 0xf9400d08, 0xf90053e8,
          branch(rhi.manager_body_second + 20, rhi.name_to_string, true)},
         {manager_load & ~31U, 0xb4000720, 0xf8418c08, 0x9100a3e1, 0xf90053e8,
          branch(rhi.manager_body_second + 20, rhi.name_to_string, true)}, true},
        // In 11.2.0 a sparse installation can queue a texture upload before
        // its optional graphics resource exists. Release the queued data by
        // following the function's own cleanup path when the texture is null.
        // The single page replacement keeps the non-null path's arguments and
        // the original lock, upload and unlock calls unchanged.
        {0x557aea0, 14,
         {0x90023857, 0x9002384a, 0x910013e5, 0x2a1f03e3, 0x52800024, 0x2a1f03e6,
          0xf9436af7, 0x52800027, 0xf9400402, 0xf94002e8, 0xf9400109, 0xaa0803e0,
          0xf9429529, 0xf943614a},
         {0x90023857, 0xf94362ea, 0x910013e5, 0x2a1f03e3, 0x52800024, 0x2a1f03e6,
          0xf9436af7, 0xf9400402, 0xb4000322, 0xf94002e8, 0xf9400109, 0xaa0803e0,
          0xf9429529, 0x52800027}, true, true},
    };
    const size_t patch_count = sizeof(patches) / sizeof(patches[0]);
    const bool updated = peerlink_engine_version() == PEERLINK_ENGINE_1120;
    constexpr uint32_t resume_actor[] = {0xf9400268, 0xaa1303e0};
    if (*reinterpret_cast<const uint32_t *>(engine + rhi.visual_resource + 0x3c) != visual_load ||
        (skip_missing_mesh_wait &&
         (memcmp(reinterpret_cast<const void *>(engine + rhi.manager_body_first + 0xe8), resume_actor, sizeof(resume_actor)) ||
          memcmp(reinterpret_cast<const void *>(engine + rhi.manager_body_second + 0xe8), resume_actor, sizeof(resume_actor))))) {
        record_error("operation=graphics_guard_verify result=unexpected_instructions");
        return false;
    }
    for (size_t i = 0; i < patch_count; ++i) {
        const auto &patch = patches[i];
        if ((patch.sparse_only && !skip_missing_mesh_wait) || (patch.updated_only && !updated)) continue;
        if (memcmp(reinterpret_cast<const void *>(engine + patch.offset), patch.before, patch.words * sizeof(uint32_t))) {
            record_error("operation=graphics_guard_verify result=unexpected_instructions offset=" +
                         std::to_string(patch.offset));
            return false;
        }
    }
    for (size_t i = 0; i < patch_count; ++i) {
        const auto &patch = patches[i];
        if ((patch.sparse_only && !skip_missing_mesh_wait) || (patch.updated_only && !updated)) continue;
        if (set_code(patch.offset, patch.after, patch.words * sizeof(uint32_t))) continue;
        while (i) {
            const auto &previous = patches[--i];
            if ((previous.sparse_only && !skip_missing_mesh_wait) || (previous.updated_only && !updated)) continue;
            set_code(previous.offset, previous.before, previous.words * sizeof(uint32_t));
        }
        return false;
    }
    if (updated && skip_missing_mesh_wait && !install_updated_mip_guard()) {
        for (size_t i = patch_count; i > 0;) {
            const auto &previous = patches[--i];
            if ((previous.sparse_only && !skip_missing_mesh_wait) || (previous.updated_only && !updated)) continue;
            set_code(previous.offset, previous.before, previous.words * sizeof(uint32_t));
        }
        return false;
    }
    return true;
}
void initialize_null_for_android(Address instance) {
    Init call = original_init;
    if (!call) return;
    bool selected = instance && pointer(profile->rhi_instance) == instance &&
        *reinterpret_cast<Address *>(instance) == engine + profile->null_vtable;
    bool normal_client = (*reinterpret_cast<uint8_t *>(engine + profile->client_initialized) & 1) &&
        *reinterpret_cast<uint8_t *>(engine + profile->client_override) == 0;
    Address platform = pointer(profile->platform_slot);
    Address feature = pointer(profile->feature_slot);
    Address mapping = pointer(profile->mapping_slot);
    Address null_flag = pointer(profile->null_flag_slot);
    const bool updated = peerlink_engine_version() == PEERLINK_ENGINE_1120;
    Address initialized = updated ? pointer(kRhiInitializedSlot1120) : 0;
    bool globals_ready = platform && feature && mapping && null_flag && (!updated || initialized);
    bool restored = set_slot(reinterpret_cast<Address>(call));
    if (!selected || !normal_client || !globals_ready || !restored) {
        record_error("operation=initializer_verify selected=" + std::to_string(selected) +
                     " client=" + std::to_string(normal_client) + " globals=" +
                     std::to_string(globals_ready) + " restored=" + std::to_string(restored));
        __android_log_print(ANDROID_LOG_ERROR, "PeerlinkEngineHost",
            "NULL_CLIENT_PROFILE rejected selected=%d client=%d globals=%d restored=%d",
            selected, normal_client, globals_ready, restored);
        call(instance);
        failed.store(true, std::memory_order_release);
        return;
    }
    // Values read from the working, original Android ES3.1 renderer.
    // NullDrv's constructor otherwise selects its desktop shader defaults.
    *reinterpret_cast<uint32_t *>(platform) = 24; // SP_OPENGL_ES3_1_ANDROID
    *reinterpret_cast<uint32_t *>(feature) = 1;  // ERHIFeatureLevel::ES3_1
    uint32_t *table = reinterpret_cast<uint32_t *>(mapping);
    table[0] = 49; table[1] = 24; table[2] = 49; table[3] = 49;
    call(instance); // The original NullDrv initializer fills its shader mapping.
    bool profile_matches = *reinterpret_cast<uint32_t *>(platform) == 24 &&
        *reinterpret_cast<uint32_t *>(feature) == 1 && table[1] == 24 &&
        (!updated || *reinterpret_cast<uint8_t *>(initialized) == 1);
    const bool window_ready = profile_matches && (!updated || verify_updated_window_release());
    if (window_ready && install_graphics_guards()) {
        // Keep normal client/UI logic enabled. Actual rendering still uses
        // the verified original NullDrv vtable.
        *reinterpret_cast<uint8_t *>(null_flag) = 0;
        if (skip_missing_mesh_wait) peerlink::install_fallback_cut_clock(engine);
        if (updated && !release_updated_android_window()) {
            *reinterpret_cast<uint8_t *>(null_flag) = 1;
            failed.store(true, std::memory_order_release);
            return;
        }
        applied.store(true, std::memory_order_release);
    } else {
        if (!profile_matches) record_error("operation=android_profile_verify result=mismatch");
        *reinterpret_cast<uint8_t *>(null_flag) = 1;
        failed.store(true, std::memory_order_release);
    }
    __android_log_print(applied.load() ? ANDROID_LOG_INFO : ANDROID_LOG_ERROR,
        "PeerlinkEngineHost", "NULL_CLIENT_PROFILE originalInit=1 featureLevel=1 shaderPlatform=24 applied=%d meshWaitBypass=%d missingTextureGuard=%d",
        applied.load(), applied.load() && skip_missing_mesh_wait, applied.load());
}
}
extern "C" bool peerlink_install_null_client_rhi(uintptr_t base, bool missing_match_resources) {
    if (!base) { record_error("operation=engine_base result=missing"); return false; }
    if (engine) return engine == base && skip_missing_mesh_wait == missing_match_resources && installed.load(std::memory_order_acquire);
    const int version = peerlink_engine_version();
    const auto *selected = version == PEERLINK_ENGINE_1111 ? &kRhi1111 :
        version == PEERLINK_ENGINE_1120 ? &kRhi1120 : nullptr;
    if (!selected) {
        record_error("operation=engine_version result=unsupported");
        return false;
    }
    const auto *factory = reinterpret_cast<const uint32_t *>(base + selected->factory_call);
    const auto *slot = reinterpret_cast<const Address *>(base + selected->null_vtable + 16);
    const uint32_t platform_call = branch(selected->factory_call, selected->platform_factory, true);
    if (*factory != platform_call || *slot != base + selected->null_init) {
        char detail[256];
        snprintf(detail, sizeof(detail), "operation=startup_verify factory=0x%x expectedFactory=0x%x initializerMatches=%d",
                 *factory, platform_call, *slot == base + selected->null_init);
        record_error(detail);
        return false;
    }
    engine = base;
    profile = selected;
    skip_missing_mesh_wait = missing_match_resources;
    original_init = reinterpret_cast<Init>(base + profile->null_init);
    if (!set_slot(reinterpret_cast<Address>(&initialize_null_for_android))) {
        engine = 0; original_init = nullptr; skip_missing_mesh_wait = false; return false;
    }
    const uint32_t null_call = branch(profile->factory_call, profile->null_factory, true);
    if (set_code(profile->factory_call, &null_call, sizeof(null_call))) {
        installed.store(true, std::memory_order_release);
        __android_log_print(ANDROID_LOG_INFO, "PeerlinkEngineHost", "HEADLESS_SETUP installed=1 memory=anonymous_rx pageSize=%ld", sysconf(_SC_PAGESIZE));
        return true;
    }
    set_slot(reinterpret_cast<Address>(original_init));
    engine = 0; original_init = nullptr; skip_missing_mesh_wait = false;
    return false;
}
extern "C" bool peerlink_null_client_rhi_ready(uintptr_t base) {
    if (base != engine || !applied.load(std::memory_order_acquire)) return false;
    Address instance = pointer(profile->rhi_instance);
    Address null_flag = pointer(profile->null_flag_slot);
    Address feature = pointer(profile->feature_slot);
    Address platform = pointer(profile->platform_slot);
    if (!null_flag || !feature || !platform) return false;
    if (peerlink_engine_version() == PEERLINK_ENGINE_1120) {
        Address initialized = pointer(kRhiInitializedSlot1120);
        if (!initialized || *reinterpret_cast<uint8_t *>(initialized) != 1) return false;
    }
    return instance && *reinterpret_cast<Address *>(instance) == engine + profile->null_vtable &&
        *reinterpret_cast<uint8_t *>(null_flag) == 0 &&
        *reinterpret_cast<uint32_t *>(feature) == 1 &&
        *reinterpret_cast<uint32_t *>(platform) == 24;
}
extern "C" bool peerlink_null_client_rhi_failed(uintptr_t base) {
    return base == engine && failed.load(std::memory_order_acquire);
}
extern "C" const char *peerlink_null_client_rhi_diagnostics() {
    thread_local std::string snapshot;
    std::lock_guard<std::mutex> lock(error_lock);
    snapshot = "installed=" + std::to_string(installed.load()) + " applied=" +
        std::to_string(applied.load()) + " failed=" + std::to_string(failed.load()) +
        " pageSize=" + std::to_string(sysconf(_SC_PAGESIZE)) + " memory=anonymous_rx " + last_error;
    return snapshot.c_str();
}
