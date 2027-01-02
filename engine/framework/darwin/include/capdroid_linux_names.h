// For what is written for Linux: engine/art/darwin/linux/compat.h, the numbers of epoll, and libutils' own way with the *64 names.
#pragma once
#ifndef __ASSEMBLER__
#include "../../../art/darwin/linux/compat.h"
#include <capdroid_epoll.h>
#undef mmap64
#undef lseek64
#endif
