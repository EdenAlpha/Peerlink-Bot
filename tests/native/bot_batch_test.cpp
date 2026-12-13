#include "bot_batch.h"
#include <cassert>
#include <unordered_map>
using namespace peerlink::batch;
struct Table {
    std::unordered_map<uintptr_t,uintptr_t> rows;
    uintptr_t ptr(uintptr_t p) { return rows[p]; }
    uint32_t u32(uintptr_t p) { return static_cast<uint32_t>(ptr(p)); }
};
int main() {
    alignas(8) uint64_t setting = 0;
    Limit first, second;
    assert(!first.start(nullptr));
    assert(first.matches(&setting) && first.start(&setting));
    assert(first.owned() && setting==1 && first.matches(&setting));
    assert(!first.start(&setting) && !second.start(&setting));
    assert(second.restore() && setting==1);
    assert(first.restore() && setting==0 && first.restore());
    setting=7;
    assert(!first.start(&setting) && setting==7);
    setting=0;
    assert(first.start(&setting));
    setting=3;
    assert(!first.matches(&setting) && !first.restore() && setting==3);
    assert(first.restore() && !first.owned() && setting==3);
    constexpr uintptr_t base=0x100000, link=0x100, owner=0x200, pool=0x300, begin=0x400;
    Table mem;
    auto& a=mem.rows;
    a[base+ownerOffset]=link;
    a[link]=owner;
    a[owner]=base+ownerType;
    a[owner+0x48]=pool;
    a[owner+0x18]=8;
    a[pool]=link;
    a[pool+0x10]=begin;
    a[pool+0x18]=begin+16*8;
    for (unsigned i=0; i<8; ++i) {
        auto row=0x1000+i*0x100;
        a[begin+i*16]=row;
        a[row]=base+workerType;
        a[row+0x48]=link;
        a[row+0x58]=pool;
        a[row+0x60]=i;
        a[row+0x64]=50+i;
    }
    Pool last, current;
    const char* issue = nullptr;
    a[owner+0x18]=0;
    assert(!inspect(mem,base,42,last,issue) && !strcmp(issue,"first_job_pending"));
    assert(!last.address && last.size == 0);
    a[owner+0x18]=8;
    a[0x1064]=0;
    assert(!inspect(mem,base,42,last,issue) && !strcmp(issue,"id_pending"));
    a[0x1064]=51;
    assert(!inspect(mem,base,42,last,issue) && !strcmp(issue,"duplicate_id"));
    a[0x1064]=50;
    assert(inspect(mem,base,42,last,issue) && last.size==8 && last.issued==8);
    a[owner+0x18]=1;
    assert(inspect(mem,base,42,current,issue) && last.same(current) && current.issued==1);
    assert(!inspect(mem,base,50,current,issue));
    for (auto pair : { std::pair<uintptr_t,uintptr_t>{pool+0x18,begin+300},
            {owner+0x18,9},{owner+0x18,0},{0x1164,50},{0x1000,0},{0x1460,0},{0x1358,link},
            {pool,owner},{pool+0x18,begin+17},{begin,0},{owner+0x48,0},{link,0},{base+ownerOffset,0}}) {
        Table bad=mem;
        bad.rows[pair.first]=pair.second;
        assert(!inspect(bad,base,42,current,issue));
    }
    a[0x1164]=350;
    assert(inspect(mem,base,42,current,issue) && !last.same(current));
}
