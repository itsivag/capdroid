// Included before every file of ART's: names of Linux's that macOS has under another name, or not at all.
#pragma once
#ifndef __ASSEMBLER__
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <signal.h>
#include <stdlib.h>
#include <sys/types.h>
#include <time.h>
#include <unistd.h>
// Linux's monotonic clock stands still while the computer sleeps, macOS's runs on. All parts must read the same one.
#undef CLOCK_MONOTONIC
#define CLOCK_MONOTONIC _CLOCK_UPTIME_RAW
#define CLOCK_BOOTTIME _CLOCK_MONOTONIC
#define lseek64 lseek
#define pread64 pread
#define pwrite64 pwrite
#define ftruncate64 ftruncate
#define off64_t off_t
#define sigset64_t sigset_t
#define sigemptyset64 sigemptyset
#define sigfillset64 sigfillset
#define sigaddset64 sigaddset
#define sigdelset64 sigdelset
#define sigismember64 sigismember
#define pthread_sigmask64 pthread_sigmask
#ifndef SEGV_MTEAERR
#define SEGV_MTEAERR 8
#endif
// Only so that code compiles which never runs here: the collector that moves pages, and sharing the JIT's memory between processes
#define MREMAP_MAYMOVE 1
#define MREMAP_FIXED 2
#define MREMAP_DONTUNMAP 4
#define MFD_CLOEXEC 1
#define MFD_ALLOW_SEALING 2
#define F_ADD_SEALS 1033
#define F_SEAL_SEAL 1
#define F_SEAL_SHRINK 2
#define F_SEAL_GROW 4
#define F_SEAL_WRITE 8
#define F_SEAL_FUTURE_WRITE 16
#define RUSAGE_THREAD 1
#define POSIX_FADV_NORMAL 0
#define POSIX_FADV_SEQUENTIAL 2
#define posix_fadvise(fd, at, size, advice) 0
#define SYS_SECCOMP (-99)
#define __NR_userfaultfd (-1)
#include <sys/resource.h>
#ifdef __cplusplus
extern "C"
#endif
int capdroid_getpriority(int which, id_t who);  // of a thread, as on Linux: darwin/threads.cc
#ifdef __cplusplus
extern "C"
#endif
int capdroid_setpriority(int which, id_t who, int nice);
#define getpriority(which, who) capdroid_getpriority(which, who)
#define setpriority(which, who, nice) capdroid_setpriority(which, who, nice)
#include <sys/mman.h>
#ifdef __cplusplus
extern "C"
#endif
int capdroid_madvise(void* address, size_t length, int advice);  // gives back zeros, as on Linux: engine/crates/linux
#define madvise(address, length, advice) capdroid_madvise(address, length, advice)
static inline void* mremap(void* a, size_t b, size_t c, int d, ...) { errno = ENOSYS; return (void*)-1; }
#ifdef __cplusplus
static inline int sched_getscheduler(int) { return 1; }  // SCHED_OTHER
static inline int sigwaitinfo64(const sigset_t* set, siginfo_t* info) {
  int got = 0, error = sigwait(set, &got);
  if (error) { errno = error; return -1; }
  if (info) *info = siginfo_t{.si_signo = got};
  return got;
}
#endif
#endif
