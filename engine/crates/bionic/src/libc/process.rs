//! The process: how it ends and what it says then, other programs, users, scheduling, and Android's additions about them.
use super::{getgid, getuid};
use super::errno::{self, fail, sys};
use super::{files, signals, threads, Table};
use crate::mac::*;
use crate::{table, va, variadic};
use std::ffi::{CStr, CString};
use std::sync::atomic::{AtomicPtr, Ordering};
use std::sync::Mutex;

extern "C" {
    #[link_name = "execve"]
    fn mac_execve(path: *const c_char, argv: *const *const c_char, envp: *const *const c_char) -> c_int;
    #[link_name = "execv"]
    fn mac_execv(path: *const c_char, argv: *const *const c_char) -> c_int;
    #[link_name = "execvp"]
    fn mac_execvp(file: *const c_char, argv: *const *const c_char) -> c_int;
    #[link_name = "fork"]
    fn mac_fork() -> c_int;
    #[link_name = "system"]
    fn mac_system(command: *const c_char) -> c_int;
    fn wait4(pid: c_int, status: *mut c_int, options: c_int, usage: *mut [i64; 18]) -> c_int;
    fn waitid(kind: c_int, id: u32, info: *mut [u64; 13], options: c_int) -> c_int;
    fn getppid() -> c_int;
    fn getpgid(pid: c_int) -> c_int;
    fn setpgid(pid: c_int, group: c_int) -> c_int;
    fn getsid(pid: c_int) -> c_int;
    fn setsid() -> c_int;
    fn getpid() -> c_int;
    #[link_name = "getpriority"]
    fn mac_getpriority(which: c_int, who: u32) -> c_int;
    #[link_name = "setpriority"]
    fn mac_setpriority(which: c_int, who: u32, value: c_int) -> c_int;
    fn pthread_cpu_number_np(number: *mut usize) -> c_int;
    pub fn arc4random_buf(to: *mut c_void, n: usize);
}

// ---- the end

/// What the app said would explain a crash.
static ABORT_MESSAGE: Mutex<Option<String>> = Mutex::new(None);

unsafe extern "C" fn set_abort_message(text: *const c_char) {
    *ABORT_MESSAGE.lock().unwrap() = (!text.is_null()).then(|| super::text(text));
}

/// Says why on the log and the error output, and ends the process.
pub fn die(why: &str) -> ! {
    super::log(7, "libc", why);
    if let Some(m) = ABORT_MESSAGE.try_lock().ok().and_then(|m| m.clone()) {
        super::log(7, "libc", &format!("Abort message: {m}"));
    }
    unsafe { abort() }
}

unsafe extern "C" fn guest_abort() {
    if let Some(m) = ABORT_MESSAGE.try_lock().ok().and_then(|m| m.clone()) {
        super::log(7, "libc", &format!("Abort message: {m}"));
    }
    abort()
}

unsafe extern "C" fn assert(file: *const c_char, line: c_int, expression: *const c_char) {
    die(&format!("{}:{line}: assertion \"{}\" failed", super::text(file), super::text(expression)))
}

unsafe extern "C" fn assert2(file: *const c_char, line: c_int, function: *const c_char, expression: *const c_char) {
    die(&format!("{}:{line}: {}: assertion \"{}\" failed", super::text(file), super::text(function), super::text(expression)))
}

// ---- other programs. Paths are the phone's: what is not in its folders is not found.

unsafe extern "C" fn execve(path: *const c_char, argv: *const *const c_char, envp: *const *const c_char) -> c_int {
    sys(mac_execve(files::path(path).as_ptr(), argv, envp))
}
unsafe extern "C" fn execv(path: *const c_char, argv: *const *const c_char) -> c_int {
    sys(mac_execv(files::path(path).as_ptr(), argv))
}
unsafe extern "C" fn execvp(file: *const c_char, argv: *const *const c_char) -> c_int {
    sys(mac_execvp(files::path(file).as_ptr(), argv))
}
unsafe extern "C" fn execvpe(file: *const c_char, argv: *const *const c_char, envp: *const *const c_char) -> c_int {
    let path = files::path(file);
    if path.to_bytes().contains(&b'/') {
        return sys(mac_execve(path.as_ptr(), argv, envp));
    }
    let folders = std::env::var("PATH").unwrap_or_else(|_| "/usr/bin:/bin".into());
    for f in folders.split(':') {
        let whole = CString::new([f.as_bytes(), b"/", path.to_bytes()].concat()).unwrap();
        mac_execve(whole.as_ptr(), argv, envp);
    }
    sys(-1)
}

/// The arguments of `execl`: texts up to a null, and for `execle` the environment after it.
unsafe fn words(first: u64, list: &mut va::VaList) -> Vec<*const c_char> {
    let mut all = vec![first as *const c_char];
    while !all.last().unwrap().is_null() {
        all.push(list.pointer());
    }
    all
}
unsafe fn execl_(r: &[u64; 8], list: &mut va::VaList) -> c_int {
    let argv = words(r[1], list);
    execv(r[0] as _, argv.as_ptr())
}
variadic!(execl, 2, execl_);
unsafe fn execlp_(r: &[u64; 8], list: &mut va::VaList) -> c_int {
    let argv = words(r[1], list);
    execvp(r[0] as _, argv.as_ptr())
}
variadic!(execlp, 2, execlp_);
unsafe fn execle_(r: &[u64; 8], list: &mut va::VaList) -> c_int {
    let argv = words(r[1], list);
    execve(r[0] as _, argv.as_ptr(), list.pointer())
}
variadic!(execle, 2, execle_);

unsafe extern "C" fn fork() -> c_int {
    sys(mac_fork())
}

unsafe extern "C" fn system(command: *const c_char) -> c_int {
    sys(mac_system(command))
}

/// A wait status says which signal ended or stopped the child.
fn linux_status(s: c_int) -> c_int {
    match s & 0x7f {
        0 => s,
        0x7f => s & !0xff00 | signals::linux_number(s >> 8 & 0xff) << 8,
        signal => s & !0x7f | signals::linux_number(signal),
    }
}

/// Linux's options: 1 and 2 are the same, 8 (`WCONTINUED`) is 0x10 on macOS.
fn wait_options(o: c_int) -> c_int {
    o & 3 | if o & 8 != 0 { 0x10 } else { 0 }
}

unsafe extern "C" fn do_wait4(pid: c_int, status: *mut c_int, options: c_int, usage: *mut [i64; 18]) -> c_int {
    let mut s = 0;
    let r = sys(wait4(pid, &mut s, wait_options(options), usage));
    if r > 0 && !status.is_null() {
        *status = linux_status(s);
    }
    if r > 0 && !usage.is_null() {
        super::system::clean_usage(usage);
    }
    r
}
unsafe extern "C" fn waitpid(pid: c_int, status: *mut c_int, options: c_int) -> c_int {
    do_wait4(pid, status, options, std::ptr::null_mut())
}
unsafe extern "C" fn wait(status: *mut c_int) -> c_int {
    do_wait4(-1, status, 0, std::ptr::null_mut())
}

/// Linux's `siginfo_t` of a child: signal, error, code, then the process, its user and its status.
unsafe extern "C" fn do_waitid(kind: c_int, id: u32, info: *mut [c_int; 32], options: c_int) -> c_int {
    let mut mac = [0u64; 13];
    // Linux's WSTOPPED, WEXITED and WNOWAIT are 2, 4 and 0x1000000; macOS's 8, 4 and 0x20
    let options = options & 1 | if options & 2 != 0 { 8 } else { 0 } | options & 4 | if options & 8 != 0 { 0x10 } else { 0 }
        | if options & 0x100_0000 != 0 { 0x20 } else { 0 };
    let r = sys(waitid(kind, id, &mut mac, options));
    if r == 0 && !info.is_null() {
        let words = mac.as_ptr() as *const c_int;
        *info = [0; 32];
        if *words.add(3) != 0 {
            (*info)[0] = 17; // SIGCHLD
            (*info)[2] = *words.add(2);
            (*info)[4] = *words.add(3);
            (*info)[5] = *words.add(4);
            (*info)[6] = *words.add(5);
        }
    }
    r
}

// ---- who one is. An app has no right to become another.

unsafe extern "C" fn not_permitted() -> c_int {
    fail(errno::EPERM)
}

unsafe extern "C" fn getresuid(a: *mut u32, b: *mut u32, c: *mut u32) -> c_int {
    (*a, *b, *c) = (getuid(), getuid(), getuid());
    0
}
unsafe extern "C" fn getresgid(a: *mut u32, b: *mut u32, c: *mut u32) -> c_int {
    (*a, *b, *c) = (getgid(), getgid(), getgid());
    0
}
unsafe extern "C" fn do_getpgid(pid: c_int) -> c_int {
    sys(getpgid(pid))
}
unsafe extern "C" fn do_setpgid(pid: c_int, group: c_int) -> c_int {
    sys(setpgid(pid, group))
}
unsafe extern "C" fn do_getsid(pid: c_int) -> c_int {
    sys(getsid(pid))
}
unsafe extern "C" fn do_setsid() -> c_int {
    sys(setsid())
}
unsafe extern "C" fn setpgrp() -> c_int {
    sys(setpgid(0, 0))
}

/// Android's `struct passwd`.
#[repr(C)]
struct User {
    name: *const c_char,
    password: *const c_char,
    user: u32,
    group: u32,
    about: *const c_char,
    home: *const c_char,
    shell: *const c_char,
}

/// The one user there is: the app's own.
unsafe fn user_into(to: *mut User, room: *mut c_char, size: usize, result: *mut *mut User) -> c_int {
    let name = format!("u0_a{}", getuid());
    if size <= name.len() {
        *result = std::ptr::null_mut();
        return errno::ERANGE;
    }
    va::put(name.as_bytes(), room, size);
    to.write(User {
        name: room, password: c"".as_ptr(), user: getuid(), group: getgid(), about: c"".as_ptr(), home: c"/data".as_ptr(),
        shell: c"/system/bin/sh".as_ptr(),
    });
    *result = to;
    0
}
unsafe extern "C" fn getpwuid_r(uid: u32, to: *mut User, room: *mut c_char, size: usize, result: *mut *mut User) -> c_int {
    *result = std::ptr::null_mut();
    if uid != getuid() {
        return 0;
    }
    user_into(to, room, size, result)
}
unsafe extern "C" fn getpwnam_r(name: *const c_char, to: *mut User, room: *mut c_char, size: usize, result: *mut *mut User) -> c_int {
    *result = std::ptr::null_mut();
    if CStr::from_ptr(name).to_string_lossy() != format!("u0_a{}", getuid()) {
        return 0;
    }
    user_into(to, room, size, result)
}
unsafe fn own_user(find: impl FnOnce(*mut User, *mut c_char, *mut *mut User)) -> *mut User {
    thread_local!(static ROOM: std::cell::UnsafeCell<[u64; 16]> = const { std::cell::UnsafeCell::new([0; 16]) });
    ROOM.with(|r| {
        let to = r.get() as *mut User;
        let mut result = std::ptr::null_mut();
        find(to, to.add(1).cast(), &mut result);
        result
    })
}
unsafe extern "C" fn getpwuid(uid: u32) -> *mut User {
    own_user(|to, room, result| {
        getpwuid_r(uid, to, room, 32, result);
    })
}
unsafe extern "C" fn getpwnam(name: *const c_char) -> *mut User {
    own_user(|to, room, result| {
        getpwnam_r(name, to, room, 32, result);
    })
}
unsafe extern "C" fn getlogin() -> *const c_char {
    let u = getpwuid(getuid());
    if u.is_null() {
        std::ptr::null()
    } else {
        (*u).name
    }
}

// ---- scheduling: there are no priorities or bound processors to set, and what asks to is told that it was done

unsafe extern "C" fn getaffinity(_pid: c_int, size: usize, set: *mut u8) -> c_int {
    std::ptr::write_bytes(set, 0, size);
    for i in 0..super::proc::processors().min(size * 8) {
        *set.add(i / 8) |= 1 << (i % 8);
    }
    0
}
unsafe extern "C" fn setaffinity(_pid: c_int, _size: usize, _set: *const u8) -> c_int {
    0
}
unsafe extern "C" fn getcpu() -> c_int {
    let mut n = 0;
    pthread_cpu_number_np(&mut n);
    n as c_int
}
unsafe extern "C" fn cpucount(size: usize, set: *const u8) -> c_int {
    (0..size).map(|i| (*set.add(i)).count_ones()).sum::<u32>() as c_int
}
unsafe extern "C" fn cpualloc(n: usize) -> *mut c_void {
    malloc(n.div_ceil(64) * 8)
}
unsafe extern "C" fn cpufree(set: *mut c_void) {
    free(set)
}
unsafe extern "C" fn getscheduler(_pid: c_int) -> c_int {
    0
}
unsafe extern "C" fn setscheduler(_pid: c_int, policy: c_int, _param: *const c_int) -> c_int {
    if policy == 0 {
        0
    } else {
        fail(errno::EPERM)
    }
}
unsafe extern "C" fn getparam(_pid: c_int, param: *mut c_int) -> c_int {
    *param = 0;
    0
}
unsafe extern "C" fn setparam(_pid: c_int, _param: *const c_int) -> c_int {
    0
}
unsafe extern "C" fn priority_max(policy: c_int) -> c_int {
    if policy == 1 || policy == 2 {
        99
    } else {
        0
    }
}
unsafe extern "C" fn priority_min(policy: c_int) -> c_int {
    (policy == 1 || policy == 2) as c_int
}

/// Linux's `who` may be a thread.
fn is_own(which: c_int, who: u32) -> bool {
    which == 0 && (who == 0 || who == unsafe { getpid() } as u32 || threads::by_tid(who).is_some())
}
unsafe extern "C" fn getpriority(which: c_int, who: u32) -> c_int {
    let who = if is_own(which, who) { 0 } else { who };
    errno::set(0);
    sys(mac_getpriority(which, who))
}
unsafe extern "C" fn setpriority(which: c_int, who: u32, value: c_int) -> c_int {
    if is_own(which, who) {
        0
    } else {
        sys(mac_setpriority(which, who, value))
    }
}
unsafe extern "C" fn nice(_add: c_int) -> c_int {
    0
}

// ---- what a process may ask about itself

pub unsafe extern "C" fn prctl(what: c_int, argument: usize, _a: usize, _b: usize, _c: usize) -> c_int {
    sys(capdroid_linux::process::capdroid_prctl(what, argument))
}

/// Nobody traces this process, so asking to be traced by the parent works; tracing others does not.
unsafe extern "C" fn ptrace(request: c_int, _pid: c_int, _address: usize, _data: usize) -> i64 {
    if request == 0 {
        0
    } else {
        fail(errno::EPERM)
    }
}
unsafe extern "C" fn capget(header: *mut c_void, data: *mut [c_uint; 6]) -> c_int {
    capdroid_linux::process::capget(header, data)
}
unsafe extern "C" fn capset(_header: *mut c_void, _data: *const c_void) -> c_int {
    fail(errno::EPERM)
}

// ---- Android's own: owners of descriptors and details for crash reports, which nothing here reads

unsafe extern "C" fn fdsan_close(fd: c_int, _tag: u64) -> c_int {
    super::events::close(fd)
}
unsafe extern "C" fn fdsan_tag(kind: c_int, value: u64) -> u64 {
    (kind as u64) << 56 | value & ((1 << 56) - 1)
}
unsafe extern "C" fn nothing() -> usize {
    0
}

// ---- the program's name

struct Name(AtomicPtr<c_char>);
static PROGRAM: Name = Name(AtomicPtr::new(c"app_process64".as_ptr() as *mut c_char));

unsafe extern "C" fn getprogname() -> *const c_char {
    PROGRAM.0.load(Ordering::Relaxed)
}
unsafe extern "C" fn setprogname(name: *const c_char) {
    PROGRAM.0.store(name as *mut c_char, Ordering::Relaxed);
}

unsafe extern "C" fn clearenv() -> c_int {
    extern "C" {
        fn _NSGetEnviron() -> *const *const *const c_char;
        fn unsetenv(name: *const c_char) -> c_int;
    }
    while let Some(&first) = (*_NSGetEnviron()).as_ref().filter(|e| !e.is_null()) {
        let name = CStr::from_ptr(first).to_bytes().split(|&c| c == b'=').next().unwrap_or_default();
        unsetenv(CString::new(name).unwrap().as_ptr());
    }
    0
}

// ---- messages

unsafe fn formatted(format: u64, list: &mut va::VaList) -> String {
    errno::kept(|| String::from_utf8_lossy(&va::format(format as _, list)).into_owned())
}

/// `syslog` goes to Android's log, under the name that `openlog` gave.
static SYSLOG: Mutex<Option<String>> = Mutex::new(None);

unsafe extern "C" fn openlog(name: *const c_char, _options: c_int, _facility: c_int) {
    *SYSLOG.lock().unwrap() = (!name.is_null()).then(|| super::text(name));
}
unsafe extern "C" fn closelog() {
    *SYSLOG.lock().unwrap() = None;
}
unsafe extern "C" fn setlogmask(_mask: c_int) -> c_int {
    0xff
}
unsafe extern "C" fn vsyslog(priority: c_int, format: *const c_char, list: *mut va::VaList) {
    let level = [7, 7, 7, 6, 5, 4, 4, 3][(priority & 7) as usize];
    let tag = SYSLOG.lock().unwrap().clone().unwrap_or_else(|| "syslog".into());
    let text = formatted(format as u64, &mut *list);
    super::log(level, &tag, &text);
}
unsafe fn syslog_(r: &[u64; 8], list: &mut va::VaList) -> u64 {
    vsyslog(r[0] as c_int, r[1] as _, list);
    0
}
variadic!(syslog, 2, syslog_);

/// `warn` and its kin: the program's name, the message, and for those without `x` the error.
unsafe fn complain(format: u64, list: &mut va::VaList, error: Option<c_int>) {
    let mut line = super::text(getprogname()) + ": ";
    if format != 0 {
        line += &formatted(format, list);
    }
    if let Some(e) = error {
        if format != 0 {
            line += ": ";
        }
        line += &errno::text(e);
    }
    line.push('\n');
    write(2, line.as_ptr().cast(), line.len());
}
unsafe extern "C" fn vwarn(format: *const c_char, list: *mut va::VaList) {
    complain(format as u64, &mut *list, Some(errno::get()));
}
unsafe extern "C" fn vwarnx(format: *const c_char, list: *mut va::VaList) {
    complain(format as u64, &mut *list, None);
}
unsafe extern "C" fn verr(status: c_int, format: *const c_char, list: *mut va::VaList) {
    vwarn(format, list);
    exit(status);
}
unsafe extern "C" fn verrx(status: c_int, format: *const c_char, list: *mut va::VaList) {
    vwarnx(format, list);
    exit(status);
}
extern "C" {
    fn exit(status: c_int) -> !;
}
unsafe fn warn_(r: &[u64; 8], list: &mut va::VaList) -> u64 {
    complain(r[0], list, Some(errno::get()));
    0
}
variadic!(warn, 1, warn_);
unsafe fn warnx_(r: &[u64; 8], list: &mut va::VaList) -> u64 {
    complain(r[0], list, None);
    0
}
variadic!(warnx, 1, warnx_);
unsafe fn err_(r: &[u64; 8], list: &mut va::VaList) -> u64 {
    complain(r[1], list, Some(errno::get()));
    exit(r[0] as c_int)
}
variadic!(err, 2, err_);
unsafe fn errx_(r: &[u64; 8], list: &mut va::VaList) -> u64 {
    complain(r[1], list, None);
    exit(r[0] as c_int)
}
variadic!(errx, 2, errx_);

pub fn table() -> Table {
    let mut all = table! {
        "abort" => guest_abort, "android_set_abort_message" => set_abort_message, "__assert" => assert, "__assert2" => assert2,
        "execve" => execve, "execv" => execv, "execvp" => execvp, "execvpe" => execvpe, "execl" => execl, "execlp" => execlp,
        "execle" => execle, "fork" => fork, "vfork" => fork, "system" => system,
        "wait" => wait, "waitpid" => waitpid, "wait4" => do_wait4, "waitid" => do_waitid,
        "setuid" => not_permitted, "setgid" => not_permitted, "seteuid" => not_permitted, "setegid" => not_permitted,
        "setreuid" => not_permitted, "setregid" => not_permitted, "setresuid" => not_permitted, "setresgid" => not_permitted,
        "setgroups" => not_permitted, "initgroups" => not_permitted, "chroot" => not_permitted, "sethostname" => not_permitted,
        "setdomainname" => not_permitted, "reboot" => not_permitted, "getuid" => getuid, "geteuid" => getuid, "getgid" => getgid, "getegid" => getgid, "getresuid" => getresuid, "getresgid" => getresgid,
        "getppid" => getppid, "getpgid" => do_getpgid, "setpgid" => do_setpgid, "getsid" => do_getsid, "setsid" => do_setsid,
        "setpgrp" => setpgrp, "getpwuid" => getpwuid, "getpwuid_r" => getpwuid_r, "getpwnam" => getpwnam, "getpwnam_r" => getpwnam_r,
        "getlogin" => getlogin,
        "sched_getaffinity" => getaffinity, "sched_setaffinity" => setaffinity, "sched_getcpu" => getcpu, "__sched_cpucount" => cpucount,
        "__sched_cpualloc" => cpualloc, "__sched_cpufree" => cpufree, "sched_getscheduler" => getscheduler,
        "sched_setscheduler" => setscheduler, "sched_getparam" => getparam, "sched_setparam" => setparam,
        "sched_get_priority_max" => priority_max, "sched_get_priority_min" => priority_min, "getpriority" => getpriority,
        "setpriority" => setpriority, "nice" => nice,
        "prctl" => prctl, "ptrace" => ptrace, "capget" => capget, "capset" => capset,
        "android_fdsan_close_with_tag" => fdsan_close, "android_fdsan_create_owner_tag" => fdsan_tag,
        "android_fdsan_exchange_owner_tag" => nothing, "android_fdsan_get_owner_tag" => nothing, "android_fdsan_get_tag_type" => nothing,
        "android_fdsan_get_tag_value" => nothing, "android_fdsan_get_error_level" => nothing, "android_fdsan_set_error_level" => nothing,
        "android_crash_detail_register" => nothing, "android_crash_detail_unregister" => nothing,
        "android_crash_detail_replace_name" => nothing, "android_crash_detail_replace_data" => nothing,
        "clearenv" => clearenv, "getprogname" => getprogname, "setprogname" => setprogname,
        "openlog" => openlog, "closelog" => closelog, "setlogmask" => setlogmask, "syslog" => syslog, "vsyslog" => vsyslog,
        "warn" => warn, "warnx" => warnx, "err" => err, "errx" => errx, "vwarn" => vwarn, "vwarnx" => vwarnx, "verr" => verr,
        "verrx" => verrx,
    };
    all.push(("__progname", &PROGRAM.0 as *const AtomicPtr<c_char> as usize));
    extern "C" {
        fn _NSGetEnviron() -> *const *const *const c_char;
    }
    // the variable itself, not what it holds now
    all.push(("environ", unsafe { _NSGetEnviron() } as usize));
    all
}
