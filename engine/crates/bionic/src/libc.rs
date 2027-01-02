//! Android's C library for its native code, on top of macOS's.
//!
//! A function that takes and returns the same on both systems is macOS's own (`same`). Every other one is in one of the parts below.
//!
//! Left out, so that a call ends the process with the name (`tests/coverage.sh` lists them all):
//! - what a phone does not let an app do, or macOS has nothing for: `mount`, `swapon`, modules, `quotactl`, `acct`, namespaces and
//!   `clone`, `pidfd_*`, `process_*`, extended attributes (`*xattr`), `copy_file_range`, `statx`, `signalfd`, System V messages,
//!   semaphores and shared memory, `brk`/`sbrk`, `__cfi_*`
//! - not written, since apps do not or hardly use them: terminals (`tc*`, `cf*`, `*pty`), `posix_spawn*`, POSIX timers (`timer_*`),
//!   named semaphores (`sem_open`), `glob`, `fts_*`, the lists of users, groups, hosts, networks and mounts (`get*ent`, `getgr*`),
//!   the `_r` forms of `gethostby*`, the resolver (`res_*`, `__res_*`, `ns_*`, `dn_*`), `error`, `backtrace*`, message catalogues,
//!   the old `sig*` set functions, `tzalloc` and its kin, `__f*` questions about a stream, `_Unwind_*` (the NDK links its own
//!   unwinder into each library), and the C library's hooks for itself (`__libc_*`)
//!
//! Where it is not quite Android: `flock` and `fcntl` locks of one file exclude each other; an exclusive load and store (`ldxr`,
//! `stxr`) on a variable in the same 16 KB page as the code that does it can spin, which takes a library made for 4 KB pages and
//! built without the processor's atomic instructions; `ptrace(PTRACE_TRACEME)` says yes and nothing traces.
use crate::mac::*;
use crate::{va, variadic};
use std::collections::HashMap;
use std::ffi::{CStr, CString};
use std::sync::OnceLock;

mod c11;
pub mod dl;
pub mod errno;
mod events;
pub mod files;
mod fortify;
mod locale;
mod math;
mod memory;
mod messages;
mod proc;
mod process;
pub mod properties;
pub mod same;
pub mod signals;
mod sockets;
mod stdio;
mod sync;
mod system;
pub mod threads;
mod time;

pub use dl::set_library_folders;
pub use properties::set_properties;
pub use system::{stores_outside, system_calls};

/// What the processor can do, in Linux's numbers: fp asimd aes pmull sha1 sha2 crc32 atomics fphp asimdhp asimdrdm jscvt fcma lrcpc
/// dcpop sha3 asimddp sha512 asimdfhm ilrcpc flagm.
pub const HWCAP: u64 = 0b1_1111 << 0 | 0b111 << 5 | 1 << 8 | 0b111 << 9 | 0b1111 << 12 | 1 << 17 | 1 << 20 | 1 << 21 | 1 << 23 | 1 << 26 | 1 << 27;
pub const HWCAP2: u64 = 0;

/// A part of the library: names and the functions here that do their work.
pub type Table = Vec<(&'static str, usize)>;

#[macro_export]
macro_rules! table {
    ($($name:literal => $f:expr),* $(,)?) => { vec![$(($name, $f as *const () as usize)),*] };
}

fn all() -> &'static HashMap<&'static str, usize> {
    static ALL: OnceLock<HashMap<&'static str, usize>> = OnceLock::new();
    ALL.get_or_init(|| {
        [
            c11::table(), errno::table(), dl::table(), events::table(), files::table(), fortify::table(), locale::table(), math::table(), memory::table(),
            process::table(), properties::table(), signals::table(), sockets::table(), stdio::table(), sync::table(), system::table(),
            threads::table(), time::table(),
        ]
        .into_iter()
        .flatten()
        .collect()
    })
}

/// The app's user or group on its phone (engine/art/darwin/include/capdroid_identity.h), or the Mac's as long as nobody has set it.
fn identity(which: usize) -> Option<u32> {
    static AT: std::sync::OnceLock<usize> = std::sync::OnceLock::new();
    let at = *AT.get_or_init(|| unsafe { dlsym(RTLD_DEFAULT, c"capdroid_identity".as_ptr()) } as usize) as *const [u32; 2];
    if at.is_null() {
        return None;
    }
    let set = unsafe { at.read_volatile() };
    (set[0] != u32::MAX).then_some(set[which])
}

pub unsafe extern "C" fn getuid() -> u32 {
    extern "C" {
        fn getuid() -> u32;
    }
    identity(0).unwrap_or_else(|| getuid())
}

pub unsafe extern "C" fn getgid() -> u32 {
    extern "C" {
        fn getgid() -> u32;
    }
    identity(1).unwrap_or_else(|| getgid())
}

/// The function or variable of that name in Android's libc, libm and libdl.
pub fn find(name: &CStr) -> Option<usize> {
    let text = name.to_str().ok()?;
    if let Some(&f) = all().get(text) {
        return Some(f);
    }
    if !same::NAMES.contains(&text) {
        return None;
    }
    let f = unsafe { dlsym(RTLD_DEFAULT, name.as_ptr()) } as usize;
    (f != 0).then_some(f)
}

/// The same for the few functions of other libraries that cannot be the host's version of them.
pub fn override_of(name: &CStr) -> Option<usize> {
    let ours: Table = table! {
        "__android_log_buf_print" => android_log_buf_print,
        "__android_log_print" => android_log_print, "__android_log_vprint" => android_log_vprint, "__android_log_assert" => android_log_assert,
    };
    ours.iter().find(|(n, _)| n.as_bytes() == name.to_bytes()).map(|l| l.1)
}

/// To Android's log. The runtime's own library has it; without one it goes to the error output.
pub fn log(level: c_int, tag: &str, text: &str) {
    type Write = extern "C" fn(c_int, *const c_char, *const c_char) -> c_int;
    static TO: OnceLock<usize> = OnceLock::new();
    let f = *TO.get_or_init(|| unsafe { dlsym(RTLD_DEFAULT, c"__android_log_write".as_ptr()) } as usize);
    if f == 0 {
        return eprintln!("{tag}: {}", text.trim_end());
    }
    let clean = |s: &str| CString::new(s.replace('\0', "")).unwrap();
    let write: Write = unsafe { std::mem::transmute(f) };
    write(level, clean(tag).as_ptr(), clean(text).as_ptr());
}

/// A C text, or nothing for none.
pub(crate) unsafe fn text(p: *const c_char) -> String {
    if p.is_null() { String::new() } else { CStr::from_ptr(p).to_string_lossy().into_owned() }
}

unsafe fn log_print(r: &[u64; 8], list: &mut va::VaList) -> usize {
    log(r[0] as c_int, &text(r[1] as _), &String::from_utf8_lossy(&va::format(r[2] as _, list)));
    1
}
variadic!(android_log_print, 3, log_print);

unsafe fn log_buf_print(r: &[u64; 8], list: &mut va::VaList) -> usize {
    log(r[1] as c_int, &text(r[2] as _), &String::from_utf8_lossy(&va::format(r[3] as _, list)));
    1
}
variadic!(android_log_buf_print, 4, log_buf_print);

unsafe extern "C" fn android_log_vprint(level: c_int, tag: *const c_char, format: *const c_char, list: *mut va::VaList) -> c_int {
    log(level, &text(tag), &String::from_utf8_lossy(&va::format(format, &mut *list)));
    1
}

unsafe fn log_assert(r: &[u64; 8], list: &mut va::VaList) -> usize {
    let said = if r[2] == 0 { format!("Assertion failed: {}", text(r[0] as _)) } else { String::from_utf8_lossy(&va::format(r[2] as _, list)).into_owned() };
    log(7, &text(r[1] as _), &said);
    abort()
}
variadic!(android_log_assert, 3, log_assert);

/// The arguments and variables of the process, as constructors get them.
pub fn arguments() -> (c_int, *const *const c_char, *const *const c_char) {
    extern "C" {
        fn _NSGetArgc() -> *const c_int;
        fn _NSGetArgv() -> *const *const *const c_char;
        fn _NSGetEnviron() -> *const *const *const c_char;
    }
    unsafe { (*_NSGetArgc(), *_NSGetArgv(), *_NSGetEnviron()) }
}

