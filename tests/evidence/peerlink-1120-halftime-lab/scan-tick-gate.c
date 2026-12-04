#include <stdint.h>
#include <stdio.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <fcntl.h>
#include <unistd.h>

int main(int argc, char **argv) {
    if (argc != 2) return 1;
    int fd = open(argv[1], O_RDONLY); struct stat s;
    if (fd < 0 || fstat(fd, &s)) return 2;
    uint8_t *p = mmap(NULL, s.st_size, PROT_READ, MAP_PRIVATE, fd, 0);
    if (p == MAP_FAILED) return 3;
    const size_t off=0x28ad1e0, len=0x65a5390, delta=0x4000;
    const uint64_t target=0xa7fc5c0ULL, page=target & ~0xfffULL;
    unsigned candidates=0, accesses=0;
    for (size_t i=off; i<off+len; i+=4) {
        uint32_t w=*(uint32_t *)(p+i);
        if ((w & 0x9f000000U) != 0x90000000U) continue;
        int64_t imm=(((w >> 5) & 0x7ffffU) << 2) | ((w >> 29) & 3U);
        if (imm & (1<<20)) imm -= 1<<21;
        int64_t dest=(int64_t)((i+delta) & ~0xfffULL) + imm * 4096;
        if ((uint64_t)dest != page) continue;
        candidates++;
        unsigned reg=w & 31;
        for (int j=1; j<=16 && i+(size_t)j*4<off+len; j++) {
            uint32_t v=*(uint32_t *)(p+i+j*4);
            if (((v >> 5) & 31) != reg) continue;
            int byte_access=(v & 0xff800000U)==0x39000000U && ((v>>10)&0xfffU)==(target&0xfffU);
            int add_address=(v & 0xffc00000U)==0x91000000U && ((v>>10)&0xfffU)==(target&0xfffU);
            if (byte_access || add_address) {
                printf("adrp=%zx access=%zx op=%08x kind=%s\n",i+delta,i+delta+j*4,v,add_address?"address":((v & 0x00400000U)?"read":"write"));
                accesses++;
            }
        }
    }
    fprintf(stderr,"page_candidates=%u direct_candidates=%u\n",candidates,accesses);
    munmap(p,s.st_size); close(fd); return 0;
}
