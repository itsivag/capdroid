// Binding, constructors, variables of a thread, the log, exact arithmetic
#include <android/log.h>
#include <errno.h>
#include <math.h>
#include <stdlib.h>
#include <string.h>
static int made;
__attribute__((constructor)) static void make(void) { made = 41; }
__thread int mine = 7;
__thread char room[100];
const char* const words[] = {"one", "two"};
int (*compare)(const char*, const char*) = strcmp;
int test(void) {
  if (made != 41) return 1;
  if (++mine != 8 || room[99]) return 2;
  char b[64];  // checked by the stack protector
  strcpy(b, words[1]);
  if (compare(b, "two")) return 3;
  if (fabs(pow(2, 0.5) - sqrt(2)) > 1e-12) return 4;
  errno = 0;
  strtol("99999999999999999999", 0, 10);
  if (errno != ERANGE) return 5;
  errno = 0;
  strtol("99999999999999999999", 0, 10);
  if (errno != ERANGE) return 6;
  __android_log_print(ANDROID_LOG_INFO, "test", "%d %s %5.2f|%-4s|%lld %1$d", 5, "text", 3.14159, "ab", 1LL << 40);
  return 0;
}
