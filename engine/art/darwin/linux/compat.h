// Included before every file of the native half of Java's core library: what it uses of Linux and macOS spells differently or does not
// have. Numbers given here are Linux's: they reach Java as constants, and a call with one of them fails with ENOSYS or EINVAL.
// Java's numbers are Linux's everywhere: engine/crates/linux turns them into macOS's and back, with the functions declared here.
#pragma once
#include <arpa/inet.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <mach/mach.h>
#include <net/if.h>
#include <netinet/in.h>
#include <pthread.h>
#include <signal.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/statvfs.h>
#include <sys/ucred.h>
#include <sys/un.h>
#include <sys/xattr.h>
#include <unistd.h>

#define __force
#define stat64 stat
#define fstat64 fstat
#define lstat64 lstat
#define fstatat64 fstatat
#define statvfs64 statvfs
#define fstatvfs64 fstatvfs
#define dirent64 dirent
#define readdir64 readdir
#define flock64 flock
#define openat64 openat
#define mmap64 mmap
#define F_GETLK64 F_GETLK
#define F_SETLK64 F_SETLK
#define F_SETLKW64 F_SETLKW
#define st_atim st_atimespec
#define st_mtim st_mtimespec
#define st_ctim st_ctimespec
#define environ (*_NSGetEnviron())
#include <crt_externs.h>

#ifndef TEMP_FAILURE_RETRY
#define TEMP_FAILURE_RETRY(e) ({ __typeof__(e) _r; do _r = (e); while (_r == -1 && errno == EINTR); _r; })
#endif
#define SIGRTMIN 32
#define SIGRTMAX (SIGIO + 2)  // macOS has no real-time signals: the "SIGRTMAX - 2" that wakes a blocked thread is SIGIO here

#define SO_DOMAIN 39
#undef SO_LINGER
#define SO_LINGER SO_LINGER_SEC  // Linux's counts seconds
#define SO_BINDTODEVICE 25
#define SO_PASSCRED 16
#define SO_PEERCRED 17
#define MSG_NOSIGNAL 0      // the runtime ignores SIGPIPE
#define MSG_CMSG_CLOEXEC 0
#define SOCK_CLOEXEC 02000000
#define SOCK_NONBLOCK 04000
#define IPV6_ADD_MEMBERSHIP IPV6_JOIN_GROUP
#define IPV6_DROP_MEMBERSHIP IPV6_LEAVE_GROUP
#define EPOLL_CLOEXEC 02000000

// ---- types
#ifndef __ASSEMBLER__
#include <stdint.h>
#include <stdio.h>
#define AF_NETLINK 16
#define AF_PACKET 17
struct sockaddr_nl { sa_family_t nl_family; unsigned short nl_pad; uint32_t nl_pid, nl_groups; };
struct sockaddr_ll { sa_family_t sll_family; uint16_t sll_protocol; int32_t sll_ifindex; uint16_t sll_hatype; uint8_t sll_pkttype, sll_halen, sll_addr[8]; };
struct capdroid_ucred { pid_t pid; uid_t uid; gid_t gid; };
#define ucred capdroid_ucred
typedef struct __user_cap_header_struct { uint32_t version; int pid; } *cap_user_header_t;
typedef struct __user_cap_data_struct { uint32_t effective, permitted, inheritable; } *cap_user_data_t;
#define _LINUX_CAPABILITY_VERSION_3 0x20080522
#define _LINUX_CAPABILITY_U32S_3 2
struct mntent { char *mnt_fsname, *mnt_dir, *mnt_type, *mnt_opts; int mnt_freq, mnt_passno; };
struct inotify_event { int wd; uint32_t mask, cookie, len; char name[0]; };
typedef union { void* ptr; int fd; uint32_t u32; uint64_t u64; } epoll_data_t;
struct epoll_event { uint32_t events; epoll_data_t data; };
#ifdef __cplusplus
extern "C" {
#endif
FILE* setmntent(const char* path, const char* mode);
struct mntent* getmntent_r(FILE* f, struct mntent* entry, char* buffer, int length);
int endmntent(FILE* f);
int inotify_init(void);
int inotify_add_watch(int fd, const char* path, uint32_t mask);
int inotify_rm_watch(int fd, int watch);
int epoll_create1(int flags);
int epoll_ctl(int fd, int what, int of, struct epoll_event* event);
int epoll_wait(int fd, struct epoll_event* events, int max, int timeout);
// The functions from here on are in engine/crates/linux.
int capdroid_open(const char* path, int flags, unsigned mode);  // knows /proc/self
int capdroid_open_java(const char* path, int flags, unsigned mode);  // Java's flags are Linux's numbers
int capdroid_openat_java(int folder, const char* path, int flags, unsigned mode);
char* capdroid_realpath(const char* path, char* resolved);
int capdroid_socket(int domain, int type, int protocol);
int capdroid_socketpair(int domain, int type, int protocol, int fds[2]);
// numbers.rs
int capdroid_errno_to_linux(int error);
int capdroid_errno_from_linux(int error);
int capdroid_signal_from_linux(int signal);
int capdroid_signal_to_linux(int signal);
int capdroid_wait_status_to_linux(int status);
int capdroid_wait_options_from_linux(int options);
int capdroid_family_from_linux(int family);
int capdroid_socket_option(int* level, int* name);
int capdroid_message_flags_from_linux(int flags);
int capdroid_message_flags_to_linux(int flags);
int capdroid_interface_flags_to_linux(int flags);
int capdroid_xattr_flags_from_linux(int flags);
int capdroid_resource_from_linux(int resource);
int capdroid_linux_constant(const char* name, int value);
long capdroid_java_sysconf(int name);
int capdroid_java_socket(int domain, int type, int protocol);
int capdroid_java_socketpair(int domain, int type, int protocol, int fds[2]);
int capdroid_java_setsockopt(int fd, int level, int name, const void* value, socklen_t length);
int capdroid_java_getsockopt(int fd, int level, int name, void* value, socklen_t* length);
int capdroid_java_bind(int fd, const struct sockaddr* to, socklen_t length);
int capdroid_java_connect(int fd, const struct sockaddr* to, socklen_t length);
ssize_t capdroid_java_sendto(int fd, const void* from, size_t n, int flags, const struct sockaddr* to, socklen_t length);
ssize_t capdroid_java_recvfrom(int fd, void* to, size_t n, int flags, struct sockaddr* from, socklen_t* length);
size_t capdroid_unix_name(const char* path, size_t length, char* to, size_t room);
struct pollfd;
int capdroid_java_poll(struct pollfd* fds, unsigned n, int milliseconds);
int capdroid_java_fcntl(int fd, int command, int argument);
void* capdroid_java_mmap(void* at, size_t length, int protection, int flags, int fd, off_t offset);
int capdroid_java_msync(void* at, size_t length, int flags);
int capdroid_java_madvise(void* at, size_t length, int advice);
int capdroid_java_ioctl(int fd, int command, void* argument);
int accept4(int fd, struct sockaddr* address, socklen_t* length, int flags);
int pipe2(int fds[2], int flags);
int dup3(int from, int to, int flags);
ssize_t capdroid_sendfile(int to, int from, off_t* offset, size_t count);
ssize_t splice(int from, off_t* at, int to, off_t* to_at, size_t count, unsigned flags);
int posix_fallocate64(int fd, off_t offset, off_t length);
int memfd_create(const char* name, unsigned flags);
int capdroid_prctl(int what, uintptr_t argument);
int capdroid_gettid(void);  // in darwin/threads.cc
int capget(cap_user_header_t header, cap_user_data_t data);
int capset(cap_user_header_t header, const cap_user_data_t data);
#ifdef __cplusplus
}
#endif
#endif

#define open64(path, flags, ...) capdroid_open(path, flags, (0, ##__VA_ARGS__))
#define realpath(path, resolved) capdroid_realpath(path, resolved)
#define socket(domain, type, protocol) capdroid_socket(domain, type, protocol)
#define socketpair(domain, type, protocol, fds) capdroid_socketpair(domain, type, protocol, fds)
#define sendfile64(to, from, offset, count) capdroid_sendfile(to, from, offset, count)
#define prctl(what, argument, ...) capdroid_prctl(what, (uintptr_t)(argument))
#define fdatasync(fd) fsync(fd)
#define getxattr(path, name, value, size) getxattr(path, name, value, size, 0, 0)
#define setxattr(path, name, value, size, flags) setxattr(path, name, value, size, 0, flags)
#define listxattr(path, list, size) listxattr(path, list, size, 0)
#define removexattr(path, name) removexattr(path, name, 0)
#define O_DIRECT 040000
#define _SC_2_C_VERSION _SC_2_C_BIND
#define _SC_AVPHYS_PAGES _SC_PHYS_PAGES
#include "../include/capdroid_identity.h"
