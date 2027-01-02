// ART's locks sleep and wake with Linux's futex. macOS has the same under another name since 14.4.
#include <errno.h>
#include <limits.h>
#include <linux/futex.h>
#include <os/clock.h>
#include <os/os_sync_wait_on_address.h>

#pragma clang diagnostic ignored "-Wunguarded-availability-new"

int capdroid_futex(volatile int* address, int op, int value, const struct timespec* limit) {
  void* at = const_cast<int*>(address);
  switch (op & ~FUTEX_CLOCK_REALTIME) {
    case FUTEX_WAIT_PRIVATE:
    case FUTEX_WAIT_BITSET_PRIVATE: {
      int64_t ns = -1;
      if (limit) {
        ns = limit->tv_sec * 1000000000LL + limit->tv_nsec;
        if (op & FUTEX_CLOCK_REALTIME) {  // a time of day, not a duration
          timespec now;
          clock_gettime(CLOCK_REALTIME, &now);
          ns -= now.tv_sec * 1000000000LL + now.tv_nsec;
        }
        if (ns <= 0) { errno = ETIMEDOUT; return -1; }
      }
      // Linux says at once when the value is another one. macOS returns as if it had been woken: the callers look again either way
      int got = ns < 0 ? os_sync_wait_on_address(at, static_cast<uint32_t>(value), 4, OS_SYNC_WAIT_ON_ADDRESS_NONE)
                       : os_sync_wait_on_address_with_timeout(at, static_cast<uint32_t>(value), 4, OS_SYNC_WAIT_ON_ADDRESS_NONE,
                                                              OS_CLOCK_MACH_ABSOLUTE_TIME, ns);
      if (got >= 0) return 0;
      if (errno == EFAULT) errno = EINTR;  // the page was being taken away for a moment: again
      return -1;
    }
    case FUTEX_WAKE_PRIVATE:
      if (value == 1) return os_sync_wake_by_address_any(at, 4, OS_SYNC_WAKE_BY_ADDRESS_NONE) == 0;
      [[fallthrough]];
    case FUTEX_REQUEUE_PRIVATE:  // there is no way to move sleepers to another address, so they all wake and take their turn
      return os_sync_wake_by_address_all(at, 4, OS_SYNC_WAKE_BY_ADDRESS_NONE) == 0;
  }
  errno = ENOSYS;
  return -1;
}
