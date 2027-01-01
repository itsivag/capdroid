// Threads that ask for a library while another one loads it get it once it is ready, not before.
#include "check.h"
#include <dlfcn.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdlib.h>
#include <string.h>

static atomic_int good, waiting, stop;

static int use(void *l) {
    char *(*demangle)(const char *, char *, size_t *, int *) = dlsym(l, "__cxa_demangle");
    char *name = demangle ? demangle("_ZN3one3twoEv", 0, 0, 0) : 0;
    int ok = name && !strcmp(name, "one::two()");
    free(name);
    return ok;
}

static void *asks(void *arg) {
    void *l = 0;
    waiting++;
    while (!l && !stop) l = dlopen("libc++_shared.so", RTLD_NOW | RTLD_NOLOAD);
    if (l && use(l)) good++;
    return 0;
}

int test(void) {
    pthread_t all[4];
    for (int i = 0; i < 4; i++) pthread_create(&all[i], 0, asks, 0);
    while (waiting < 4) { }
    void *l = dlopen("libc++_shared.so", RTLD_NOW);
    CHECK(l && use(l));
    for (int i = 0; i < 4; i++) pthread_join(all[i], 0);
    CHECK(good == 4);
    return 0;
}
