#include "bot_media.h"
#include <cassert>
#include <cstdio>
using namespace peerlink::media;
// Only the documented leading field is consumed. Additional fields are opaque.
struct CriAtomExVoiceInfoDetailTag { Id playback_id; uint64_t unused; };
namespace {
struct Track {
    Id id=10;
    float volume=.75f;
    uint32_t mode=ordinary;
    bool hasVoice=true;
    int status=playing;
    int64_t at=2000;
} t;
bool enabled, reject, blockMode, failedRead;
float threshold;
int calls;
void init() {
    t = {};
    enabled=true;
    reject=blockMode=failedRead=false;
    threshold=5;
    calls=0;
}
Flag yes() {return 1;}
Audio a{
    yes,
    [](EachPlayer cb, void* ctx) { cb(ctx,&t); cb(ctx,&t); cb(ctx,nullptr); },
    [](void* p){ return static_cast<Track*>(p)->id; },
    [](Id id){ return t.id==id ? t.status : removed; },
    [](Id id){ assert(id==t.id);return t.at; },
    [](Id id)->void* {assert(id==t.id);return t.hasVoice ? &t : nullptr;},
    [](Id id,uint32_t key,float* p){assert(id==t.id && key==0); *p=t.volume;return failedRead ? 0:1;},
    [](Id id,uint32_t key,uint32_t* p){assert(id==t.id && key==32);*p=t.mode;return failedRead ? 0:1;},
    [](Id id,float value){assert(id==t.id);++calls;if (!reject) t.volume=value;},
    [](Id id,uint32_t value){assert(id==t.id);++calls;if (!blockMode) t.mode=value;}
};
Video v{ yes, []()->Flag{return enabled;}, [](){return threshold;}, [](float value){threshold=value;} };
}
int main(){
    init();
    {
        Trim p;
        auto r=p.sample(a,v);
        assert(r.voiceRequests==1 && r.withoutVoice==0 && r.earlierSkip && !r.failed);
        assert(t.volume==0 && t.mode==2 && threshold==1 && calls==2);
        t.hasVoice=false;t.at+=1000;
        r=p.sample(a,v);
        assert(r.voiceRequests==1 && r.withoutVoice==1);
        assert(p.release(a,v) && t.volume==.75f && t.mode==0 && threshold==5);
        assert(p.release(a,v) && calls==4);
    }
    for (int i=0;i<8;++i) {
        init();
        Trim p;
        switch(i) {
            case 0:t.at=400;break;
            case 1:t.id=none;break;
            case 2:t.status=removed;break;
            case 3:t.mode=1;break;
            case 4:t.hasVoice=false;break;
            case 5:t.volume=-.25f;break;
            case 6:failedRead=true;break;
            case 7:t.status=1;break;
        }
        enabled=false;
        assert(!p.sample(a,v).voiceRequests && !calls && threshold==5);
        assert(p.release(a,v));
    }
    for (int i=0;i<2;++i) {
        init();Trim p;
        reject=i==0;blockMode=i==1;
        auto r=p.sample(a,v);
        assert(!r.voiceRequests && !r.failed && t.mode==0 && t.volume==.75f);
        assert(p.release(a,v));
    }
    {
        init();Trim p;
        auto r=p.sample({},{});assert(!r.audioAvailable && !r.videoAvailable && !calls);
        assert(p.release({},{}));
        threshold=2; p.sample({},v);
        assert(threshold==2);
    }
    {
        init(); Trim p;
        p.sample(a,v);
        t.hasVoice=false;
        assert(!p.sample(a,v).voiceRequests && t.mode==0 && t.volume==.75f); // stalled clock
    }
    {
        init(); Trim p;
        p.sample(a,v);
        ++t.at; assert(p.sample(a,v).voiceRequests==1);
        ++t.at; assert(!p.sample(a,v).voiceRequests && t.volume==.75f); // still mixing
    }
    {
        init(); Trim p;
        p.sample(a,v); t.id=77;t.volume=.6f;t.mode=1;threshold=3;
        assert(p.release(a,v) && t.volume==.6f && t.mode==1 && calls==2 && threshold==3);
    }
    {
        init(); Trim p;
        p.sample(a,v); t.volume=.4f;threshold=4;
        assert(p.release(a,v) && t.volume==.4f && t.mode==0 && threshold==4);
    }
    {
        init();Trim p;
        p.sample(a,v);
        failedRead=true;
        assert(!p.release(a,v) && t.volume==0);
        failedRead=false;
        assert(p.release(a,v) && t.volume==.75f);
        p.sample(a,v);reject=true;
        assert(!p.release(a,v));reject=false;
        assert(p.release(a,v) && t.volume==.75f);
    }
    {
        init(); Trim p;
        t.volume=0.f;
        auto r=p.sample(a,v);
        assert(r.voiceRequests==1 && r.alreadySilent==1 && !r.withoutVoice && calls==1);
        assert(t.mode==virtualVoice && t.volume==0.f);
        ++t.at; t.hasVoice=false;
        assert(p.sample(a,v).withoutVoice==1);
        assert(p.release(a,v) && t.mode==ordinary && t.volume==0.f && calls==2);
    }
    {
        init(); Trim p;
        t.volume=0.f;
        assert(p.sample(a,v).alreadySilent==1);
        ++t.at; t.volume=.8f;
        assert(p.sample(a,v).voiceRequests==0);
        assert(t.mode==ordinary && t.volume==.8f && calls==2);
        assert(p.release(a,v));
    }
    {
        // One sound continues mixing despite silence, the other has a
        // running clock and gave up its voice. Keep only the second change.
        init(); Trim p;
        static Track tracks[2];
        tracks[0].id=0;
        tracks[1].id=1;
        tracks[1].volume=0.f;
        Audio mixed=a;
        mixed.enumerate=[](EachPlayer cb,void* user){for (auto& item:tracks) cb(user,&item);};
        mixed.status=[](Id id){return tracks[id].status;};
        mixed.elapsed=[](Id id){return tracks[id].at;};
        mixed.voice=[](Id id)->void*{return tracks[id].hasVoice ? &tracks[id] : nullptr;};
        mixed.readVolume=[](Id id,uint32_t,float* out){*out=tracks[id].volume;return 1;};
        mixed.readMode=[](Id id,uint32_t,uint32_t* out){*out=tracks[id].mode;return 1;};
        mixed.setVolume=[](Id id,float value){++calls;tracks[id].volume=value;};
        mixed.setMode=[](Id id,uint32_t value){++calls;tracks[id].mode=value;};
        auto r=p.sample(mixed,v);
        assert(r.voiceRequests==2 && r.alreadySilent==1 && calls==3);
        tracks[1].hasVoice=false;
        for (int i=1; i<=12; ++i) {
            ++tracks[0].at; ++tracks[1].at;
            r=p.sample(mixed,v);
            assert(!r.failed && r.withoutVoice==1 && r.alreadySilent==1);
            if (i>=2) {
                assert(r.voiceRequests==1 && r.stillMixing==1 && calls==5);
                assert(tracks[0].volume==.75f && tracks[0].mode==ordinary);
                assert(tracks[1].volume==0.f && tracks[1].mode==virtualVoice);
            }
        }
        assert(p.release(mixed,v) && tracks[1].volume==0.f && tracks[1].mode==ordinary);
        assert(calls==6 && threshold==5.f);
        tracks[1].hasVoice=true;
        assert(p.sample(mixed,v).voiceRequests==2); // new comparison, fresh state
        assert(p.release(mixed,v));
    }
    {
        // The last sound on this player is a short kick. Earlier sounds
        // are still being mixed, one with two overlapping waveforms.
        init();
        static Track mix[40];
        static bool inCallback=false;
        static int scans=0, checked=0, entries=3;
        for (Id id=0; id<40; ++id) mix[id].id=id;
        mix[1].volume=0.f;
        mix[2].at=80;
        Audio active=a;
        active.status=[](Id id) {
            assert(!inCallback && id<40);
            ++checked;
            return mix[id].status;
        };
        active.elapsed=[](Id id) { return mix[id].at; };
        active.voice=[](Id id)->void* {return mix[id].hasVoice ? &mix[id] : nullptr;};
        active.readVolume=[](Id id,uint32_t,float* out){*out=mix[id].volume;return 1;};
        active.readMode=[](Id id,uint32_t,uint32_t* out){*out=mix[id].mode;return 1;};
        active.setVolume=[](Id id,float value){assert(!inCallback);++calls;mix[id].volume=value;};
        active.setMode=[](Id id,uint32_t value){assert(!inCallback);++calls;mix[id].mode=value;};
        active.enumerate=[](EachPlayer cb,void* ctx) {cb(ctx,&mix[2]);};
        Trim fallback;
        assert(fallback.sample(active,{}).voiceRequests==0 && calls==0);
        assert(fallback.release(active,{}));
        active.enumerate=nullptr;
        active.last=nullptr;
        active.active=[](EachVoice cb,void* ctx) {
            ++scans;
            inCallback=true;
            cb(ctx,nullptr);
            CriAtomExVoiceInfoDetailTag info{none,0xffff};
            cb(ctx,&info);
            for (int i=0; i<entries; ++i) {
                info.playback_id=mix[i].id;
                for(int j=0; j<40; ++j) cb(ctx,&info);
            }
            info.playback_id=none;
            inCallback=false;
        };
        checked=0;
        Trim p;
        auto r=p.sample(active,{});
        assert(r.candidates==3 && !r.capped && r.voiceRequests==2);
        assert(calls==3 && checked==3 && r.alreadySilent==1);
        assert(mix[2].mode==ordinary && mix[2].volume==.75f);
        mix[0].hasVoice=mix[1].hasVoice=false;
        for(int time=0; time<3; ++time) {
            ++mix[0].at; ++mix[1].at;
            r=p.sample(active,{});
            assert(!r.failed && r.withoutVoice==2 && r.candidates==3);
        }
        assert(scans==1 && (r.pack() >> 24)==3);
        assert(((r.pack() >> 16)&15)==2);
        assert(p.release(active,{}));
        assert(mix[0].volume==.75f && mix[1].volume==0.f);
        assert(mix[0].mode==ordinary && mix[1].mode==ordinary);
        assert(calls==6);
        // Changing or disappearing IDs are rechecked outside enumeration.
        mix[0].hasVoice=mix[1].hasVoice=true;
        mix[0].status=removed;
        mix[1].mode=1;
        r=p.sample(active,{});
        assert(!r.voiceRequests && calls==6 && p.release(active,{}));
        mix[0].status=playing;
        mix[1].mode=ordinary;
        entries=40;
        r=p.sample(active,{});
        assert(r.voiceRequests==8 && r.candidates==32 && r.capped && r.pack()>0);
        assert((r.pack()>>30)==1 && ((r.pack()>>24)&63)==32);
        const int full=scans;
        for(int i=0;i<6;++i) {
            for (auto& track:mix) { ++track.at; track.hasVoice=false; }
            r=p.sample(active,{});
            assert(r.withoutVoice==8 && !r.failed && scans==full);
        }
        assert(p.release(active,{}));
        for (const auto& track:mix) assert(track.mode==ordinary);
        entries=0;
        r=p.sample(active,{});
        assert(r.candidates==0 && !r.capped && !r.voiceRequests && !r.withoutVoice);
        assert(p.release(active,{}));
    }
    std::puts("media controls OK");
}
