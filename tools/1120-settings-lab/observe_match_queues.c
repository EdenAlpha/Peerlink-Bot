#define _GNU_SOURCE
#include <fcntl.h>
#include <inttypes.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

/* Pinned-build, read-only laboratory observer. Samples are not synchronized
 * with game threads and are evidence of correlation, not atomic snapshots. */
static int read_at(int fd, uint64_t address, void *out, size_t len) {
    address &= UINT64_C(0x00ffffffffffffff);
    return address && address <= INT64_MAX && pread(fd, out, len, (off_t)address) == (ssize_t)len;
}
static uint32_t u32(const void *p) { uint32_t v; memcpy(&v, p, 4); return v; }
static uint64_t ptr(int fd, uint64_t address) {
    uint64_t v=0; return read_at(fd,address,&v,8) ? v & UINT64_C(0x00ffffffffffffff) : 0;
}
static uint64_t image_base(pid_t pid) {
    char path[64],line[1024],perms[8]; unsigned long long start,end,offset;
    snprintf(path,sizeof(path),"/proc/%d/maps",pid);
    FILE *f=fopen(path,"r"); if (!f) return 0;
    uint64_t base=0;
    while (fgets(line,sizeof(line),f)) if (strstr(line,"/libUE4.so") &&
       sscanf(line,"%llx-%llx %7s %llx",&start,&end,perms,&offset)==4 && !offset) { base=start; break; }
    fclose(f); return base;
}
static uint32_t pending_mask(const uint8_t *q,uint32_t frame) {
    if (!q[4]) return 0xffffff;
    uint32_t mask=0;
    for (unsigned i=0;i<24;i++) {
        const uint8_t *s=q+0x840+i*0x28;
        if (u32(s+8)!=0 && u32(s+0x14)==UINT32_MAX && u32(s+0x18)<=frame) mask |= 1u<<i;
    }
    return mask;
}
static int selftest(void) {
    uint8_t q[0xc00]={0}; uint32_t on=1, none=UINT32_MAX, at=42;
    if (pending_mask(q,42)!=0xffffff) return 1;
    q[4]=1; memcpy(q+0x840+0x28+8,&on,4); memcpy(q+0x840+0x28+0x14,&none,4);
    memcpy(q+0x840+0x28+0x18,&at,4);
    if (pending_mask(q,41)!=0 || pending_mask(q,42)!=2) return 1;
    puts("read-only match queue observer self-test passed"); return 0;
}
int main(int argc,char **argv) {
    if (argc==2 && !strcmp(argv[1],"--selftest")) return selftest();
    if (argc!=3) return 2;
    long pid=strtol(argv[1],NULL,10), seconds=strtol(argv[2],NULL,10);
    if (pid<=0 || seconds<=0 || seconds>900) return 2;
    uint64_t base=image_base((pid_t)pid); if (!base) return 3;
    char path[64]; snprintf(path,sizeof(path),"/proc/%ld/mem",pid);
    int fd=open(path,O_RDONLY|O_CLOEXEC); if (fd<0) return 4;
    const uint8_t expected[]={0xfc,0x7a,0x6e,0x42,0x48,0x3e,0xda,0x80,0x87,0x2b,0x78,0x4c,0x69,0xf7,0xb5,0xe4};
    uint8_t build[sizeof(expected)];
    if (!read_at(fd,base+0x318,build,sizeof(build)) || memcmp(build,expected,sizeof(build))) return 5;
    puts("time_ms,valid,frame,wait_mask,other_mask,queue_init,pending_mask,slot0_active,slot0_excluded,slot0_frame,slot1_active,slot1_excluded,slot1_frame");
    const struct timespec delay={0,500000000};
    for (long n=0;n<seconds*2;n++) {
        struct timespec t; clock_gettime(CLOCK_REALTIME,&t);
        uint64_t service=ptr(fd,base+0x9cf6bd8), inner=0,controller=0,queue=0;
        uint8_t c[0x34],q[0xc00]; int ok=0;
        if (service && ptr(fd,service)==base+0x9b45790 && (inner=ptr(fd,service+8)) &&
            (controller=ptr(fd,inner+0xa0)) && ptr(fd,controller)==base+0x9b45b90 &&
            read_at(fd,controller,c,sizeof(c)) && (queue=ptr(fd,controller+0x18)) &&
            read_at(fd,queue,q,sizeof(q)) && ptr(fd,inner+0xa0)==controller && ptr(fd,controller+0x18)==queue) ok=1;
        printf("%" PRId64 ",%d",(int64_t)t.tv_sec*1000+t.tv_nsec/1000000,ok);
        if (ok) {
            const uint8_t *a=q+0x840,*b=a+0x28; uint32_t frame=u32(c+0x30);
            printf(",%u,%u,%u,%u,%u,%u,%u,%u,%u,%u,%u",frame,u32(c+0x28),u32(c+0x2c),q[4],pending_mask(q,frame),u32(a+8),u32(a+0x14),u32(a+0x18),u32(b+8),u32(b+0x14),u32(b+0x18));
        } else fputs(",,,,,,,,,,,",stdout);
        putchar('\n'); fflush(stdout); nanosleep(&delay,NULL);
    }
    close(fd); return 0;
}
