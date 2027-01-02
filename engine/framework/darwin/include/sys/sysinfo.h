// The part of Linux's sysinfo(2) that android.os.Process asks for: the machine's memory.
#pragma once
#include <sys/sysctl.h>
#include <cstdint>

struct sysinfo {
    uint64_t totalram;
    unsigned int mem_unit;
};

inline int sysinfo(struct sysinfo* info) {
    size_t size = sizeof(info->totalram);
    info->mem_unit = 1;
    return sysctlbyname("hw.memsize", &info->totalram, &size, nullptr, 0);
}

// Its sets of CPUs: macOS does not bind threads to cores, so every one is allowed and binding fails.
#include <cerrno>
#include <cstring>
#include <sched.h>
#include <unistd.h>

#define CPU_SETSIZE 1024
struct cpu_set_t {
    uint64_t __bits[CPU_SETSIZE / 64];
};
#define CPU_ZERO(set) memset((set), 0, sizeof(cpu_set_t))
#define CPU_SET(cpu, set) ((set)->__bits[(cpu) / 64] |= 1ULL << ((cpu) % 64))
#define CPU_ISSET(cpu, set) (((set)->__bits[(cpu) / 64] >> ((cpu) % 64)) & 1)
#define CPU_AND(to, a, b) \
    for (int i_ = 0; i_ < CPU_SETSIZE / 64; i_++) (to)->__bits[i_] = (a)->__bits[i_] & (b)->__bits[i_]
inline int CPU_COUNT(const cpu_set_t* set) {
    int n = 0;
    for (uint64_t word : set->__bits) n += __builtin_popcountll(word);
    return n;
}
inline int sched_getaffinity(pid_t, size_t, cpu_set_t* set) {
    CPU_ZERO(set);
    for (long cpu = 0; cpu < sysconf(_SC_NPROCESSORS_CONF); cpu++) CPU_SET(cpu, set);
    return 0;
}
inline int sched_setaffinity(pid_t, size_t, const cpu_set_t*) {
    errno = ENOSYS;
    return -1;
}
#define CPU_XOR(to, a, b) \
    for (int i_ = 0; i_ < CPU_SETSIZE / 64; i_++) (to)->__bits[i_] = (a)->__bits[i_] ^ (b)->__bits[i_]
#define __CPU_BITTYPE uint64_t
#define CPU_ALLOC_SIZE(n) (((n) + 63) / 64 * sizeof(__CPU_BITTYPE))
inline int get_nprocs_conf() { return static_cast<int>(sysconf(_SC_NPROCESSORS_CONF)); }

// tgkill: a signal to another process's thread cannot be sent from here
inline int tgkill(pid_t, pid_t, int) {
    errno = ENOSYS;
    return -1;
}

// libutils has these for Android only: see darwin/jni/sched_policy.cpp
int androidSetThreadPriority(pid_t tid, int priority);
int androidGetThreadPriority(pid_t tid);
