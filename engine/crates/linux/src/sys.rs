//! What is used of macOS's C library. Written out here, so that the engine needs no package from elsewhere.
pub use std::ffi::{c_char, c_int, c_long, c_uint, c_void};

pub const EBADF: c_int = 9;
pub const EINVAL: c_int = 22;
pub const ENOSYS: c_int = 78;
pub const EOVERFLOW: c_int = 84;
pub const ENOENT: c_int = 2;
pub const ENOTTY: c_int = 25;
pub const ENOPROTOOPT: c_int = 42;
pub const EAFNOSUPPORT: c_int = 47;
pub const ECONNREFUSED: c_int = 61;

pub const AF_UNIX: c_int = 1;
pub const AF_INET: c_int = 2;
pub const AF_INET6: c_int = 30;

pub const F_GETFL: c_int = 3;
pub const F_SETFL: c_int = 4;
pub const F_SETFD: c_int = 2;
pub const F_PREALLOCATE: c_int = 42;
pub const F_ALLOCATEALL: c_uint = 4;
pub const F_PEOFPOSMODE: c_int = 3;
pub const FD_CLOEXEC: c_int = 1;
pub const O_NONBLOCK: c_int = 4;
pub const O_RDWR: c_int = 2;
pub const O_CREAT: c_int = 0x200;
pub const O_EXCL: c_int = 0x800;
pub const SEEK_END: c_int = 2;

/// Linux's own bits, for `accept4`, `pipe2`, `socket`, `epoll_create1` and `eventfd`.
pub const LINUX_CLOEXEC: c_int = 0o2000000;
pub const LINUX_NONBLOCK: c_int = 0o4000;

pub const MADV_DONTNEED: c_int = 4;
pub const MAP_PRIVATE: c_int = 2;
pub const MAP_FIXED: c_int = 0x10;
pub const MAP_ANON: c_int = 0x1000;
pub const MAP_FAILED: *mut c_void = !0usize as *mut c_void;
pub const VM_REGION_BASIC_INFO_64: c_int = 9;

#[repr(C)]
#[derive(Clone, Copy)]
pub struct kevent {
    pub ident: usize,
    pub filter: i16,
    pub flags: u16,
    pub fflags: u32,
    pub data: isize,
    pub udata: u64,
}

#[repr(C)]
pub struct pollfd {
    pub fd: c_int,
    pub events: i16,
    pub revents: i16,
}

#[repr(C)]
pub struct timespec {
    pub tv_sec: c_long,
    pub tv_nsec: c_long,
}

#[repr(C)]
pub struct fstore {
    pub flags: c_uint,
    pub posmode: c_int,
    pub offset: i64,
    pub length: i64,
    pub bytesalloc: i64,
}

extern "C" {
    pub fn getsockname(fd: c_int, address: *mut c_void, length: *mut c_uint) -> c_int;
    pub fn setsockopt(fd: c_int, level: c_int, name: c_int, value: *const c_void, length: c_uint) -> c_int;
    pub fn getsockopt(fd: c_int, level: c_int, name: c_int, value: *mut c_void, length: *mut c_uint) -> c_int;
    pub fn getpeereid(fd: c_int, user: *mut c_uint, group: *mut c_uint) -> c_int;
    pub fn bind(fd: c_int, to: *const c_void, length: c_uint) -> c_int;
    pub fn connect(fd: c_int, to: *const c_void, length: c_uint) -> c_int;
    pub fn sendto(fd: c_int, from: *const c_void, n: usize, flags: c_int, to: *const c_void, length: c_uint) -> isize;
    pub fn recvfrom(fd: c_int, to: *mut c_void, n: usize, flags: c_int, from: *mut c_void, length: *mut c_uint) -> isize;
    pub fn poll(fds: *mut pollfd, n: c_uint, milliseconds: c_int) -> c_int;
    pub fn msync(at: *mut c_void, length: usize, flags: c_int) -> c_int;
    pub fn ioctl(fd: c_int, command: u64, ...) -> c_int;
    pub fn sysconf(name: c_int) -> c_long;
    pub fn getuid() -> c_uint;
    pub static mach_task_self_: c_uint;
    pub fn mach_vm_region(task: c_uint, address: *mut u64, size: *mut u64, flavor: c_int, info: *mut c_int, count: *mut u32, object: *mut c_uint) -> c_int;
    pub fn madvise(address: *mut c_void, length: usize, advice: c_int) -> c_int;
    #[cfg(test)]
    pub fn mprotect(address: *mut c_void, length: usize, protection: c_int) -> c_int;
    pub fn mmap(address: *mut c_void, length: usize, protection: c_int, flags: c_int, fd: c_int, offset: i64) -> *mut c_void;
    pub fn __error() -> *mut c_int;
    pub fn fcntl(fd: c_int, what: c_int, ...) -> c_int;
    pub fn close(fd: c_int) -> c_int;
    pub fn pipe(fds: *mut c_int) -> c_int;
    pub fn dup2(from: c_int, to: c_int) -> c_int;
    pub fn read(fd: c_int, to: *mut c_void, n: usize) -> isize;
    pub fn pread(fd: c_int, to: *mut c_void, n: usize, at: i64) -> isize;
    pub fn write(fd: c_int, from: *const c_void, n: usize) -> isize;
    pub fn lseek(fd: c_int, at: i64, from: c_int) -> i64;
    pub fn ftruncate(fd: c_int, length: i64) -> c_int;
    pub fn socket(domain: c_int, kind: c_int, protocol: c_int) -> c_int;
    pub fn socketpair(domain: c_int, kind: c_int, protocol: c_int, fds: *mut c_int) -> c_int;
    pub fn accept(fd: c_int, address: *mut c_void, length: *mut c_uint) -> c_int;
    pub fn kqueue() -> c_int;
    pub fn kevent(fd: c_int, changes: *const kevent, n: c_int, events: *mut kevent, max: c_int, timeout: *const timespec) -> c_int;
    pub fn shm_open(name: *const c_char, flags: c_int, ...) -> c_int;
    pub fn shm_unlink(name: *const c_char) -> c_int;
    pub fn getpid() -> c_int;
    pub fn proc_pidinfo(pid: c_int, flavor: c_int, argument: u64, to: *mut c_void, size: c_int) -> c_int;
    pub fn getpagesize() -> c_int;
    pub fn mkstemp(template: *mut c_char) -> c_int;
    pub fn unlink(path: *const c_char) -> c_int;
    pub fn open(path: *const c_char, flags: c_int, ...) -> c_int;
    pub fn openat(folder: c_int, path: *const c_char, flags: c_int, ...) -> c_int;
    pub fn realpath(path: *const c_char, resolved: *mut c_char) -> *mut c_char;
    pub fn strdup(text: *const c_char) -> *mut c_char;
    pub fn pthread_self() -> usize;
    pub fn pthread_setname_np(name: *const c_char) -> c_int;
    pub fn pthread_getname_np(thread: usize, to: *mut c_char, n: usize) -> c_int;
}

/// Sets errno and gives back C's "failed".
pub fn fail(error: c_int) -> c_int {
    unsafe { *__error() = error };
    -1
}

/// Gives a new file descriptor the two properties that Linux's calls take along as flags.
pub unsafe fn with_flags(fd: c_int, flags: c_int) -> c_int {
    if fd >= 0 {
        if flags & LINUX_CLOEXEC != 0 {
            fcntl(fd, F_SETFD, FD_CLOEXEC);
        }
        if flags & LINUX_NONBLOCK != 0 {
            fcntl(fd, F_SETFL, fcntl(fd, F_GETFL) | O_NONBLOCK);
        }
    }
    fd
}
