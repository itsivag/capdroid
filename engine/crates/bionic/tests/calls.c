// System calls made by hand (`svc #0`), and code made while running
#define _GNU_SOURCE
#include <fcntl.h>
#include <stdlib.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <time.h>
#include <unistd.h>
#include <linux/membarrier.h>
#include <sys/timerfd.h>
#include "check.h"

static long call6(long n, long a, long b, long c, long d, long e, long f) {
  register long x8 __asm__("x8") = n;
  register long x0 __asm__("x0") = a;
  register long x1 __asm__("x1") = b;
  register long x2 __asm__("x2") = c;
  register long x3 __asm__("x3") = d;
  register long x4 __asm__("x4") = e;
  register long x5 __asm__("x5") = f;
  __asm__ volatile("svc #0" : "+r"(x0) : "r"(x8), "r"(x1), "r"(x2), "r"(x3), "r"(x4), "r"(x5) : "memory");
  return x0;
}

static long call(long n, long a, long b, long c, long d) {
  register long x8 __asm__("x8") = n;
  register long x0 __asm__("x0") = a;
  register long x1 __asm__("x1") = b;
  register long x2 __asm__("x2") = c;
  register long x3 __asm__("x3") = d;
  __asm__ volatile("svc #0" : "+r"(x0) : "r"(x8), "r"(x1), "r"(x2), "r"(x3) : "memory");
  return x0;
}

/// The kernel keeps every register but x0, and the flags.
static int keeps(void) {
  long bad;
  double d = 1.25;
  __asm__ volatile(
      "mov x9, #111\n mov x10, #222\n mov x15, #333\n mov x16, #444\n mov x17, #555\n mov x30, #666\n fmov d0, %d1\n fmov d20, %d1\n"
      "cmp x9, x9\n mov x8, #172\n svc #0\n"
      "b.ne 1f\n cmp x9, #111\n b.ne 1f\n cmp x10, #222\n b.ne 1f\n cmp x15, #333\n b.ne 1f\n cmp x16, #444\n b.ne 1f\n"
      "cmp x17, #555\n b.ne 1f\n cmp x30, #666\n b.ne 1f\n fcmp d0, %d1\n b.ne 1f\n fcmp d20, %d1\n b.ne 1f\n mov %0, #0\n b 2f\n 1: mov %0, #1\n 2:"
      : "=r"(bad)
      : "w"(d)
      : "x0", "x8", "x9", "x10", "x15", "x16", "x17", "x30", "d0", "d20", "memory", "cc");
  return !bad;
}

typedef int (*made_fn)(void);
static void emit(uint32_t* at, int value) {
  at[0] = 0x52800000 | value << 5;  // mov w0, #value
  at[1] = 0xd65f03c0;               // ret
  __builtin___clear_cache((char*)at, (char*)(at + 2));
}

int test(void) {
  CHECK(call(SYS_getpid, 0, 0, 0, 0) == getpid() && call(SYS_gettid, 0, 0, 0, 0) == gettid());
  CHECK(keeps());
  CHECK(call(9999, 0, 0, 0, 0) == -ENOSYS);
  errno = 0;
  CHECK(call(SYS_close, -1, 0, 0, 0) == -EBADF && errno == 0);
  int fds[2];
  CHECK(call(SYS_pipe2, (long)fds, O_CLOEXEC, 0, 0) == 0 && call(SYS_write, fds[1], (long)"svc", 3, 0) == 3);
  char b[64];
  CHECK(call(SYS_read, fds[0], (long)b, 8, 0) == 3 && !memcmp(b, "svc", 3));
  int fd = call(SYS_openat, AT_FDCWD, (long)"/proc/self/status", O_RDONLY, 0);
  CHECK(fd >= 0 && call(SYS_read, fd, (long)b, 5, 0) == 5 && !memcmp(b, "Name:", 5) && call(SYS_close, fd, 0, 0, 0) == 0);
  struct timespec t = {0};
  CHECK(call(SYS_clock_gettime, CLOCK_MONOTONIC, (long)&t, 0, 0) == 0 && t.tv_sec > 0);
  CHECK(call(SYS_getrandom, (long)b, 16, 0, 0) == 16);
  long p = call6(SYS_mmap, 0, 16384, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  CHECK(p > 0 && (*(char*)p = 1) && call(SYS_madvise, p, 16384, MADV_DONTNEED, 0) == 0 && *(char*)p == 0 && call(SYS_munmap, p, 16384, 0, 0) == 0);
  CHECK(syscall(SYS_membarrier, MEMBARRIER_CMD_QUERY, 0) > 0 && syscall(SYS_membarrier, MEMBARRIER_CMD_PRIVATE_EXPEDITED, 0) == 0);
  // Cronet makes its timer with the system call
  int timer = syscall(SYS_timerfd_create, CLOCK_MONOTONIC, TFD_NONBLOCK | TFD_CLOEXEC);
  struct itimerspec when = {{0, 0}, {0, 1000000}};
  CHECK(timer >= 0 && syscall(SYS_timerfd_settime, timer, 0, (long)&when, 0) == 0 && syscall(SYS_close, timer, 0, 0, 0) == 0);

  // as a compiler in an app does: write code, run it, write it anew
  uint32_t* code = mmap(0, 65536, PROT_READ | PROT_WRITE | PROT_EXEC, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  CHECK(code != MAP_FAILED);
  for (int i = 0; i < 100; i++) {
    emit(code, i);
    CHECK(((made_fn)code)() == i);
  }
  uint32_t* late = mmap(0, 65536, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  CHECK(mprotect(late, 65536, PROT_READ | PROT_WRITE | PROT_EXEC) == 0);
  emit(late, 5);
  CHECK(((made_fn)late)() == 5);
  emit(late, 6);
  CHECK(((made_fn)late)() == 6);
  CHECK(mprotect(late, 65536, PROT_READ | PROT_EXEC) == 0 && ((made_fn)late)() == 6);
  munmap(code, 65536), munmap(late, 65536);
  return 0;
}
