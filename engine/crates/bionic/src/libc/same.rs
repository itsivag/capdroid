//! Functions of Android's C library that macOS has with the same arguments, the same results and the same meaning.

pub static NAMES: &[&str] = &[
    // memory and text
    "malloc", "calloc", "realloc", "free", "posix_memalign", "memcpy", "memmove", "memset", "memcmp", "memchr", "memmem", "memccpy",
    "strlen", "strnlen", "strcmp", "strncmp", "strcasecmp", "strncasecmp", "strcpy", "strncpy", "strcat", "strncat", "strchr", "strrchr", "strstr",
    "strcasestr", "strdup", "strndup", "strpbrk", "strspn", "strcspn", "strtok_r", "strtok", "strsep", "strlcpy", "strlcat", "stpcpy", "stpncpy",
    // numbers
    "atoi", "atol", "atoll", "atof", "strtol", "strtoul", "strtoll", "strtoull", "strtod", "strtof", "qsort", "bsearch", "abs", "labs",
    // floating point
    "sin", "cos", "tan", "asin", "acos", "atan", "atan2", "sinh", "cosh", "tanh", "asinh", "acosh", "atanh", "exp", "exp2", "expm1", "log", "log2",
    "log10", "log1p", "pow", "sqrt", "cbrt", "hypot", "ceil", "floor", "trunc", "round", "rint", "nearbyint", "lround", "llround", "lrint", "llrint",
    "fmod", "remainder", "fmin", "fmax", "fma", "ldexp", "frexp", "modf", "scalbn", "logb", "erf", "erfc", "tgamma", "lgamma",
    "sinf", "cosf", "tanf", "asinf", "acosf", "atanf", "atan2f", "sinhf", "coshf", "tanhf", "expf", "exp2f", "expm1f", "logf", "log2f", "log10f",
    "log1pf", "powf", "sqrtf", "cbrtf", "hypotf", "ceilf", "floorf", "truncf", "roundf", "rintf", "nearbyintf", "lroundf", "llroundf", "lrintf",
    "llrintf", "fmodf", "remainderf", "fminf", "fmaxf", "fmaf", "ldexpf", "frexpf", "modff", "scalbnf", "logbf",
    "acoshf", "asinhf", "atanhf", "erff", "erfcf", "lgammaf", "tgammaf", "timespec_get", "getloadavg", "munlockall", "ttyname", "ttyname_r", "getlogin_r", "j0", "j1", "jn", "y0", "y1", "yn", "lgamma_r", "lgammaf_r", "signgam", "copysign", "copysignf", "fabs", "fabsf", "fdim", "fdimf", "nan", "nanf",
    "nextafter", "nextafterf", "remquo", "remquof", "scalbln", "scalblnf",
    // complex numbers
    "cabs", "cabsf", "cacos", "cacosf", "cacosh", "cacoshf", "carg", "cargf", "casin", "casinf", "casinh", "casinhf", "catan", "catanf",
    "catanh", "catanhf", "ccos", "ccosf", "ccosh", "ccoshf", "cexp", "cexpf", "cimag", "cimagf", "clog", "clogf", "conj", "conjf", "cpow",
    "cpowf", "cproj", "cprojf", "creal", "crealf", "csin", "csinf", "csinh", "csinhf", "csqrt", "csqrtf", "ctan", "ctanf", "ctanh", "ctanhf",
    // memory and text again
    "mempcpy", "strchrnul", "memset_explicit", "ffs", "ffsl", "ffsll", "swab", "strcoll", "strxfrm", "strptime", "strptime_l", "getsubopt",
    "basename", "dirname", "fnmatch", "regcomp", "regerror", "regexec", "regfree",
    // numbers again
    "llabs", "div", "ldiv", "lldiv", "imaxabs", "imaxdiv", "strtoimax", "strtoumax", "rand", "rand_r", "srand", "random",
    "srandom", "initstate", "setstate", "drand48", "erand48", "lrand48", "nrand48", "mrand48", "jrand48", "srand48", "seed48", "lcong48",
    "arc4random", "arc4random_buf", "arc4random_uniform", "htonl", "htons", "ntohl", "ntohs",
    // searching
    "lfind", "lsearch", "tsearch", "tfind", "tdelete", "twalk", "hcreate", "hsearch", "hdestroy", "insque", "remque",
    // wide characters
    "wcpcpy", "wcpncpy", "wcscat", "wcschr", "wcscmp", "wcscoll", "wcscpy", "wcscspn", "wcsdup", "wcsftime", "wcslcat", "wcslcpy", "wcslen",
    "wcsncat", "wcsncmp", "wcsncpy", "wcsnlen", "wcspbrk", "wcsrchr", "wcsspn", "wcsstr", "wcstod", "wcstof", "wcstoimax", "wcstok", "wcstol",
    "wcstoll", "wcstoul", "wcstoull", "wcstoumax", "wcsxfrm", "wmemchr", "wmemcmp", "wmemcpy", "wmemmove", "wmemset", "wmempcpy",
    // environment, streams of memory, dates
    "getenv", "setenv", "unsetenv", "putenv", "asctime", "asctime_r", "ctime", "ctime_r", "gmtime", "gmtime_r", "localtime", "localtime_r",
    "mktime", "timegm", "timelocal", "difftime", "time", "times", "clock", "daylight", "tzname", "getopt", "getopt_long", "getopt_long_only",
    "optarg", "opterr", "optind", "optopt", "optreset", "fmemopen", "open_memstream", "funopen", "tmpfile", "tmpnam", "tempnam", "ctermid",
    "getchar", "putchar", "puts", "gets", "getchar_unlocked", "putchar_unlocked",
    // these set no error number that differs
    "getpid", "getpgrp", "getgroups", "umask", "sched_yield", "aligned_alloc", "if_nametoindex", "if_indextoname", "if_nameindex", "if_freenameindex", "inet_addr", "inet_aton", "inet_ntoa",
    "inet_network", "inet_lnaof", "inet_netof", "inet_makeaddr", "ether_aton", "ether_ntoa", "herror", "hstrerror", "getservbyname",
    "getservbyport", "getservent", "setservent", "endservent", "getprotobyname", "getprotobynumber", "getprotoent", "setprotoent",
    "endprotoent", "in6addr_any", "in6addr_loopback",
];
