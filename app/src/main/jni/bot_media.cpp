#include "bot_media.h"
#include "game/hidden_video.h"
#include <atomic>
#include "game/engine_version.h"
#include <jni.h>
#include <mutex>
#include <dlfcn.h>

namespace {
using namespace peerlink::media;
std::mutex gate;
Trim trim;
Audio audio;
Video video;
bool bound = false;
int audioBindings = 0;
int videoBindings = 0;
#if defined(PEERLINK_ENGINE_LAB)
peerlink::VideoControl movies;
std::atomic<bool> moviesBound{false};
#endif

template<typename T>
T symbol(void* library, void* image, const char* name) {
    void* ptr = dlsym(library,name);
    Dl_info info{};
    if (!ptr || !dladdr(ptr,&info) || info.dli_fbase != image) return nullptr;
    return reinterpret_cast<T>(ptr);
}
}

// The host pins this exact library for the lifetime of its own bot process.
// Do not search the entire linker namespace or open another library.
void peerlink_prepare_bot_media(void* library, void* image) {
    if (!library || !image || peerlink_engine_version()!=PEERLINK_ENGINE_1120) return;
    std::lock_guard<std::mutex> lock(gate);
    if (bound) return;
#define BIND(field, name) field = symbol<decltype(field)>(library,image,#name)
    BIND(audio.ready,criAtomEx_IsInitialized);
    BIND(audio.enumerate,criAtomExPlayer_EnumeratePlayers);
    BIND(audio.last,criAtomExPlayer_GetLastPlaybackId);
    BIND(audio.status,criAtomExPlayback_GetStatus);
    BIND(audio.elapsed,criAtomExPlayback_GetTime);
    BIND(audio.voice,criAtomExPlayback_GetAtomPlayer);
    BIND(audio.readVolume,criAtomExPlayback_GetParameterFloat32);
    BIND(audio.readMode,criAtomExPlayback_GetParameterUint32);
    BIND(audio.setVolume,criAtomExPlayback_SetVolume);
    BIND(audio.setMode,criAtomExPlayback_SetSilentMode);
    BIND(video.ready,criMana_IsInitialized);
    BIND(video.skipEnabled,criMana_GetDecodeSkipFlag);
    BIND(video.threshold,criMana_GetDecodeSkipThresholdFactor);
    BIND(video.setThreshold,criMana_SetDecodeSkipThresholdFactor);
#if defined(PEERLINK_ENGINE_LAB)
    movies.ready = video.ready;
    BIND(movies.paused,criMana_GetAllPauseFlag);
    BIND(movies.pause,criMana_SetAllPauseFlag);
    moviesBound.store(true, std::memory_order_release);
#endif
#undef BIND
    audioBindings = !!audio.ready + !!audio.enumerate + !!audio.last + !!audio.status +
        !!audio.elapsed + !!audio.voice + !!audio.readVolume + !!audio.readMode +
        !!audio.setVolume + !!audio.setMode;
    videoBindings = !!video.ready + !!video.skipEnabled + !!video.threshold + !!video.setThreshold;
    bound = true;
}

#if defined(PEERLINK_ENGINE_LAB)
const peerlink::VideoControl& peerlink_bot_video() {
    static constexpr peerlink::VideoControl unavailable{};
    return moviesBound.load(std::memory_order_acquire) ? movies : unavailable;
}
#endif

// A read-only preflight for the room. No middleware call is made here.
extern "C" JNIEXPORT jint JNICALL
Java_com_peerlink_app_bot_EngineRuntime_nativeBotMediaBindings(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(gate);
    if (!bound || peerlink_engine_version()!=PEERLINK_ENGINE_1120) return -1;
    return audioBindings | (videoBindings << 8);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_peerlink_app_bot_EngineRuntime_nativeBotMedia(JNIEnv*, jobject, jboolean active) {
    std::lock_guard<std::mutex> lock(gate);
    if (!bound || peerlink_engine_version()!=PEERLINK_ENGINE_1120) return active ? -1 : 0;
    if (!active) return trim.release(audio,video) ? 0 : -1;
    const auto s = trim.sample(audio,video);
    if (s.failed) return -2;
    return s.earlierSkip | (s.audioAvailable << 1) | (s.videoAvailable << 2) |
        (s.voiceRequests << 8) | (s.withoutVoice << 16);
}
