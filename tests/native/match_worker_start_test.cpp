#include "game/match_worker_start.h"
#include <cassert>
#include <sys/mman.h>

using namespace peerlink::match_worker;
static uintptr_t image;
static int writes;
static bool accept;

bool peerlink::replace_executable_bytes(uintptr_t address, const void* data, size_t size,
                                         CodePatchFailure*) {
    assert(address == image + constructor + 12 && size == 4 && !memcmp(data, &single, size));
    ++writes;
    if (accept) std::memcpy(reinterpret_cast<void*>(address), data, size);
    return accept;
}
template<class T> static void put(uintptr_t offset, const T& value) {
    std::memcpy(reinterpret_cast<void*>(image + offset), &value, sizeof value);
}

int main() {
    constexpr size_t length = 0xa800000;
    auto* memory = mmap(nullptr, length, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    assert(memory != MAP_FAILED);
    image = reinterpret_cast<uintptr_t>(memory);
    put(0x318, build); put(constructor, setup); put(wake, notify); put(dispatch, serial);
    Startup sealed;
    assert(sealed.install(image) == Unavailable);
    sealed.headless();
    sealed.seal();
    sealed.headless();
    assert(sealed.install(image) == Unavailable);
    const uintptr_t checks[] = {0x318, constructor, constructor+12, constructor+24, wake, dispatch,
                                initialized, initialized+8, linkSlot, linkSlot+8};
    for (auto offset:checks) {
        Startup s;
        s.headless();
        auto& byte = reinterpret_cast<uint8_t*>(memory)[offset];
        byte ^= 1;
        assert(s.install(image) == (offset >= initialized ? Started : UnexpectedImage));
        byte ^= 1;
        assert(s.install(image) == Unavailable);
    }
    assert(writes == 0);
    Startup failed;
    failed.headless();
    assert(failed.install(image) == Unchanged && writes == 1 && matches(image + constructor, setup));
    Startup selected;
    accept = true;
    selected.headless();
    assert(selected.install(image) == Installed);
    selected.seal();
    selected.headless();
    assert(selected.install(image) == Unavailable && writes == 2);
    assert(selected.registeredThread(image, 10) == 0);
    constexpr uintptr_t l = 0x1000, o = 0x2000, p = 0x3000, b = 0x4000, t = 0x5000;
    put(initialized, 1); put(linkSlot, image+l); put(l, image+o);
    put(o, image+0x9b2c9a8); put(o+0x48, image+p); put(p, image+l);
    put(p+0x10, image+b); put(p+0x18, image+b+16); put(b, image+t);
    put(t, image+0x9b2c948); put(t+0x48, image+l); put(t+0x58, image+p);
    put(t+0x64, 30);
    assert(selected.registeredThread(image, 10) == 0);
    put(o+0x18, uintptr_t(1));
    assert(selected.registeredThread(image, 10) == 30);
    assert(selected.registeredThread(image, 30) == 0);
    assert(failed.registeredThread(image, 10) == 0);
    put(p+0x18, image+b+128);
    assert(selected.registeredThread(image, 10) == 0);
    put(p+0x18, image+b+16);
    put(t+0x58, image+l);
    assert(selected.registeredThread(image, 10) == 0);
    assert(munmap(memory, length) == 0);
}
