#pragma once
#include <array>
#include <cmath>
#include <cstdint>
#include <cstddef>
#include <cstring>

struct CriAtomExVoiceInfoDetailTag;

// Media belonging to the bot process only. No decoder hooks, frame number
// changes, player ownership, raw player storage, or audio timer control.
namespace peerlink::media {
using Id = uint32_t;
using Flag = int32_t;
using EachPlayer = void (*)(void*, void*);
using EachVoice = void (*)(void*, const CriAtomExVoiceInfoDetailTag*);
constexpr Id none = UINT32_MAX;
constexpr uint32_t volumeParam = 0, modeParam = 32;
constexpr uint32_t ordinary = 0, virtualVoice = 2;
constexpr int playing = 2, removed = 3;

struct Audio {
    Flag (*ready)(){};
    void (*enumerate)(EachPlayer, void*){};
    Id (*last)(void*){};
    int32_t (*status)(Id){};
    int64_t (*elapsed)(Id){};
    void* (*voice)(Id){};
    Flag (*readVolume)(Id, uint32_t, float*){};
    Flag (*readMode)(Id, uint32_t, uint32_t*){};
    void (*setVolume)(Id, float){};
    void (*setMode)(Id, uint32_t){};
    void (*active)(EachVoice, void*){};
    bool available() const {
        return ready && (active || (enumerate && last)) && status && elapsed && voice &&
            readVolume && readMode && setVolume && setMode && ready() == 1;
    }
};
struct Video {
    Flag (*ready)(){};
    Flag (*skipEnabled)(){};
    float (*threshold)(){};
    void (*setThreshold)(float){};
    bool available() const { return ready && skipEnabled && threshold && setThreshold && ready() == 1; }
};

struct Snapshot {
    int audioAvailable{}, videoAvailable{}, voiceRequests{}, withoutVoice{}, earlierSkip{}, failed{};
    int alreadySilent{}, stillMixing{}, candidates{}, capped{};
    // These are playback counts, not physical voice counts. Keep bit 31
    // clear for failures. Each reported group is bounded by its array.
    int pack() const {
        return earlierSkip | (audioAvailable << 1) | (videoAvailable << 2) |
            (alreadySilent << 3) | (voiceRequests << 8) | (withoutVoice << 16) |
            (stillMixing << 20) | (candidates << 24) | (capped << 30);
    }
};

class Trim {
    struct Saved {
        Id id = none;
        float volume{};
        int64_t at{};
        bool modeChanged{}, volumeChanged{};
        int checks{};
    };
    std::array<Saved,8> voices{};
    // The engine can play several overlapping sounds on one player. Prefer
    // the active voice list. A single playback can itself own several voices.
    struct List {
        const Audio* api;
        std::array<Id,32> ids{};
        size_t size{};
        bool capped{};
        void add(Id id) {
            if (id == none || capped) return;
            for (size_t i = 0; i < size; ++i) if (ids[i] == id) return;
            if (size == ids.size()) { capped = true; return; }
            ids[size++] = id;
        }
    };
    static void collectVoice(void* user, const CriAtomExVoiceInfoDetailTag* info) {
        // CRI ADX documents playback_id (CriUint32) as the first member:
        // https://game.criware.jp/manual/native/adx2_en/latest/structCriAtomExVoiceInfoDetailTag.html
        // The callback may run under the mixer lock. Copy only this scalar.
        // Never retain the borrowed struct, allocate or call back into CRI.
        if (!info) return;
        Id id;
        std::memcpy(&id, info, sizeof(id));
        static_cast<List*>(user)->add(id);
    }
    static void collectLast(void* user, void* player) {
        auto& list = *static_cast<List*>(user);
        if (player && !list.capped) list.add(list.api->last(player));
    }
    int candidates = 0;
    bool capped = false;
    bool ownsVideo = false;
    bool triedVideo = false;
    bool stopAudio = false;
    int searches = 0;
    // Do not keep muting a playback which retained a real mixer voice.
    // Bound discovery even when the scene keeps replacing the sounds.
    std::array<Id,8> declined{};
    size_t declineCount = 0;
    static constexpr float normalFrames = 5.f, headlessFrames = 1.f;
    static bool read(const Audio& a, Id id, float& volume, uint32_t& mode) {
        return a.readVolume(id,volumeParam,&volume) == 1 && std::isfinite(volume) &&
               a.readMode(id,modeParam,&mode) == 1;
    }
    static bool undo(const Audio& a, Saved& s) {
        if (s.id == none) return true;
        if (!a.available()) return false;
        if (a.status(s.id) == removed) { s = {}; return true; }
        float volume{};
        uint32_t mode{};
        if (!read(a,s.id,volume,mode)) return false;
        // Only undo a value still equal to the one PeerLink applied.
        if (s.volumeChanged && volume == 0.f) a.setVolume(s.id,s.volume);
        if (s.modeChanged && mode == virtualVoice) a.setMode(s.id,ordinary);
        if (a.status(s.id) != removed) {
            if (!read(a,s.id,volume,mode) || (s.volumeChanged && volume == 0.f) ||
                (s.modeChanged && mode == virtualVoice)) return false;
        }
        s = {};
        return true;
    }
    void discover(const Audio& a) {
        List list{&a};
        if (a.active) a.active(collectVoice, &list);
        else a.enumerate(collectLast, &list);
        candidates = static_cast<int>(list.size);
        capped = list.capped;
        // Recheck playback state outside enumeration. A sound can end before
        // enumeration returns. Ignore short, inactive or unrecognised cues.
        for (size_t i=0; i<list.size; ++i) {
            Id id = list.ids[i];
            Saved* free = nullptr;
            bool tracked = false;
            for (auto& s : voices) {
                if (s.id == id) tracked = true;
                if (s.id == none) free = &s;
            }
            for (size_t j = 0; j < declineCount; ++j) {
                if (declined[j] == id) tracked = true;
            }
            if (tracked) continue;
            if (!free) break;
            if (a.status(id) != playing) continue;
            const auto at = a.elapsed(id);
            float volume{};
            uint32_t mode{};
            // Ignore short effects, empty voices, unknown settings and any
            // playback already using its own silence/stop/retrigger policy.
            if (at < 1000 || !a.voice(id) || !read(a,id,volume,mode) ||
                mode != ordinary || volume < 0 || volume > 1) continue;
            *free = {id,volume,at,true,false,0};
            a.setMode(id,virtualVoice);
            uint32_t value{};
            if (a.readMode(id,modeParam,&value) == 1 && value == virtualVoice) {
                // A zero gain can still consume a voice in normal mode. For
                // those sounds change only the mode, never the original gain.
                if (free->volume > 0.f) {
                    free->volumeChanged = true;
                    a.setVolume(id,0.f);
                }
                if (read(a,id,volume,mode) && volume == 0 && mode == virtualVoice) continue;
            }
            // A partial change is never accepted.
            stopAudio = true;
            break;
        }
    }
public:
    bool release(const Audio& a, const Video& v) {
        bool ok = true;
        for (auto& s : voices) if (!undo(a,s)) ok = false;
        if (ownsVideo && v.available()) {
            if (v.threshold() == headlessFrames) v.setThreshold(normalFrames);
            ownsVideo = v.threshold() == headlessFrames;
        }
        stopAudio = false;
        searches = 0;
        declineCount = 0;
        candidates = 0;
        capped = false;
        triedVideo = false;
        return ok && !ownsVideo;
    }
    Snapshot sample(const Audio& a, const Video& v) {
        Snapshot r{};
        r.videoAvailable = v.available();
        r.audioAvailable = a.available();
        if (!triedVideo) {
            triedVideo = true;
            // Never enable auto-skip on a player configured for manual skip.
            // Only shorten the existing five-frame late-video allowance.
            if (r.videoAvailable && v.skipEnabled() == 1 && v.threshold() == normalFrames) {
                v.setThreshold(headlessFrames);
                ownsVideo = v.threshold() == headlessFrames;
            }
        }
        if (ownsVideo) {
            if (!r.videoAvailable) r.failed = 1;
            else if (v.threshold() != headlessFrames) ownsVideo = false;
            else if (v.skipEnabled()!=1) r.failed = 1;
            else r.earlierSkip = 1;
        }
        for (auto& s : voices) {
            if (s.id == none) continue;
            if (!r.audioAvailable) { r.failed = 1; break; }
            if (a.status(s.id) == removed) { s = {}; continue; }
            float volume{};
            uint32_t mode{};
            const auto now = a.elapsed(s.id);
            // A stalled clock, lost parameter or scene change still aborts
            // all audio changes. A healthy but ineffective voice is local.
            if (now <= s.at || !read(a,s.id,volume,mode) || mode != virtualVoice ||
                volume != 0.f || a.status(s.id)!=playing) {
                stopAudio = true;
                break;
            }
            s.at = now;
            if (!a.voice(s.id)) { ++r.withoutVoice; s.checks=0; }
            else if (++s.checks >= 2) {
                if (declineCount < declined.size()) declined[declineCount++] = s.id;
                if (!undo(a,s)) { r.failed = 1; break; }
            }
        }
        if (r.audioAvailable && !stopAudio && !r.failed && declineCount < declined.size() &&
            searches++ % 4 == 0) {
            for (const auto& s : voices) {
                if (s.id == none) { discover(a); break; }
            }
        }
        if (stopAudio) {
            for (auto& s : voices) if (!undo(a,s)) r.failed = 1;
            r.withoutVoice = 0;
        }
        r.candidates = candidates;
        r.capped = capped;
        r.stillMixing = static_cast<int>(declineCount);
        for (const auto& s : voices) {
            if (s.id == none) continue;
            ++r.voiceRequests;
            if (s.volume == 0.f) ++r.alreadySilent;
        }
        return r;
    }
};
} // namespace peerlink::media
