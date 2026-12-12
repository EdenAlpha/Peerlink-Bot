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
            case 5:t.volume=0;break;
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
    std::puts("media controls OK");
}
