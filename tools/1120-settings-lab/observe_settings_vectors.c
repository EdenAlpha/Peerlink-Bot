#define _GNU_SOURCE
#include <fcntl.h>
#include <inttypes.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

/* Read-only observer for one pinned engine build on a disposable lab phone.
 * It follows only small, bounded task vectors. No target memory is written. */
static int read_at(int fd, uint64_t addr, void *out, size_t size) {
    /* Android ARM64 heap pointers may carry a top-byte tag. /proc/PID/mem
       needs the underlying userspace address, not the tag. */
    addr &= UINT64_C(0x00ffffffffffffff);
    return addr && addr <= INT64_MAX && pread(fd, out, size, (off_t)addr) == (ssize_t)size;
}
static uint64_t image_base(pid_t pid) {
    char path[64], line[1024], perm[8];
    unsigned long long start, end, off;
    snprintf(path, sizeof(path), "/proc/%d/maps", pid);
    FILE *f = fopen(path, "r");
    if (!f) return 0;
    uint64_t base = 0;
    while (fgets(line, sizeof(line), f)) {
        if (strstr(line, "/libUE4.so") &&
            sscanf(line, "%llx-%llx %7s %llx", &start, &end, perm, &off) == 4 && off == 0) {
            base = start;
            break;
        }
    }
    fclose(f);
    return base;
}
static uint64_t get64(const uint8_t *p) { uint64_t v; memcpy(&v, p, sizeof(v)); return v; }
static uint32_t get32(const uint8_t *p) { uint32_t v; memcpy(&v, p, sizeof(v)); return v; }
static int count_range(uint64_t first, uint64_t last, unsigned stride) {
    if (first == last) return 0;
    if (!first || last < first || (last - first) % stride || (last - first) / stride > 32) return -1;
    return (int)((last - first) / stride);
}
int main(int argc, char **argv) {
    if (argc == 2 && !strcmp(argv[1], "--selftest")) {
        uint64_t value = 0x1234, copy = 0;
        int fd = open("/proc/self/mem", O_RDONLY | O_CLOEXEC);
        uint64_t tagged = (uint64_t)(uintptr_t)&value | UINT64_C(0xb400000000000000);
        int ok = fd >= 0 && read_at(fd, (uint64_t)(uintptr_t)&value, &copy, sizeof(copy)) &&
                 copy == value && read_at(fd, tagged, &copy, sizeof(copy)) && copy == value &&
                 !read_at(fd, 0, &copy, sizeof(copy)) &&
                 count_range(100, 132, 16) == 2 && count_range(100, 99, 16) == -1 &&
                 count_range(100, 100 + 16 * 33, 16) == -1;
        if (fd >= 0) close(fd);
        if (!ok) return 1;
        puts("read-only vector observer self-test passed");
        return 0;
    }
    if (argc != 3) return 2;
    long pid = strtol(argv[1], NULL, 10), seconds = strtol(argv[2], NULL, 10);
    if (pid <= 0 || seconds <= 0 || seconds > 900) return 2;
    uint64_t base = image_base((pid_t)pid);
    if (!base) return 3;
    char path[64];
    snprintf(path, sizeof(path), "/proc/%ld/mem", pid);
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return 4;
    const uint8_t expected[] = {0xfc,0x7a,0x6e,0x42,0x48,0x3e,0xda,0x80,
        0x87,0x2b,0x78,0x4c,0x69,0xf7,0xb5,0xe4};
    uint8_t build[sizeof(expected)];
    if (!read_at(fd, base + 0x318, build, sizeof(build)) || memcmp(build, expected, sizeof(build))) return 5;
    puts("time_ms,present,state,entries,pending,child_flags,pending_indexes");
    fflush(stdout);
    const struct timespec delay = {.tv_sec=0, .tv_nsec=200000000};
    for (long sample = 0; sample < seconds * 5; ++sample) {
        struct timespec wall;
        clock_gettime(CLOCK_REALTIME, &wall);
        uint64_t task = 0, task_after = 0;
        uint8_t bytes[0x330];
        int ok = read_at(fd, base + 0xa884b28, &task, sizeof(task)) && task &&
                 read_at(fd, task, bytes, sizeof(bytes)) &&
                 read_at(fd, base + 0xa884b28, &task_after, sizeof(task_after)) && task == task_after;
        printf("%" PRId64 ",%d,", (int64_t)wall.tv_sec * 1000 + wall.tv_nsec / 1000000, ok);
        if (ok) {
            uint64_t entries = get64(bytes + 0xb0), entries_end = get64(bytes + 0xb8);
            uint64_t pending = get64(bytes + 0xc8), pending_end = get64(bytes + 0xd0);
            int n = count_range(entries, entries_end, 16), p = count_range(pending, pending_end, 4);
            printf("%u,%d,%d,", get32(bytes + 0x70), n, p);
            for (int i = 0; i < n; ++i) {
                uint64_t child = 0;
                uint8_t flag = 0;
                if (i) putchar('.');
                int have_child = read_at(fd, entries + (uint64_t)i * 16, &child, sizeof(child));
                child &= UINT64_C(0x00ffffffffffffff);
                if (have_child && child && child <= UINT64_C(0x00ffffffffffffff) - 0x21c &&
                    read_at(fd, child + 0x21c, &flag, 1))
                    printf("%u", flag & 1);
                else putchar('?');
            }
            putchar(',');
            for (int i = 0; i < p; ++i) {
                uint32_t index;
                if (i) putchar('.');
                if (read_at(fd, pending + (uint64_t)i * 4, &index, sizeof(index))) printf("%u", index);
                else putchar('?');
            }
        } else fputs(",,,,", stdout);
        putchar('\n');
        fflush(stdout);
        nanosleep(&delay, NULL);
    }
    close(fd);
    return 0;
}
