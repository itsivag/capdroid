//! The checked forms that Android's headers put in place of functions when a library is built with `_FORTIFY_SOURCE`: the compiler passes
//! along how much room there is, and going beyond it ends the process.
use super::{files, sockets, stdio, Table};
use crate::mac::*;
use crate::{table, va, variadic};

extern "C" {
    fn memcpy(to: *mut c_void, from: *const c_void, n: usize) -> *mut c_void;
    fn memmove(to: *mut c_void, from: *const c_void, n: usize) -> *mut c_void;
    fn memset(to: *mut c_void, byte: c_int, n: usize) -> *mut c_void;
    fn memchr(at: *const c_void, byte: c_int, n: usize) -> *mut c_void;
    fn strlen(s: *const c_char) -> usize;
    fn strchr(s: *const c_char, byte: c_int) -> *mut c_char;
    fn strrchr(s: *const c_char, byte: c_int) -> *mut c_char;
    fn strcpy(to: *mut c_char, from: *const c_char) -> *mut c_char;
    fn stpcpy(to: *mut c_char, from: *const c_char) -> *mut c_char;
    fn strcat(to: *mut c_char, from: *const c_char) -> *mut c_char;
    fn strncat(to: *mut c_char, from: *const c_char, n: usize) -> *mut c_char;
    fn strncpy(to: *mut c_char, from: *const c_char, n: usize) -> *mut c_char;
    fn stpncpy(to: *mut c_char, from: *const c_char, n: usize) -> *mut c_char;
    fn strlcpy(to: *mut c_char, from: *const c_char, n: usize) -> usize;
    fn strlcat(to: *mut c_char, from: *const c_char, n: usize) -> usize;
    fn umask(mode: u16) -> u16;
}

pub fn check(holds: bool, what: &str) {
    if !holds {
        super::process::die(&format!("FORTIFY: {what}: prevented write or read past the end of a buffer"));
    }
}

/// `name(arguments) if condition => what is done`
macro_rules! checked {
    ($($name:ident($($a:ident: $t:ty),*) -> $r:ty { $holds:expr, $done:expr })*) => {$(
        unsafe extern "C" fn $name($($a: $t),*) -> $r {
            check($holds, stringify!($name));
            $done
        }
    )*};
}

/// How long a text is that has to end within `room`.
unsafe fn length(s: *const c_char, room: usize) -> usize {
    let mut n = 0;
    while n < room && *s.add(n) != 0 {
        n += 1;
    }
    check(n < room, "strlen");
    n
}

checked! {
    memcpy_chk(to: *mut c_void, from: *const c_void, n: usize, room: usize) -> *mut c_void { n <= room, memcpy(to, from, n) }
    memmove_chk(to: *mut c_void, from: *const c_void, n: usize, room: usize) -> *mut c_void { n <= room, memmove(to, from, n) }
    mempcpy_chk(to: *mut u8, from: *const c_void, n: usize, room: usize) -> *mut u8 { n <= room, { memcpy(to.cast(), from, n); to.add(n) } }
    memset_chk(to: *mut c_void, byte: c_int, n: usize, room: usize) -> *mut c_void { n <= room, memset(to, byte, n) }
    memchr_chk(at: *const c_void, byte: c_int, n: usize, room: usize) -> *mut c_void { n <= room, memchr(at, byte, n) }
    memrchr_chk(at: *const u8, byte: c_int, n: usize, room: usize) -> *const u8 { n <= room, super::memory::memrchr(at, byte, n) }
    strlen_chk(s: *const c_char, room: usize) -> usize { true, length(s, room) }
    strchr_chk(s: *const c_char, byte: c_int, room: usize) -> *mut c_char { length(s, room) < room, strchr(s, byte) }
    strrchr_chk(s: *const c_char, byte: c_int, room: usize) -> *mut c_char { length(s, room) < room, strrchr(s, byte) }
    strcpy_chk(to: *mut c_char, from: *const c_char, room: usize) -> *mut c_char { strlen(from) < room, strcpy(to, from) }
    stpcpy_chk(to: *mut c_char, from: *const c_char, room: usize) -> *mut c_char { strlen(from) < room, stpcpy(to, from) }
    strcat_chk(to: *mut c_char, from: *const c_char, room: usize) -> *mut c_char { length(to, room) + strlen(from) < room, strcat(to, from) }
    strncat_chk(to: *mut c_char, from: *const c_char, n: usize, room: usize) -> *mut c_char {
        length(to, room) + { let mut k = 0; while k < n && *from.add(k) != 0 { k += 1 } k } < room, strncat(to, from, n)
    }
    strncpy_chk(to: *mut c_char, from: *const c_char, n: usize, room: usize) -> *mut c_char { n <= room, strncpy(to, from, n) }
    stpncpy_chk(to: *mut c_char, from: *const c_char, n: usize, room: usize) -> *mut c_char { n <= room, stpncpy(to, from, n) }
    strncpy_chk2(to: *mut c_char, from: *const c_char, n: usize, room: usize, from_room: usize) -> *mut c_char {
        n <= room && (n <= from_room || length(from, from_room) < from_room), strncpy(to, from, n)
    }
    stpncpy_chk2(to: *mut c_char, from: *const c_char, n: usize, room: usize, from_room: usize) -> *mut c_char {
        n <= room && (n <= from_room || length(from, from_room) < from_room), stpncpy(to, from, n)
    }
    strlcpy_chk(to: *mut c_char, from: *const c_char, n: usize, room: usize) -> usize { n <= room, strlcpy(to, from, n) }
    strlcat_chk(to: *mut c_char, from: *const c_char, n: usize, room: usize) -> usize { n <= room, strlcat(to, from, n) }
    read_chk(fd: c_int, to: *mut c_void, n: usize, room: usize) -> isize { n <= room, super::events::read(fd, to, n) }
    write_chk(fd: c_int, from: *const c_void, n: usize, room: usize) -> isize { n <= room, super::events::write(fd, from, n) }
    pread_chk(fd: c_int, to: *mut c_void, n: usize, at: i64, room: usize) -> isize { n <= room, files::pread(fd, to, n, at) }
    pwrite_chk(fd: c_int, from: *const c_void, n: usize, at: i64, room: usize) -> isize { n <= room, files::pwrite(fd, from, n, at) }
    fgets_chk(to: *mut c_char, n: c_int, stream: *mut c_void, room: usize) -> *mut c_char { n as usize <= room, stdio::fgets(to, n, stream) }
    fread_chk(to: *mut c_void, size: usize, count: usize, stream: *mut c_void, room: usize) -> usize {
        size.saturating_mul(count) <= room, stdio::fread(to, size, count, stream)
    }
    fwrite_chk(from: *const c_void, size: usize, count: usize, stream: *mut c_void, room: usize) -> usize {
        size.saturating_mul(count) <= room, stdio::fwrite(from, size, count, stream)
    }
    recvfrom_chk(fd: c_int, to: *mut c_void, n: usize, room: usize, flags: c_int, from: *mut c_void, length: *mut u32) -> isize {
        n <= room, sockets::recvfrom(fd, to, n, flags, from, length)
    }
    sendto_chk(fd: c_int, from: *const c_void, n: usize, room: usize, flags: c_int, to: *const c_void, length: u32) -> isize {
        n <= room, sockets::sendto(fd, from, n, flags, to, length)
    }
    poll_chk(all: *mut c_void, n: usize, timeout: c_int, room: usize) -> c_int { n * 8 <= room, sockets::poll(all, n, timeout) }
    ppoll_chk(all: *mut c_void, n: usize, limit: *const c_void, mask: *const u64, room: usize) -> c_int {
        n * 8 <= room, sockets::ppoll(all, n, limit, mask)
    }
    umask_chk(mode: u32) -> u32 { mode & !0o777 == 0, umask(mode as u16) as u32 }
    getcwd_chk(to: *mut c_char, n: usize, room: usize) -> *mut c_char { n <= room, files::getcwd(to, n) }
    readlink_chk(path: *const c_char, to: *mut c_char, n: usize, room: usize) -> isize { n <= room, files::readlink(path, to, n) }
    readlinkat_chk(dir: c_int, path: *const c_char, to: *mut c_char, n: usize, room: usize) -> isize { n <= room, files::readlinkat(dir, path, to, n) }
    fd_isset_chk(fd: c_int, set: *const u64, room: usize) -> c_int { (0..room as i64 * 8).contains(&(fd as i64)), (*set.add(fd as usize / 64) >> (fd % 64) & 1) as c_int }
    fd_set_chk(fd: c_int, set: *mut u64, room: usize) -> () { (0..room as i64 * 8).contains(&(fd as i64)), *set.add(fd as usize / 64) |= 1 << (fd % 64) }
    fd_clr_chk(fd: c_int, set: *mut u64, room: usize) -> () { (0..room as i64 * 8).contains(&(fd as i64)), *set.add(fd as usize / 64) &= !(1 << (fd % 64)) }
    open_2(path: *const c_char, flags: c_int) -> c_int { flags & 0o100 == 0, files::open(path, flags, 0) }
    openat_2(dir: c_int, path: *const c_char, flags: c_int) -> c_int { flags & 0o100 == 0, files::openat(dir, path, flags, 0) }
}

/// The part that all checked forms of `printf` share: at most `n` bytes into `room`.
unsafe fn print(to: *mut c_char, n: usize, room: usize, format: *const c_char, list: &mut va::VaList) -> c_int {
    check(n <= room || n == usize::MAX, "vsnprintf");
    let text = va::format(format, list);
    check(n != usize::MAX || text.len() < room, "vsprintf");
    va::put(&text, to, n.min(room))
}

unsafe extern "C" fn vsnprintf_chk(to: *mut c_char, n: usize, _flags: c_int, room: usize, format: *const c_char, list: *mut va::VaList) -> c_int {
    print(to, n, room, format, &mut *list)
}
unsafe extern "C" fn vsprintf_chk(to: *mut c_char, _flags: c_int, room: usize, format: *const c_char, list: *mut va::VaList) -> c_int {
    print(to, usize::MAX, room, format, &mut *list)
}
unsafe fn snprintf_chk_(r: &[u64; 8], list: &mut va::VaList) -> c_int {
    print(r[0] as _, r[1] as usize, r[3] as usize, r[4] as *const c_char, list)
}
variadic!(snprintf_chk, 5, snprintf_chk_);
unsafe fn sprintf_chk_(r: &[u64; 8], list: &mut va::VaList) -> c_int {
    print(r[0] as _, usize::MAX, r[2] as usize, r[3] as *const c_char, list)
}
variadic!(sprintf_chk, 4, sprintf_chk_);

unsafe extern "C" fn stack_chk_fail() {
    super::process::die("stack corruption detected (-fstack-protector)")
}

static STACK_GUARD: std::sync::OnceLock<usize> = std::sync::OnceLock::new();

pub fn table() -> Table {
    let guard = STACK_GUARD.get_or_init(|| {
        let mut v = 0usize;
        unsafe { super::process::arc4random_buf((&mut v as *mut usize).cast(), 8) };
        v & !0xff
    });
    let mut all = table! {
        "__memcpy_chk" => memcpy_chk, "__memmove_chk" => memmove_chk, "__mempcpy_chk" => mempcpy_chk, "__memset_chk" => memset_chk,
        "__memchr_chk" => memchr_chk, "__memrchr_chk" => memrchr_chk, "__strlen_chk" => strlen_chk, "__strchr_chk" => strchr_chk,
        "__strrchr_chk" => strrchr_chk, "__strcpy_chk" => strcpy_chk, "__stpcpy_chk" => stpcpy_chk, "__strcat_chk" => strcat_chk,
        "__strncat_chk" => strncat_chk, "__strncpy_chk" => strncpy_chk, "__stpncpy_chk" => stpncpy_chk, "__strncpy_chk2" => strncpy_chk2,
        "__stpncpy_chk2" => stpncpy_chk2, "__strlcpy_chk" => strlcpy_chk, "__strlcat_chk" => strlcat_chk, "__read_chk" => read_chk,
        "__write_chk" => write_chk, "__pread_chk" => pread_chk, "__pread64_chk" => pread_chk, "__pwrite_chk" => pwrite_chk,
        "__pwrite64_chk" => pwrite_chk, "__fgets_chk" => fgets_chk, "__fread_chk" => fread_chk, "__fwrite_chk" => fwrite_chk,
        "__recvfrom_chk" => recvfrom_chk, "__sendto_chk" => sendto_chk, "__poll_chk" => poll_chk, "__ppoll_chk" => ppoll_chk,
        "__ppoll64_chk" => ppoll_chk, "__umask_chk" => umask_chk, "__getcwd_chk" => getcwd_chk, "__readlink_chk" => readlink_chk,
        "__readlinkat_chk" => readlinkat_chk, "__FD_ISSET_chk" => fd_isset_chk, "__FD_SET_chk" => fd_set_chk, "__FD_CLR_chk" => fd_clr_chk,
        "__open_2" => open_2, "__openat_2" => openat_2, "__vsnprintf_chk" => vsnprintf_chk, "__vsprintf_chk" => vsprintf_chk,
        "__snprintf_chk" => snprintf_chk, "__sprintf_chk" => sprintf_chk, "__stack_chk_fail" => stack_chk_fail,
    };
    all.push(("__stack_chk_guard", guard as *const usize as usize));
    all
}
