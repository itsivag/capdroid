// The functions are in engine/crates/linux; engine/art/darwin/linux/compat.h declares them the same way.
#pragma once
#include <stdint.h>
#include <capdroid_epoll.h>
typedef union epoll_data { void* ptr; int fd; uint32_t u32; uint64_t u64; } epoll_data_t;
struct epoll_event { uint32_t events; epoll_data_t data; };
#ifdef __cplusplus
extern "C" {
#endif
int epoll_create1(int flags);
int epoll_ctl(int fd, int what, int of, struct epoll_event* event);
int epoll_wait(int fd, struct epoll_event* events, int max, int timeout);
#ifdef __cplusplus
}
#endif
