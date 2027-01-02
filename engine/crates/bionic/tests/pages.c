// A library made for pages of 4 KB: code and variables share one of macOS's 16 KB pages
// flags: -Wl,-z,max-page-size=4096 -Wl,-z,norelro
#include <pthread.h>
#include "check.h"

volatile long values[64] = {1, 2, 3};
long more[8];
static __attribute__((noinline)) long add(long i) {
  values[i % 64] += i;
  more[i % 8] += 1;
  return values[i % 64];
}
static void* work(void* a) {
  for (long i = 0; i < 200; i++) add(i);
  return 0;
}

int test(void) {
  CHECK(add(0) == 1 && add(1) == 3);
  pthread_t t[4];
  for (int i = 0; i < 4; i++) pthread_create(&t[i], 0, work, 0);
  for (int i = 0; i < 4; i++) pthread_join(t[i], 0);
  CHECK(more[0] >= 1);
  return 0;
}
