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

struct Sample { uint64_t offset, anchor; unsigned char digest[32]; };
static_assert(sizeof(Sample)==48);
int main(int argc,char **argv) {
    if (argc != 3) return 2;
    std::ifstream f(argv[2],std::ios::binary|std::ios::ate);
    if (!f || f.tellg() <= 0 || f.tellg()%sizeof(Sample)) return 3;
    std::vector<Sample> samples(static_cast<size_t>(f.tellg())/sizeof(Sample));
    f.seekg(0); f.read(reinterpret_cast<char*>(samples.data()),samples.size()*sizeof(Sample));
    if (!f) return 3;
    std::unordered_multimap<uint64_t,size_t> table;
    for (size_t i=0;i<samples.size();++i) table.emplace(samples[i].anchor,i);
    int fd=open(argv[1],O_RDONLY); struct stat st{};
    if(fd<0 || fstat(fd,&st) || st.st_size<4096) return 4;
    size_t n=static_cast<size_t>(st.st_size);
    auto p=static_cast<const unsigned char*>(mmap(nullptr,n,PROT_READ,MAP_PRIVATE,fd,0));
    if (p==MAP_FAILED) return 5;
    uint64_t power=1,hash=0; for(int i=0;i<63;i++) power*=257;
    for(int i=0;i<64;i++) hash=hash*257+p[i];
    std::vector<bool> found(samples.size()); size_t hits=0;
    for(size_t offset=0;offset+4096<=n;offset++) {
        auto range=table.equal_range(hash);
        if(range.first!=range.second) {
            unsigned char digest[SHA256_DIGEST_LENGTH]; SHA256(p+offset,4096,digest);
            for(auto it=range.first;it!=range.second;++it) {
                auto i=it->second;
                if(!found[i] && !std::memcmp(digest,samples[i].digest,sizeof(digest))) { found[i]=true; ++hits; }
            }
        }
        if(offset+4096<n) hash=(hash-uint64_t(p[offset])*power)*257+p[offset+64];
    }
    std::printf("sampled=%zu exact_4KiB_matches=%zu fraction=%.3f\n",samples.size(),hits,double(hits)/samples.size());
    munmap(const_cast<unsigned char*>(p),n); close(fd);
}
