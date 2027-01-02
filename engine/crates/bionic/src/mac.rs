//! What is used of macOS's C library. Written out, so that the engine needs no package from elsewhere.
pub use std::ffi::{c_char, c_int, c_long, c_uint, c_void};

pub const PROT_READ: c_int = 1;
pub const PROT_WRITE: c_int = 2;
pub const PROT_EXEC: c_int = 4;
pub const MAP_PRIVATE: c_int = 2;
pub const MAP_ANON: c_int = 0x1000;
pub const MAP_FAILED: *mut c_void = !0usize as *mut c_void;
pub const RTLD_DEFAULT: *mut c_void = -2isize as *mut c_void;

extern "C" {
    pub fn mmap(address: *mut c_void, length: usize, protection: c_int, flags: c_int, fd: c_int, offset: i64) -> *mut c_void;
    pub fn munmap(address: *mut c_void, length: usize) -> c_int;
    pub fn mprotect(address: *mut c_void, length: usize, protection: c_int) -> c_int;
    pub fn sys_icache_invalidate(start: *mut c_void, length: usize);
    pub fn dlopen(path: *const c_char, flags: c_int) -> *mut c_void;
    pub fn dlsym(handle: *mut c_void, name: *const c_char) -> *mut c_void;
    pub fn pthread_key_create(key: *mut usize, end: Option<unsafe extern "C" fn(*mut c_void)>) -> c_int;
    pub fn pthread_getspecific(key: usize) -> *mut c_void;
    pub fn pthread_setspecific(key: usize, value: *const c_void) -> c_int;
    pub fn pthread_self() -> *mut c_void;
    pub fn pthread_threadid_np(thread: *mut c_void, id: *mut u64) -> c_int;
    pub fn __error() -> *mut c_int;
    pub fn malloc(size: usize) -> *mut c_void;
    pub fn posix_memalign(to: *mut *mut c_void, align: usize, size: usize) -> c_int;
    pub fn free(p: *mut c_void);
    pub fn write(fd: c_int, from: *const c_void, size: usize) -> isize;
    pub fn abort() -> !;
}
