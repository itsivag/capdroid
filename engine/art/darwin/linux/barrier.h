// The barrier of POSIX's threads, which macOS leaves out. Only Android's tests need it.
#pragma once
#include <pthread.h>
#define PTHREAD_BARRIER_SERIAL_THREAD (-1)
struct pthread_barrier_t { pthread_mutex_t lock; pthread_cond_t moved; unsigned count, waiting, round; };
static inline int pthread_barrier_init(pthread_barrier_t* b, const void*, unsigned count) {
  b->count = count, b->waiting = 0, b->round = 0;
  pthread_mutex_init(&b->lock, nullptr);
  return pthread_cond_init(&b->moved, nullptr);
}
static inline int pthread_barrier_wait(pthread_barrier_t* b) {
  pthread_mutex_lock(&b->lock);
  unsigned round = b->round;
  bool last = ++b->waiting == b->count;
  if (last) {
    b->waiting = 0, b->round++;
    pthread_cond_broadcast(&b->moved);
  }
  while (!last && round == b->round) {
    pthread_cond_wait(&b->moved, &b->lock);
  }
  pthread_mutex_unlock(&b->lock);
  return last ? PTHREAD_BARRIER_SERIAL_THREAD : 0;
}
static inline int pthread_barrier_destroy(pthread_barrier_t* b) {
  pthread_mutex_destroy(&b->lock);
  return pthread_cond_destroy(&b->moved);
}
