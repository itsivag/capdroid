// Binder's requests, numbered as on Linux. There is no driver here: they all fail, and only calls within the process work.
#pragma once
#include <sys/ioctl.h>
#include <stdint.h>
#undef _IOC
#undef _IO
#undef _IOR
#undef _IOW
#undef _IOWR
#define _IOC(dir, type, nr, size) (((unsigned)(dir) << 30) | ((unsigned)(size) << 16) | ((unsigned)(type) << 8) | (unsigned)(nr))
#define _IOC_NRMASK 0xff
#define _IOC_NR(n) ((n) & _IOC_NRMASK)
#define _IOC_SIZE(n) (((n) >> 16) & 0x3fff)
#define _IO(type, nr) _IOC(0, type, nr, 0)
#define _IOW(type, nr, t) _IOC(1, type, nr, sizeof(t))
#define _IOR(type, nr, t) _IOC(2, type, nr, sizeof(t))
#define _IOWR(type, nr, t) _IOC(3, type, nr, sizeof(t))
typedef uintptr_t binder_uintptr_t_capdroid;
typedef int __kernel_pid_t;
typedef unsigned int __kernel_uid32_t;
