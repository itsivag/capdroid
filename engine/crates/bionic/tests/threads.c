// Threads, mutexes under contention, conditions, timed waits, keys, clocks
#define _GNU_SOURCE
#include <pthread.h>
#include <sched.h>
#include <semaphore.h>
#include <stdatomic.h>
#include <stdlib.h>
#include <sys/prctl.h>
#include <sys/syscall.h>
#include <linux/futex.h>
#include <threads.h>
#include <time.h>
#include <unistd.h>
#include "check.h"

static pthread_mutex_t plain = PTHREAD_MUTEX_INITIALIZER, again = PTHREAD_RECURSIVE_MUTEX_INITIALIZER_NP, checked = PTHREAD_ERRORCHECK_MUTEX_INITIALIZER_NP;
static pthread_rwlock_t both = PTHREAD_RWLOCK_INITIALIZER;
static pthread_cond_t cond = PTHREAD_COND_INITIALIZER;
static pthread_spinlock_t spin;
static pthread_barrier_t barrier;
static pthread_once_t once = PTHREAD_ONCE_INIT;
static sem_t sem;
static long total, recursive_total, written, spun, turns;
static int made, serial, destroyed;
static pthread_key_t key;

static void make(void) { usleep(1000); made++; }
static void destroy(void* v) { if (v == (void*)7) destroyed++; }

static void* work(void* arg) {
  pthread_once(&once, make);
  if (made != 1) return 0;
  if (pthread_barrier_wait(&barrier) == PTHREAD_BARRIER_SERIAL_THREAD) __atomic_add_fetch(&serial, 1, __ATOMIC_SEQ_CST);
  pthread_setspecific(key, (void*)7);
  for (int i = 0; i < 20000; i++) {
    pthread_mutex_lock(&plain), total++, pthread_mutex_unlock(&plain);
    pthread_mutex_lock(&again), pthread_mutex_lock(&again), recursive_total++, pthread_mutex_unlock(&again), pthread_mutex_unlock(&again);
    pthread_spin_lock(&spin), spun++, pthread_spin_unlock(&spin);
    if (i % 16 == 0) {
      pthread_rwlock_wrlock(&both), written++, pthread_rwlock_unlock(&both);
    } else {
      pthread_rwlock_rdlock(&both);
      volatile long v = written;
      (void)v;
      pthread_rwlock_unlock(&both);
    }
  }
  sem_post(&sem);
  return arg;
}

static void* take_turns(void* arg) {
  long me = (long)arg;
  for (int i = 0; i < 500; i++) {
    pthread_mutex_lock(&plain);
    while (turns % 4 != me) pthread_cond_wait(&cond, &plain);
    turns++;
    pthread_cond_broadcast(&cond);
    pthread_mutex_unlock(&plain);
  }
  return 0;
}

static struct timespec after(clockid_t clock, long ms) {
  struct timespec t;
  clock_gettime(clock, &t);
  t.tv_nsec += ms * 1000000;
  t.tv_sec += t.tv_nsec / 1000000000;
  t.tv_nsec %= 1000000000;
  return t;
}
static long since(struct timespec a) {
  struct timespec b;
  clock_gettime(CLOCK_MONOTONIC, &b);
  return (b.tv_sec - a.tv_sec) * 1000 + (b.tv_nsec - a.tv_nsec) / 1000000;
}

static void* held(void* arg) {
  // the lock is another's
  struct timespec start = after(CLOCK_MONOTONIC, 0), until = after(CLOCK_REALTIME, 30);
  long bad = pthread_mutex_trylock(&plain) != EBUSY || pthread_mutex_timedlock(&plain, &until) != ETIMEDOUT || since(start) < 25;
  bad |= pthread_mutex_unlock(&checked) != EPERM || pthread_mutex_unlock(&again) != EPERM || pthread_mutex_trylock(&again) != EBUSY;
  until = after(CLOCK_REALTIME, 10);
  bad |= pthread_rwlock_tryrdlock(&both) != EBUSY || pthread_rwlock_timedwrlock(&both, &until) != ETIMEDOUT;
  return (void*)bad;
}

static int c11(void* a) { return *(int*)a + 1; }
static void* gettid_of(void* a) { return (void*)(long)gettid(); }

int test(void) {
  CHECK(sizeof(pthread_mutex_t) == 40 && sizeof(pthread_cond_t) == 48 && sizeof(pthread_rwlock_t) == 56);
  pthread_spin_init(&spin, 0);
  CHECK(sem_init(&sem, 0, 0) == 0 && pthread_key_create(&key, destroy) == 0 && pthread_barrier_init(&barrier, 0, 8) == 0);
  pthread_t t[8];
  for (long i = 0; i < 8; i++) CHECK(pthread_create(&t[i], 0, work, (void*)(i + 100)) == 0);
  for (long i = 0; i < 8; i++) {
    void* r;
    CHECK(pthread_join(t[i], &r) == 0 && r == (void*)(i + 100));
  }
  CHECK(total == 160000 && recursive_total == 160000 && spun == 160000 && written == 8 * 1250 && made == 1 && serial == 1 && destroyed == 8);
  int v;
  CHECK(sem_getvalue(&sem, &v) == 0 && v == 8);
  for (int i = 0; i < 8; i++) CHECK(sem_trywait(&sem) == 0);
  CHECK(sem_trywait(&sem) == -1 && errno == EAGAIN);
  for (long i = 0; i < 4; i++) pthread_create(&t[i], 0, take_turns, (void*)i);
  for (int i = 0; i < 4; i++) pthread_join(t[i], 0);
  CHECK(turns == 2000);

  struct timespec start = after(CLOCK_MONOTONIC, 0), until = after(CLOCK_REALTIME, 40);
  CHECK(sem_timedwait(&sem, &until) == -1 && errno == ETIMEDOUT && since(start) >= 35 && since(start) < 500);
  until = after(CLOCK_REALTIME, 30), start = after(CLOCK_MONOTONIC, 0);
  CHECK(pthread_mutex_lock(&plain) == 0 && pthread_cond_timedwait(&cond, &plain, &until) == ETIMEDOUT && since(start) >= 25);
  pthread_condattr_t ca;
  pthread_condattr_init(&ca);
  CHECK(pthread_condattr_setclock(&ca, CLOCK_MONOTONIC) == 0);
  pthread_cond_t mono;
  pthread_cond_init(&mono, &ca);
  until = after(CLOCK_MONOTONIC, 30), start = after(CLOCK_MONOTONIC, 0);
  CHECK(pthread_cond_timedwait(&mono, &plain, &until) == ETIMEDOUT && since(start) >= 25 && since(start) < 500);
  CHECK(pthread_mutex_lock(&again) == 0 && pthread_mutex_lock(&checked) == 0 && pthread_mutex_lock(&checked) == EDEADLK);
  CHECK(pthread_rwlock_wrlock(&both) == 0 && pthread_rwlock_rdlock(&both) == EDEADLK);
  void* bad;
  pthread_create(&t[0], 0, held, 0);
  CHECK(pthread_join(t[0], &bad) == 0 && !bad);
  CHECK(pthread_mutex_unlock(&plain) == 0 && pthread_mutex_unlock(&checked) == 0 && pthread_mutex_unlock(&again) == 0 && pthread_rwlock_unlock(&both) == 0);
  CHECK(pthread_mutex_destroy(&plain) == 0);

  pthread_attr_t a;
  CHECK(pthread_attr_init(&a) == 0 && pthread_attr_setstacksize(&a, 2 << 20) == 0 && pthread_getattr_np(pthread_self(), &a) == 0);
  void* base;
  size_t size;
  int local;
  CHECK(pthread_attr_getstack(&a, &base, &size) == 0 && (char*)&local > (char*)base && (char*)&local < (char*)base + size);
  char name[32];
  CHECK(pthread_setname_np(pthread_self(), "named-thread") == 0 && pthread_getname_np(pthread_self(), name, 32) == 0 && !strcmp(name, "named-thread"));
  CHECK(prctl(PR_SET_NAME, "by-prctl") == 0 && prctl(PR_GET_NAME, name) == 0 && !strcmp(name, "by-prctl"));
  CHECK(pthread_setname_np(pthread_self(), "a name that is too long for Linux") == ERANGE);
  void* other;
  pthread_create(&t[0], 0, gettid_of, 0);
  pthread_join(t[0], &other);
  CHECK(gettid() > 0 && (long)other != gettid() && syscall(SYS_gettid) == gettid() && pthread_gettid_np(pthread_self()) == gettid());

  int word = 1;
  CHECK(syscall(SYS_futex, &word, FUTEX_WAIT_PRIVATE, 2, 0, 0, 0) == -1 && errno == EAGAIN);
  struct timespec short_time = {0, 20000000};
  CHECK(syscall(SYS_futex, &word, FUTEX_WAIT_PRIVATE, 1, &short_time, 0, 0) == -1 && errno == ETIMEDOUT);
  CHECK(syscall(SYS_futex, &word, FUTEX_WAKE_PRIVATE, 1, 0, 0, 0) == 0);
  CHECK(syscall(9999) == -1 && errno == ENOSYS);

  thrd_t c;
  int in = 41, out;
  CHECK(thrd_create(&c, c11, &in) == thrd_success && thrd_join(c, &out) == thrd_success && out == 42);

  cpu_set_t cpus;
  CHECK(sched_getaffinity(0, sizeof cpus, &cpus) == 0 && CPU_COUNT(&cpus) == sysconf(_SC_NPROCESSORS_ONLN) && sched_getcpu() >= 0 && sched_yield() == 0);
  clockid_t clocks[] = {CLOCK_REALTIME, CLOCK_MONOTONIC, CLOCK_PROCESS_CPUTIME_ID, CLOCK_THREAD_CPUTIME_ID, CLOCK_MONOTONIC_RAW, CLOCK_REALTIME_COARSE, CLOCK_MONOTONIC_COARSE, CLOCK_BOOTTIME};
  for (int i = 0; i < 8; i++) {
    struct timespec x, y, res;
    CHECK(clock_gettime(clocks[i], &x) == 0 && clock_getres(clocks[i], &res) == 0 && clock_gettime(clocks[i], &y) == 0);
    CHECK(y.tv_sec > x.tv_sec || (y.tv_sec == x.tv_sec && y.tv_nsec >= x.tv_nsec));
  }
  start = after(CLOCK_MONOTONIC, 0), until = after(CLOCK_MONOTONIC, 30);
  CHECK(clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &until, 0) == 0 && since(start) >= 25);
  CHECK(clock_gettime(99, &until) == -1 && errno == EINVAL);
  struct timeval tv = {-1, -1};
  CHECK(gettimeofday(&tv, 0) == 0 && tv.tv_usec >= 0 && tv.tv_usec < 1000000 && llabs(tv.tv_sec - time(0)) < 2);
  struct tm tm = {0};
  time_t day = 86400 * 365;
  char date[64];
  CHECK(gmtime_r(&day, &tm) && tm.tm_year == 71 && strftime(date, 64, "%Y-%m-%d %H:%M:%S %P %%P", &tm) && !strcmp(date, "1971-01-01 00:00:00 am %P"));
  CHECK(timegm(&tm) == day && strptime("2024-03-05", "%Y-%m-%d", &tm) && tm.tm_mon == 2);
  return 0;
}
