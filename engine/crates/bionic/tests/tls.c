// Variables of a thread: emulated at API 26, ELF TLS from API 29; qsort, qsort_r, packed relocations
// flags: -Wl,--pack-dyn-relocs=android+relr -Wl,--use-android-relr-tags
#define _GNU_SOURCE
#include <pthread.h>
#include <stdlib.h>
#include "check.h"

__thread int counter = 100;
__thread char room[5000];
static __thread long hidden = 7;
extern __thread int weak_one __attribute__((weak));
static const char* words[] = {"delta", "alpha", "echo", "charlie", "bravo", "foxtrot", "golf", "hotel"};
static const char* const* pointers[] = {&words[0], &words[1], &words[2], &words[3], &words[4], &words[5], &words[6], &words[7]};

static int by_name(const void* a, const void* b) { return strcmp(*(const char* const*)a, *(const char* const*)b); }

static int in_order(const void* a, const void* b, void* sign) { return *(int*)sign * by_name(a, b); }
extern void qsort_r(void*, size_t, size_t, int (*)(const void*, const void*, void*), void*);  // declared from API 36 on

static void* other(void* a) {
  if (counter != 100 || hidden != 7 || room[4999]) return (void*)1;
  counter++, hidden++, room[4999] = 1;
  return (void*)0;
}

int test(void) {
  for (int i = 0; i < 8; i++) CHECK(*pointers[i] == words[i]);
  CHECK(counter == 100 && hidden == 7);
  counter = 5, hidden = 9;
  for (int i = 0; i < 20; i++) {
    pthread_t t;
    void* r;
    pthread_create(&t, 0, other, 0);
    pthread_join(t, &r);
    CHECK(!r);
  }
  CHECK(counter == 5 && hidden == 9);
  const char* sorted[8];
  memcpy(sorted, words, sizeof words);
  qsort(sorted, 8, sizeof *sorted, by_name);
  CHECK(!strcmp(sorted[0], "alpha") && !strcmp(sorted[7], "hotel"));
  CHECK(!strcmp(*(const char**)bsearch(&words[0], sorted, 8, sizeof *sorted, by_name), "delta"));
  int backwards = -1;
  qsort_r(sorted, 8, sizeof *sorted, in_order, &backwards);
  CHECK(!strcmp(sorted[0], "hotel") && !strcmp(sorted[7], "alpha"));
  return 0;
}
