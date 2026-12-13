#include "bot_media.h"
#include <cassert>
#include <cstdio>
using namespace peerlink::media;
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
    std::puts("media controls OK");
}
