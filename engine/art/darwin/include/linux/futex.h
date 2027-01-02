// Linux's futex calls that ART uses, on top of macOS's own wait on an address (14.4 and later). See ../../futex.cc.
#pragma once
#include <time.h>
enum { FUTEX_WAIT_PRIVATE = 1, FUTEX_WAKE_PRIVATE, FUTEX_REQUEUE_PRIVATE, FUTEX_WAIT_BITSET_PRIVATE };
#define FUTEX_CLOCK_REALTIME 256
#define FUTEX_BITSET_MATCH_ANY 0xffffffff
extern "C" int capdroid_futex(volatile int* address, int op, int value, const struct timespec* limit);
