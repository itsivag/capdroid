// macOS has no eventfd. Looper, which wakes itself with one, gets a FIFO: one descriptor that can be written and read.
#pragma once
#include <stdint.h>
#define EFD_NONBLOCK 04000
#define EFD_CLOEXEC 02000000
#ifdef __cplusplus
extern "C"
#endif
int eventfd(unsigned int count, int flags);
