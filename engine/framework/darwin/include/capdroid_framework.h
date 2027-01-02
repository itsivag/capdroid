// Included before every file of the native framework libraries, after ART's capdroid_darwin.h.
#pragma once
#ifndef __ASSEMBLER__
#include <errno.h>
#include <stdint.h>
#include <string.h>
#include <sys/types.h>
#include <unistd.h>
#ifndef TEMP_FAILURE_RETRY
#define TEMP_FAILURE_RETRY(e) ({ __typeof__(e) _r; do _r = (e); while (_r == -1 && errno == EINTR); _r; })
#endif
#define __INTRODUCED_IN(n)
// libutils' Compat.h declares these itself on macOS
#undef lseek64
#undef pread64
#undef pwrite64
#undef ftruncate64
typedef off_t loff_t;
#endif
