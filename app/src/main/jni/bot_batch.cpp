#include "bot_batch.h"
#include "bot_workers.h"
#include "game/engine_version.h"
#include <jni.h>
#include <mutex>
#include <link.h>

extern "C" bool peerlink_null_client_rhi_ready(uintptr_t);
namespace {
using namespace peerlink::batch;
std::mutex guard;
uintptr_t base = 0;
[[maybe_unused]] uintptr_t pending = 0;
uint64_t* slot = nullptr;
Limit limit;
Pool verified;
std::array<peerlink::workers::Task, maxWorkers> tasks{};
int verifiedGame = 0;
// Accessed under guard by the single service sampler. Never include addresses or IDs.
const char* issue = "not_sampled";
bool reject(const char* why) { issue = why; return false; }

#if defined(PEERLINK_ENGINE_LAB) && defined(__aarch64__)
// Only bind the pinned client's writable, zero-initialized data. No library
// lookups by name, external process access or changes to page permissions.
int bind(struct dl_phdr_info* info, size_t, void* ctx) {
    const auto image = *static_cast<uintptr_t*>(ctx);
    if (info->dlpi_addr != image) return 0;
    bool id = false, data = false, dispatcher = false;
    constexpr unsigned char build[] = {
        0xfc,0x7a,0x6e,0x42,0x48,0x3e,0xda,0x80,0x87,0x2b,0x78,0x4c,0x69,0xf7,0xb5,0xe4
    };
    for (int i=0;i<info->dlpi_phnum;++i) {
        const auto& p = info->dlpi_phdr[i];
        if (p.p_type != PT_LOAD) continue;
        if (p.p_vaddr == 0 && p.p_filesz >= 0x318 + sizeof(build) && (p.p_flags & PF_R))
            id = !memcmp(reinterpret_cast<const void*>(image+0x318),build,sizeof(build));
        if (p.p_flags == (PF_R|PF_W) && p.p_vaddr + p.p_filesz <= limitOffset &&
            ownerOffset + 8 <= p.p_vaddr + p.p_memsz) data = true;
        if (p.p_flags == (PF_R|PF_X) && p.p_vaddr <= 0x6ab85bc &&
            p.p_vaddr + p.p_filesz >= 0x6abc704) {
            const auto* selector = reinterpret_cast<const uint32_t*>(image+0x6ab85bc);
            dispatcher = selector[0]==0xb001e9a8 && selector[1]==0x912b0108 &&
                selector[3]==0xc8dffd14 && *reinterpret_cast<const uint32_t*>(image+0x6abc6f4)==0x7100045f;
        }
    }
    if (id && data && dispatcher) {
        base = image;
        slot = reinterpret_cast<uint64_t*>(base+limitOffset);
    }
    return 1;
}
#endif

// Only the pinned owner's immutable pool links are followed after gameplay
// has started. Validate both vtables and the reverse links before reading IDs.
struct Table {
    uintptr_t ptr(uintptr_t address) const {
        return __atomic_load_n(reinterpret_cast<const uintptr_t*>(address),__ATOMIC_ACQUIRE);
    }
    uint32_t u32(uintptr_t address) const {
        return __atomic_load_n(reinterpret_cast<const uint32_t*>(address),__ATOMIC_ACQUIRE);
    }
};

bool eligible(int game, Pool& pool) {
    if (game <= 1 || peerlink_engine_version()!=PEERLINK_ENGINE_1120) return reject("engine");
#if defined(PEERLINK_ENGINE_LAB) && defined(__aarch64__)
    // Do not enumerate modules for users who leave the switch off.
    if (pending) {
        dl_iterate_phdr(bind,&pending);
        pending = 0;
    }
#endif
    if (!slot) return reject("image_check");
    if (!peerlink_null_client_rhi_ready(base)) return reject("renderer_pending");
    if (!limit.matches(slot)) return reject("foreign_limit");
    Table table;
    return inspect(table,base,game,pool,issue);
}
}
void peerlink_prepare_bot_batch(uintptr_t image) {
#if defined(PEERLINK_ENGINE_LAB) && defined(__aarch64__)
    std::lock_guard<std::mutex> lock(guard);
    if (image && !base && peerlink_engine_version()==PEERLINK_ENGINE_1120)
        pending = image;
#else
    (void)image;
#endif
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_peerlink_app_bot_LocalBatch_readFailure(JNIEnv* env,jobject) {
    std::lock_guard<std::mutex> lock(guard);
    return env->NewStringUTF(issue);
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_com_peerlink_app_bot_LocalBatch_read(JNIEnv* env,jobject,jint game) {
    std::lock_guard<std::mutex> lock(guard);
    Pool pool;
    if (!eligible(game,pool)) return nullptr;
    const bool initial = !verifiedGame;
    if (!initial && (game != verifiedGame || !verified.same(pool))) {
        issue = "pool_changed";
        return nullptr;
    }
    const auto hz = sysconf(_SC_CLK_TCK);
    if (hz <= 0 || hz > 100000) { issue = "clock"; return nullptr; }
    auto sample = tasks;
    peerlink::workers::Local os;
    int named = 0;
    int64_t ticks = 0;
    for (unsigned i = 0; i < pool.size; ++i) {
        auto& t = sample[i];
        if (!os.read(pool.ids[i], t)) { issue = "task_read"; return nullptr; }
        if ((!initial && (!tasks[i].same(t) || t.cpu < tasks[i].cpu)) ||
            t.cpu > (INT64_MAX - ticks)) {
            issue = "task_changed";
            return nullptr;
        }
        if (peerlink::workers::worker_index(t.name) >= 0) ++named;
        ticks += t.cpu;
    }
    verifiedGame = game;
    verified = pool;
    tasks = sample;
    jlong values[] = {pool.size,pool.issued,named,hz,ticks};
    auto result = env->NewLongArray(5);
    if (result) env->SetLongArrayRegion(result,0,5,values);
    return result;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_peerlink_app_bot_LocalBatch_start(JNIEnv*,jobject,jint game) {
    std::lock_guard<std::mutex> lock(guard);
    Pool pool;
    return game == verifiedGame && eligible(game,pool) && verified.same(pool) && pool.issued > 1 &&
        limit.start(slot);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_peerlink_app_bot_LocalBatch_release(JNIEnv*,jobject) {
    std::lock_guard<std::mutex> lock(guard);
    return limit.restore();
}
