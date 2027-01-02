// Signals with Linux's numbers and structures, setjmp
#define _GNU_SOURCE
#include <pthread.h>
#include <semaphore.h>
#include <setjmp.h>
#include <signal.h>
#include <stdlib.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <sys/time.h>
#include <sys/ucontext.h>
#include <sys/wait.h>
#include <unistd.h>
#include "check.h"

static volatile sig_atomic_t seen, code, same_thread;
static void* volatile address;
static pthread_t target;
static jmp_buf out;
static sigjmp_buf sig_out;
static char* page;

static void simple(int s) {
  seen = s;
  same_thread = pthread_equal(pthread_self(), target);
}
static void full(int s, siginfo_t* i, void* context) {
  seen = i->si_signo;
  code = i->si_code;
}
static void fix(int s, siginfo_t* i, void* context) {
  // make the page readable and writable, and the instruction runs again
  address = i->si_addr;
  ucontext_t* u = context;
  seen = s == SIGSEGV && u->uc_mcontext.pc != 0 && u->uc_mcontext.fault_address == (uint64_t)i->si_addr;
  mprotect(page, 16384, PROT_READ | PROT_WRITE);
}
static void skip(int s, siginfo_t* i, void* context) {
  ucontext_t* u = context;
  u->uc_mcontext.pc += 4;
  u->uc_mcontext.regs[0] = 77;
}
static void jump(int s) { siglongjmp(sig_out, s); }

static sem_t stopped;
static volatile int resume;
static void stop(int s) {
  sigset_t wait;
  sigfillset(&wait);
  sigdelset(&wait, SIGXCPU);
  sem_post(&stopped);
  sigsuspend(&wait);
}
static void go(int s) {}
static void* worker(void* a) {
  while (!resume) usleep(100);
  return 0;
}

static __attribute__((noinline)) void leave(int v) { longjmp(out, v); }

int test(void) {
  target = pthread_self();
  CHECK(sizeof(sigset_t) == 8);
  struct sigaction a = {0}, old;
  a.sa_handler = simple;
  CHECK(sigaction(SIGUSR1, &a, 0) == 0 && sigaction(SIGUSR1, 0, &old) == 0 && old.sa_handler == simple);
  CHECK(raise(SIGUSR1) == 0 && seen == SIGUSR1 && same_thread);
  CHECK(signal(SIGUSR2, simple) == SIG_DFL && kill(getpid(), SIGUSR2) == 0);
  while (seen != SIGUSR2) usleep(100);
  sigset_t set, before;
  sigemptyset(&set);
  sigaddset(&set, SIGUSR1);
  CHECK(sigprocmask(SIG_BLOCK, &set, &before) == 0 && !sigismember(&before, SIGUSR1));
  seen = 0;
  raise(SIGUSR1);
  sigset_t pend;
  CHECK(seen == 0 && sigpending(&pend) == 0 && sigismember(&pend, SIGUSR1));
  CHECK(sigprocmask(SIG_UNBLOCK, &set, 0) == 0 && seen == SIGUSR1);

  a.sa_sigaction = full;
  a.sa_flags = SA_SIGINFO;
  CHECK(sigaction(SIGUSR1, &a, 0) == 0 && raise(SIGUSR1) == 0 && seen == SIGUSR1);
  // real-time signals and Linux's own, which macOS does not have
  CHECK(SIGRTMIN >= 32 && SIGRTMIN < SIGRTMAX);
  CHECK(sigaction(SIGRTMIN + 1, &a, 0) == 0 && raise(SIGRTMIN + 1) == 0 && seen == SIGRTMIN + 1);
  CHECK(sigaction(SIGPWR, &a, 0) == 0 && raise(SIGPWR) == 0 && seen == SIGPWR);
  seen = 0;
  CHECK(syscall(SYS_tgkill, getpid(), gettid(), SIGRTMIN + 1) == 0 && seen == SIGRTMIN + 1);
  sigemptyset(&set);
  sigaddset(&set, SIGRTMIN + 1);
  CHECK(sigprocmask(SIG_BLOCK, &set, 0) == 0);
  seen = 0;
  raise(SIGRTMIN + 1);
  CHECK(seen == 0 && sigpending(&pend) == 0 && sigismember(&pend, SIGRTMIN + 1));
  CHECK(sigprocmask(SIG_UNBLOCK, &set, 0) == 0 && seen == SIGRTMIN + 1);

  // a garbage collector's way of stopping a thread
  a.sa_flags = 0;
  a.sa_handler = stop;
  sigfillset(&a.sa_mask);
  CHECK(sigaction(SIGPWR, &a, 0) == 0);
  a.sa_handler = go;
  CHECK(sigaction(SIGXCPU, &a, 0) == 0 && sem_init(&stopped, 0, 0) == 0);
  pthread_t t;
  pthread_create(&t, 0, worker, 0);
  for (int i = 0; i < 200; i++) {
    CHECK(pthread_kill(t, SIGPWR) == 0);
    while (sem_wait(&stopped) != 0) {}
    CHECK(pthread_kill(t, SIGXCPU) == 0);
    usleep(10);
  }
  resume = 1;
  CHECK(pthread_join(t, 0) == 0);
  sigemptyset(&a.sa_mask);

  // faults
  page = mmap(0, 16384, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  a.sa_sigaction = fix;
  a.sa_flags = SA_SIGINFO | SA_ONSTACK;
  stack_t stack = {.ss_sp = malloc(SIGSTKSZ), .ss_size = SIGSTKSZ}, was;
  CHECK(sigaltstack(&stack, 0) == 0 && sigaltstack(0, &was) == 0 && was.ss_sp == stack.ss_sp && was.ss_size == SIGSTKSZ);
  CHECK(sigaction(SIGSEGV, &a, 0) == 0 && sigaction(SIGBUS, &a, 0) == 0);
  seen = 0;
  page[5] = 3;
  CHECK(seen == 1 && address == page + 5 && page[5] == 3);
  a.sa_sigaction = skip;
  CHECK(sigaction(SIGSEGV, &a, 0) == 0 && sigaction(SIGBUS, &a, 0) == 0);
  mprotect(page, 16384, PROT_NONE);
  register long x0 __asm__("x0") = (long)page;
  __asm__ volatile("ldr x0, [x0]" : "+r"(x0));
  CHECK(x0 == 77);
  a.sa_flags = 0;
  a.sa_handler = jump;
  CHECK(sigaction(SIGSEGV, &a, 0) == 0 && sigaction(SIGBUS, &a, 0) == 0);
  for (volatile int i = 0; i < 3; i++) {
    int got = sigsetjmp(sig_out, 1);
    if (got == 0) {
      *(volatile char*)page = 1;
      CHECK(0);
    }
    CHECK(got == SIGSEGV || got == SIGBUS);
    stack_t after;
    CHECK(sigaltstack(0, &after) == 0 && !(after.ss_flags & SS_ONSTACK));
    CHECK(sigprocmask(SIG_BLOCK, 0, &before) == 0 && !sigismember(&before, got));
  }

  volatile int rounds = 0;
  volatile double keep = 1.5;
  register double held __asm__("d8") = 2.5;
  __asm__ volatile("" : "+w"(held));
  int r = setjmp(out);
  if (rounds++ == 0) {
    CHECK(r == 0);
    leave(5);
  }
  CHECK(r == 5 && rounds == 2 && keep == 1.5 && held == 2.5);
  if (_setjmp(out) == 0) _longjmp(out, 0);

  struct itimerval it = {{0, 0}, {0, 20000}};
  CHECK(signal(SIGALRM, simple) == SIG_DFL && setitimer(ITIMER_REAL, &it, 0) == 0);
  seen = 0;
  while (seen != SIGALRM) usleep(1000);
  int child = fork();
  if (child == 0) {
    signal(SIGUSR2, SIG_DFL);
    raise(SIGUSR2);
    _exit(1);
  }
  int status;
  CHECK(waitpid(child, &status, 0) == child && WIFSIGNALED(status) && WTERMSIG(status) == SIGUSR2);
  CHECK(!strcmp(strsignal(SIGSEGV), "Segmentation fault"));
  signal(SIGSEGV, SIG_DFL), signal(SIGBUS, SIG_DFL);
  return 0;
}
