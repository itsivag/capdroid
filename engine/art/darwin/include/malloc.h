// What dex2oat reports about its memory: glibc's mallinfo by way of macOS's numbers.
#pragma once
#include <malloc/malloc.h>
struct mallinfo { size_t arena, ordblks, uordblks, fordblks; };
static inline struct mallinfo mallinfo(void) {
  malloc_statistics_t all;
  malloc_zone_statistics(0, &all);
  struct mallinfo info = {all.size_allocated, all.blocks_in_use, all.size_in_use, all.size_allocated - all.size_in_use};
  return info;
}
