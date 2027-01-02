//! Error numbers. macOS and Linux agree up to 34.
//!
//! The guest's `errno` is macOS's own variable, because compilers keep its address: Android declares `__errno` as giving the same every time.
//! It holds Linux's numbers from the moment a call returns to the guest. So each of our functions that asks macOS and fails translates it
//! (`sys`), and one that fails by itself writes Linux's number (`fail`). What is macOS's own function (`same`) only sets numbers up to 34.
use super::{messages, Table};
use crate::mac::*;
use crate::table;
use std::ffi::CStr;

pub const EPERM: c_int = 1;
pub const ENOENT: c_int = 2;
pub const ESRCH: c_int = 3;
pub const EINTR: c_int = 4;
pub const EIO: c_int = 5;
pub const ENXIO: c_int = 6;
pub const EBADF: c_int = 9;
pub const ECHILD: c_int = 10;
pub const EAGAIN: c_int = 11;
pub const ENOMEM: c_int = 12;
pub const EACCES: c_int = 13;
pub const EFAULT: c_int = 14;
pub const EBUSY: c_int = 16;
pub const EEXIST: c_int = 17;
pub const ENOTDIR: c_int = 20;
pub const EINVAL: c_int = 22;
pub const ENOTTY: c_int = 25;
pub const ESPIPE: c_int = 29;
pub const ERANGE: c_int = 34;
pub const EDEADLK: c_int = 35;
pub const ENAMETOOLONG: c_int = 36;
pub const ENOSYS: c_int = 38;
pub const EOVERFLOW: c_int = 75;
pub const ENOPROTOOPT: c_int = 92;
pub const EOPNOTSUPP: c_int = 95;
pub const EAFNOSUPPORT: c_int = 97;
pub const ETIMEDOUT: c_int = 110;

/// macOS's number, Linux's number
const PAIRS: &[(c_int, c_int)] = &[
    (35, 11), (11, 35), (36, 115), (37, 114), (38, 88), (39, 89), (40, 90), (41, 91), (42, 92), (43, 93), (44, 94), (45, 95), (102, 95), (46, 96),
    (47, 97), (48, 98), (49, 99), (50, 100), (51, 101), (52, 102), (53, 103), (54, 104), (55, 105), (56, 106), (57, 107), (58, 108), (59, 109),
    (60, 110), (61, 111), (62, 40), (63, 36), (64, 112), (65, 113), (66, 39), (68, 87), (69, 122), (70, 116), (71, 66), (77, 37), (78, 38),
    (84, 75), (89, 125), (90, 43), (91, 42), (92, 84), (94, 74), (95, 72), (96, 61), (97, 67), (98, 63), (99, 60), (100, 71), (101, 62), (104, 131), (105, 130),
];

pub fn to_linux(e: c_int) -> c_int {
    PAIRS.iter().find(|p| p.0 == e).map_or(e, |p| p.1)
}

pub fn to_mac(e: c_int) -> c_int {
    PAIRS.iter().find(|p| p.1 == e).map_or(e, |p| p.0)
}

pub fn get() -> c_int {
    unsafe { *__error() }
}

pub fn set(linux: c_int) {
    unsafe { *__error() = linux }
}

/// What a call of macOS returned, with its error number made Linux's if it failed.
pub trait Returned: Copy {
    fn failed(self) -> bool;
}
impl Returned for c_int {
    fn failed(self) -> bool {
        self == -1
    }
}
impl Returned for isize {
    fn failed(self) -> bool {
        self == -1
    }
}
impl Returned for i64 {
    fn failed(self) -> bool {
        self == -1
    }
}
impl<T> Returned for *mut T {
    fn failed(self) -> bool {
        self.is_null() || self as isize == -1
    }
}

/// Only for what macOS itself returned: a number must not be translated twice.
#[inline]
pub fn sys<T: Returned>(result: T) -> T {
    if result.failed() {
        set(to_linux(get()));
    }
    result
}

/// Sets `errno` and gives C's "failed".
pub fn fail<T: From<i8>>(linux: c_int) -> T {
    set(linux);
    T::from(-1)
}

/// Runs what may set `errno` behind the guest's back, in functions that must not.
pub fn kept<T>(f: impl FnOnce() -> T) -> T {
    let e = get();
    let r = f();
    set(e);
    r
}

fn entry(e: c_int) -> Option<&'static (i32, &'static CStr, &'static CStr)> {
    messages::ERRORS.iter().find(|x| x.0 == e)
}

pub fn text(e: c_int) -> String {
    entry(e).map_or_else(|| format!("Unknown error {e}"), |x| x.2.to_string_lossy().into_owned())
}

pub unsafe extern "C" fn strerror(e: c_int) -> *const c_char {
    if let Some(x) = entry(e) {
        return x.2.as_ptr();
    }
    thread_local!(static ROOM: std::cell::UnsafeCell<[u8; 32]> = const { std::cell::UnsafeCell::new([0; 32]) });
    ROOM.with(|r| {
        crate::va::put(text(e).as_bytes(), r.get() as *mut c_char, 32);
        r.get() as *const c_char
    })
}

/// POSIX's: the text goes into the caller's room.
unsafe extern "C" fn strerror_r(e: c_int, to: *mut c_char, size: usize) -> c_int {
    if crate::va::put(text(e).as_bytes(), to, size) as usize >= size {
        return fail(ERANGE);
    }
    0
}

unsafe extern "C" fn gnu_strerror_r(e: c_int, to: *mut c_char, size: usize) -> *const c_char {
    if entry(e).is_some() {
        return strerror(e);
    }
    crate::va::put(text(e).as_bytes(), to, size);
    to
}

unsafe extern "C" fn strerror_l(e: c_int, _locale: usize) -> *const c_char {
    strerror(e)
}

unsafe extern "C" fn strerrorname_np(e: c_int) -> *const c_char {
    entry(e).map_or(std::ptr::null(), |x| x.1.as_ptr())
}

unsafe extern "C" fn perror(before: *const c_char) {
    let e = get();
    let mut line = vec![];
    if !before.is_null() && *before != 0 {
        line.extend_from_slice(CStr::from_ptr(before).to_bytes());
        line.extend_from_slice(b": ");
    }
    line.extend_from_slice(text(e).as_bytes());
    line.push(b'\n');
    write(2, line.as_ptr() as *const c_void, line.len());
    set(e);
}

pub fn table() -> Table {
    table! {
        "__errno" => __error, "strerror" => strerror, "strerror_r" => strerror_r, "__gnu_strerror_r" => gnu_strerror_r, "strerror_l" => strerror_l,
        "strerrorname_np" => strerrorname_np, "perror" => perror,
    }
}
