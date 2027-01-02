// Shared by the tests: CHECK says which line failed and makes test() return 1.
#include <errno.h>
#include <stdio.h>
#include <string.h>
#define CHECK(x)                                                                                        \
  do {                                                                                                  \
    if (!(x)) { printf("line %d: %s (errno %d: %s)\n", __LINE__, #x, errno, strerror(errno)); return 1; } \
  } while (0)
