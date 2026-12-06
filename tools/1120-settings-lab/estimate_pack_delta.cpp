#include <openssl/sha.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <unordered_map>
#include <vector>

struct Entry { uint64_t anchor; unsigned char digest[32]; };
static_assert(sizeof(Entry)==40);
int main(int argc,char **argv) {
    if (argc!=3) return 2;
    std::ifstream f(argv[2],std::ios::binary|std::ios::ate);
    if(!f || f.tellg()<=0 || f.tellg()%sizeof(Entry)) return 3;
    std::vector<Entry> entries(static_cast<size_t>(f.tellg())/sizeof(Entry));
    f.seekg(0); f.read(reinterpret_cast<char*>(entries.data()),entries.size()*sizeof(Entry));
    if(!f) return 3;
    std::unordered_multimap<uint64_t,size_t> index;
    for(size_t i=0;i<entries.size();i++) index.emplace(entries[i].anchor,i);
    int fd=open(argv[1],O_RDONLY); struct stat st{};
    if(fd<0 || fstat(fd,&st) || st.st_size<65536) return 4;
    size_t n=static_cast<size_t>(st.st_size);
    auto data=static_cast<const unsigned char*>(mmap(nullptr,n,PROT_READ,MAP_PRIVATE,fd,0));
    if(data==MAP_FAILED) return 5;
    constexpr size_t block=65536,anchor_len=64;
    uint64_t power=1,hash=0; for(size_t i=1;i<anchor_len;i++) power*=257;
    auto initialize=[&](size_t at) { uint64_t h=0; for(size_t i=0;i<anchor_len;i++) h=h*257+data[at+i]; return h; };
    size_t at=0,matched=0,copies=0; hash=initialize(0);
    while(at+block<=n) {
        auto range=index.equal_range(hash); bool found=false;
        if(range.first!=range.second) {
            unsigned char digest[SHA256_DIGEST_LENGTH]; SHA256(data+at,block,digest);
            for(auto it=range.first;it!=range.second;++it)
                if(!std::memcmp(digest,entries[it->second].digest,sizeof(digest))) {found=true;break;}
        }
        if(found) {
            matched+=block; copies++; at+=block;
            if(at+block<=n) hash=initialize(at);
        } else {
            if(at+block<n) hash=(hash-uint64_t(data[at])*power)*257+data[at+anchor_len];
            at++;
        }
    }
    std::printf("target_bytes=%zu copied_bytes=%zu literal_bytes=%zu copied_blocks=%zu reuse_fraction=%.4f\n",n,matched,n-matched,copies,double(matched)/n);
    munmap(const_cast<unsigned char*>(data),n); close(fd);
}
