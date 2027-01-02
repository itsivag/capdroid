// pidfd_open is Linux's: asking for one fails, which Java gets as an ErrnoException.
#pragma once
#include <cerrno>
#include <sys/types.h>
inline int pidfd_open(pid_t, unsigned int) {
    errno = ENOSYS;
    return -1;
}
