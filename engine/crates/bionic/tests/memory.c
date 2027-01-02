// Memory and what old libraries name; dl functions
#define _GNU_SOURCE
#include <dlfcn.h>
#include <link.h>
#include <malloc.h>
#include <stdlib.h>
#include <sys/mman.h>
#include <unistd.h>
#include "check.h"

extern void* reallocarray(void*, size_t, size_t);  // declared from API 29 on

static int count(struct dl_phdr_info* i, size_t n, void* data) {
  if (strstr(i->dlpi_name, "libmemory.so")) ++*(int*)data;
  return 0;
}

int test(void) {
  void* p = memalign(4096, 100);
  CHECK(p && (uintptr_t)p % 4096 == 0 && malloc_usable_size(p) >= 100);
  free(p);
  CHECK(!reallocarray(0, (size_t)-1, 16) && errno == ENOMEM && mallinfo().uordblks > 0);
  char* m = mmap(0, 32768, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS | MAP_NORESERVE, -1, 0);
  CHECK(m != MAP_FAILED);
  m[0] = 1;
  m = mremap(m, 32768, 1 << 20, MREMAP_MAYMOVE);
  CHECK(m != MAP_FAILED && m[0] == 1 && (m[(1 << 20) - 1] = 2));
  CHECK(mprotect(m, 4096, PROT_READ) == 0 && madvise(m, 16384, MADV_HUGEPAGE) == 0 && msync(m, 16384, MS_SYNC) == 0 && munmap(m, 1 << 20) == 0);
  CHECK(mmap(0, 0, PROT_READ, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0) == MAP_FAILED);

  int found = 0;
  CHECK(dl_iterate_phdr(count, &found) == 0 && found == 1);
  Dl_info info;
  CHECK(dladdr((void*)test, &info) && strstr(info.dli_fname, "libmemory.so") && !strcmp(info.dli_sname, "test") && info.dli_saddr == (void*)test);
  CHECK(dlsym(RTLD_DEFAULT, "test") == (void*)test && dlsym(RTLD_DEFAULT, "strlen") && dlsym(RTLD_NEXT, "strlen"));
  void* c = dlopen("libc.so", RTLD_NOW);
  CHECK(c && dlsym(c, "pthread_create") && dlclose(c) == 0 && !dlsym(c, "nothing_of_this_name") && strstr(dlerror(), "nothing_of") && !dlerror());
  CHECK(!dlopen("libnone.so", RTLD_NOW) && strstr(dlerror(), "libnone.so"));
  CHECK(!dlopen("libbasic.so", RTLD_NOW | RTLD_NOLOAD));
  void* h = dlopen("libbasic.so", RTLD_NOW);
  if (!h) printf("%s\n", dlerror());
  CHECK(h && dlsym(h, "test") && dlsym(h, "test") != (void*)test && dlopen("libbasic.so", RTLD_NOW) == h);
  CHECK(dlopen(0, RTLD_NOW) && dlsym(dlopen(0, RTLD_NOW), "test"));
  extern int android_get_application_target_sdk_version(void);
  CHECK(android_get_application_target_sdk_version() > 20);
  return 0;
}
