// printf and scanf, the checked forms, long double
#define _GNU_SOURCE
#include <ctype.h>
#include <float.h>
#include <inttypes.h>
#include <locale.h>
#include <math.h>
#include <stdarg.h>
#include <stdlib.h>
#include <unistd.h>
#include <wchar.h>
#include "check.h"

#define IS(expected, ...)                                                    \
  do {                                                                       \
    char got[256];                                                           \
    int n = snprintf(got, sizeof got, __VA_ARGS__);                          \
    if (strcmp(got, expected) || n != (int)strlen(expected)) {               \
      printf("line %d: \"%s\" instead of \"%s\"\n", __LINE__, got, expected); \
      return 1;                                                              \
    }                                                                        \
  } while (0)

static int through_list(char* to, size_t n, const char* f, ...) {
  va_list l;
  va_start(l, f);
  int r = vsnprintf(to, n, f, l);
  va_end(l);
  return r;
}

int test(void) {
  IS("42 -7 4294967295", "%d %i %u", 42, -7, -1);
  IS("123456789012 ffffffffffffffff 8000000000000000", "%ld %zx %" PRIx64, 123456789012L, (size_t)-1, INT64_MIN);
  IS("-1 255 -32768", "%hhd %hhu %hd", 255, -1, 32768);
  IS("  3.14|3.140000e+00|1e-10|0X1P+1", "%6.2f|%e|%g|%A", 3.14159, 3.14, 1e-10, 2.0);
  IS("[ab  ][  ab][a][(null)]", "[%-4s][%4s][%.1s][%s]", "ab", "ab", "ab", (char*)0);
  IS("x % 0x1234 +5  5 010 0xff", "%c %% %p %+d % d %#o %#x", 'x', (void*)0x1234, 5, 5, 8, 255);
  IS("   7|7   |007|3.14", "%*d|%*d|%.*d|%.*f", 4, 7, -4, 7, 3, 7, 2, 3.14159);
  IS("two one", "%2$s %1$s", "one", "two");
  IS("h\xc3\xa9 \xe2\x82\xac", "%ls %lc", L"hé", (wint_t)0x20ac);
  IS("1 2.5 3 4.5 5 6.5 7 8.5 9 10.5 11 12.5 13 14.5 15 16.5 17 18.5", "%d %.1f %d %.1f %d %.1f %d %.1f %d %.1f %d %.1f %d %.1f %d %.1f %d %.1f",
     1, 2.5, 3, 4.5, 5, 6.5, 7, 8.5, 9, 10.5, 11, 12.5, 13, 14.5, 15, 16.5, 17, 18.5);
  long double third = 1.0L / 3;
  IS("0.333333 1.50 2", "%Lf %.2Lf %d", third, 1.5L, 2);
  IS("1 2 3 4 5 6 7 8.0 9.0 10.0 11.0 12.0 13.0 14.0 15.0 16.0 17.0", "%d %d %d %d %d %d %d %.1Lf %.1Lf %.1Lf %.1Lf %.1Lf %.1Lf %.1Lf %.1Lf %.1Lf %.1Lf",
     1, 2, 3, 4, 5, 6, 7, 8.0L, 9.0L, 10.0L, 11.0L, 12.0L, 13.0L, 14.0L, 15.0L, 16.0L, 17.0L);
  errno = ENOENT;
  IS("No such file or directory", "%m");
  errno = EAGAIN;
  IS("Try again", "%m");
  CHECK(!strcmp(strerror(ECONNREFUSED), "Connection refused") && !strcmp(strerror(ENOTSUP), "Operation not supported on transport endpoint"));
  char small[4];
  CHECK(snprintf(small, sizeof small, "%d", 123456) == 6 && !strcmp(small, "123"));
  char big[64];
  CHECK(through_list(big, sizeof big, "%s=%d %.1f", "k", 3, 0.5) == 7 && !strcmp(big, "k=3 0.5"));
  CHECK(sprintf(big, "%05d", 42) == 5 && !strcmp(big, "00042"));
  char* made = 0;
  CHECK(asprintf(&made, "%s-%d", "made", 9) == 6 && !strcmp(made, "made-9"));
  free(made);
  CHECK(dprintf(1, "%s\n", "dprintf") == 8);
  CHECK(printf("%s %d %.3f\n", "printf", 1, 1.0 / 7) > 0 && fprintf(stdout, "%d\n", 2) == 2 && fflush(stdout) == 0);

  int a = 0, b = 0, n = 0;
  long long ll = 0;
  unsigned x = 0;
  float f = 0;
  double d = 0;
  long double ld = 0;
  char s[32], set[32], ch = 0;
  CHECK(sscanf("12 -34 ff 1.5 2.5 3.25 word abc] q 99", "%d %d %x %f %lf %Lf %s %[a-c] ] %c %lld%n", &a, &b, &x, &f, &d, &ld, s, set, &ch, &ll, &n) == 10);
  CHECK(a == 12 && b == -34 && x == 255 && f == 1.5f && d == 2.5 && ld == 3.25L && !strcmp(s, "word") && !strcmp(set, "abc") && ch == 'q' && ll == 99 && n > 30);
  CHECK(sscanf("1 2 3", "%*d %d", &a) == 1 && a == 2);

  wchar_t w[64];
  CHECK(swprintf(w, 64, L"%d %ls %s %.2f", 5, L"wide", "narrow", 2.0) == 18 && !wcscmp(w, L"5 wide narrow 2.00"));
  CHECK(swprintf(w, 3, L"%d", 12345) < 0);
  CHECK(swscanf(L"77 zz", L"%d %ls", &a, w) == 2 && a == 77 && !wcscmp(w, L"zz"));

  CHECK(strtold("2.5", 0) == 2.5L && sqrtl(2.25L) == 1.5L && powl(2, 10) == 1024 && fabsl(-third) == third && ldexpl(1.5L, 3) == 12);
  long double whole;
  CHECK(modfl(3.75L, &whole) == 0.75L && whole == 3 && llroundl(2.5L) == 3 && isnan((long double)NAN) && isinf((long double)INFINITY));
  CHECK(fpclassify(0.0) == FP_ZERO && fpclassify(1.0f) == FP_NORMAL && fpclassify(third) == FP_NORMAL && ilogb(0.0) == FP_ILOGB0 && ilogb(8.0) == 3);
  double si, co;
  sincos(0.0, &si, &co);
  CHECK(si == 0 && co == 1 && significand(12.0) == 1.5 && j0f(0) == 1);

  CHECK(setlocale(LC_ALL, "C.UTF-8") && MB_CUR_MAX == 4 && !setlocale(LC_ALL, "xx"));
  wchar_t wc;
  CHECK(mbrtowc(&wc, "\xe2\x82\xac", 3, 0) == 3 && wc == 0x20ac && wcstombs(s, L"é", sizeof s) == 2);
  CHECK(iswalpha(0xe9) && towupper(0xe9) == 0xc9 && isalpha('a') && !isalpha(0xe9) && toupper('q') == 'Q' && wcwidth(0x4e00) == 2);
  CHECK(!strcmp(localeconv()->decimal_point, ".") && localeconv()->frac_digits == CHAR_MAX);
  return 0;
}
