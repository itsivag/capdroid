// The part of libbinder that Android writes anew for every kind of system (compare OS_non_android_linux.cpp). No tracing here.
#include <pthread.h>
#include "OS.h"

namespace android::binder::os {

void trace_begin(uint64_t, const char*) {}
void trace_end(uint64_t) {}
void trace_int(uint64_t, const char*, int32_t) {}
uint64_t get_trace_enabled_tags() { return 0; }
bool report_sysprop_change() { return false; }

uint64_t GetThreadId() {
    uint64_t id = 0;
    pthread_threadid_np(nullptr, &id);
    return id;
}

}  // namespace android::binder::os
