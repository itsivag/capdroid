// Reading logs back (android.util.EventLog.readEvents): there is no logd that keeps them, so opening a reader fails.
#include <log/log_read.h>

#include <cerrno>

extern "C" {
struct logger_list* android_logger_list_alloc(int, unsigned int, pid_t) {
    errno = ENOSYS;
    return nullptr;
}
struct logger_list* android_logger_list_alloc_time(int, log_time, pid_t) {
    errno = ENOSYS;
    return nullptr;
}
struct logger* android_logger_open(struct logger_list*, log_id_t) { return nullptr; }
int android_logger_list_read(struct logger_list*, struct log_msg*) { return -ENOSYS; }
void android_logger_list_free(struct logger_list*) {}
}
