// See include/sys/eventfd.h. A reader gets the writes one by one and not their sum, which Looper does not mind: it wakes once more.
#include <sys/eventfd.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <sys/stat.h>
#include <unistd.h>

extern "C" int eventfd(unsigned int count, int flags) {
    char folder[1024];
    const char* temp = getenv("TMPDIR");
    snprintf(folder, sizeof(folder), "%s/eventfd.XXXXXX", temp != nullptr ? temp : "/tmp");
    if (mkdtemp(folder) == nullptr) return -1;
    char path[1100];
    snprintf(path, sizeof(path), "%s/e", folder);
    int fd = -1;
    if (mkfifo(path, 0600) == 0) {
        fd = open(path, O_RDWR | ((flags & EFD_NONBLOCK) ? O_NONBLOCK : 0) | ((flags & EFD_CLOEXEC) ? O_CLOEXEC : 0));
        unlink(path);
    }
    rmdir(folder);
    if (fd >= 0 && count != 0) {
        uint64_t value = count;
        write(fd, &value, sizeof(value));
    }
    return fd;
}
