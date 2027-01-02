// How long the things take that libraries do all the time
#include <pthread.h>
#include <time.h>
#include "check.h"

static double now(void) {
  struct timespec t;
  clock_gettime(CLOCK_MONOTONIC, &t);
  return t.tv_sec * 1e9 + t.tv_nsec;
}

int test(void) {
  enum { N = 10000 };
  pthread_mutex_t m = PTHREAD_MUTEX_INITIALIZER;
  volatile long sum = 0;
  char b[32];
  // the best of many short rounds: the machine may be busy with other things
  double locked = 1e9, printed = 1e9;
  for (int round = 0; round < 100; round++) {
    double start = now();
    for (int i = 0; i < N; i++) pthread_mutex_lock(&m), sum++, pthread_mutex_unlock(&m);
    double middle = now();
    for (int i = 0; i < N; i++) snprintf(b, sizeof b, "%d", i);
    double each = (middle - start) / N, other = (now() - middle) / N;
    if (each < locked) locked = each;
    if (other < printed) printed = other;
  }
  printf("mutex lock+unlock %.1f ns, snprintf(\"%%d\") %.1f ns\n", locked, printed);
  // Meant are 15 and 300 ns, which the line above shows on an idle machine; a busy one is slower, so only far off is a failure.
  CHECK(locked < 100 && printed < 2000);
  return 0;
}
