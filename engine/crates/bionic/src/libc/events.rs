//! `eventfd` and `timerfd`, and with them `read`, `write` and `close`, which mean something of their own on those.
//!
//! An event counter is one end of a pair of sockets, so that `poll` and `epoll` see it: a byte waits in it while the count is not 0. A timer is
//! a `kqueue` with one timer in it, which is readable when that has gone off.
use super::errno::{self, fail, sys};
use super::{time, Table};
use crate::mac::*;
use crate::table;
use std::collections::HashMap;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};

extern "C" {
    #[link_name = "read"]
    fn mac_read(fd: c_int, to: *mut c_void, n: usize) -> isize;
    #[link_name = "close"]
    fn mac_close(fd: c_int) -> c_int;
    #[link_name = "fcntl"]
    fn mac_fcntl(fd: c_int, what: c_int, ...) -> c_int;
    fn socketpair(domain: c_int, kind: c_int, protocol: c_int, fds: *mut c_int) -> c_int;
    fn send(fd: c_int, from: *const c_void, n: usize, flags: c_int) -> isize;
    fn recv(fd: c_int, to: *mut c_void, n: usize, flags: c_int) -> isize;
    fn poll(all: *mut [u32; 2], n: u32, timeout: c_int) -> c_int;
    fn kqueue() -> c_int;
    fn kevent(queue: c_int, changes: *const Event, n: c_int, events: *mut Event, max: c_int, limit: *const [i64; 2]) -> c_int;
}

const MSG_DONTWAIT: c_int = 0x80;
const O_NONBLOCK: c_int = 4;

#[repr(C)]
struct Event {
    ident: usize,
    filter: i16,
    flags: u16,
    fflags: u32,
    data: isize,
    udata: usize,
}

enum Special {
    /// The other end, the count, and whether each read takes one
    Counter { other: c_int, count: u64, one: bool },
    /// The clock, `it_interval` and the time of the next expiry, both in nanoseconds, whether it repeats by itself, and whether reads wait
    Timer { clock: c_int, interval: u64, next: u64, periodic: bool, wait: bool },
}

/// One bit for each descriptor below 4096: the common ones are told apart without a lock.
static BITS: [AtomicU64; 64] = [const { AtomicU64::new(0) }; 64];

type One = Arc<Mutex<Special>>;

static ALL: Mutex<Option<HashMap<c_int, One>>> = Mutex::new(None);

fn all() -> std::sync::MutexGuard<'static, Option<HashMap<c_int, One>>> {
    let mut a = ALL.lock().unwrap();
    a.get_or_insert_with(HashMap::new);
    a
}

#[inline]
pub fn is_special(fd: c_int) -> bool {
    (fd as u32) < 4096 && BITS[fd as usize / 64].load(Ordering::Relaxed) >> (fd % 64) & 1 != 0
}

fn special(fd: c_int) -> Option<One> {
    if !is_special(fd) {
        return None;
    }
    all().as_ref().unwrap().get(&fd).cloned()
}

unsafe fn keep(fd: c_int, s: Special) -> c_int {
    if fd >= 4096 {
        mac_close(fd);
        return fail(24); // too many open files
    }
    all().as_mut().unwrap().insert(fd, Arc::new(Mutex::new(s)));
    BITS[fd as usize / 64].fetch_or(1 << (fd % 64), Ordering::Relaxed);
    fd
}

pub unsafe extern "C" fn read(fd: c_int, to: *mut c_void, n: usize) -> isize {
    match special(fd) {
        None => sys(mac_read(fd, to, n)),
        Some(_) if n < 8 => fail(errno::EINVAL),
        Some(s) => loop {
            match take(fd, &mut s.lock().unwrap()) {
                Ok(Some(v)) => {
                    (to as *mut u64).write_unaligned(v);
                    return 8;
                }
                Ok(None) => return fail(errno::EAGAIN),
                Err(()) => {}
            }
            let mut p = [fd as u32, 1];
            if poll(&mut p, 1, -1) < 0 {
                return sys(-1);
            }
        },
    }
}

/// The value to read, `None` if there is none and the caller does not wait, an error if it is to wait.
unsafe fn take(fd: c_int, s: &mut Special) -> Result<Option<u64>, ()> {
    match s {
        Special::Counter { count, one, .. } => {
            if *count != 0 {
                let v = if *one { 1 } else { *count };
                *count -= v;
                if *count == 0 {
                    let mut drain = [0u8; 64];
                    while recv(fd, drain.as_mut_ptr().cast(), 64, MSG_DONTWAIT) == 64 {}
                }
                return Ok(Some(v));
            }
            if mac_fcntl(fd, 3) & O_NONBLOCK != 0 {
                Ok(None)
            } else {
                Err(())
            }
        }
        Special::Timer { interval, next, periodic, wait, .. } => {
            let mut e: Event = std::mem::zeroed();
            if kevent(fd, std::ptr::null(), 0, &mut e, 1, &[0, 0]) == 1 {
                let times = e.data.max(1) as u64;
                if *interval != 0 {
                    *next += times * *interval;
                    if !*periodic {
                        // the first time was after another delay than the ones that follow
                        arm(fd, *interval, false);
                        *periodic = true;
                    }
                }
                return Ok(Some(times));
            }
            if *wait {
                Err(())
            } else {
                Ok(None)
            }
        }
    }
}

pub unsafe extern "C" fn write(fd: c_int, from: *const c_void, n: usize) -> isize {
    let Some(s) = special(fd) else {
        if super::files::memfd_write_sealed(fd) {
            return fail(errno::EPERM);
        }
        return sys(crate::mac::write(fd, from, n));
    };
    let mut s = s.lock().unwrap();
    let Special::Counter { other, count, .. } = &mut *s else { return fail(errno::EINVAL) };
    if n < 8 {
        return fail(errno::EINVAL);
    }
    let v = (from as *const u64).read_unaligned();
    if v == u64::MAX {
        return fail(errno::EINVAL);
    }
    let Some(sum) = count.checked_add(v).filter(|&s| s != u64::MAX) else { return fail(errno::EAGAIN) };
    *count = sum;
    if v != 0 {
        // a byte each time, so that one who waits for edges sees one; a full buffer is readable anyway
        errno::kept(|| send(*other, b"!".as_ptr().cast(), 1, MSG_DONTWAIT));
    }
    8
}

pub unsafe extern "C" fn close(fd: c_int) -> c_int {
    if is_special(fd) {
        BITS[fd as usize / 64].fetch_and(!(1 << (fd % 64)), Ordering::Relaxed);
        let s = all().as_mut().unwrap().remove(&fd);
        if let Some(s) = s {
            if let Special::Counter { other, .. } = *s.lock().unwrap() {
                mac_close(other);
            }
        }
    }
    let closed = sys(mac_close(fd));
    if closed == 0 {
        super::sockets::fd_closed(fd);
        super::files::fd_closed(fd);
    }
    closed
}

/// `fcntl` on a timer, which a `kqueue` does not take.
pub unsafe fn control(fd: c_int, what: c_int, argument: usize) -> Option<c_int> {
    let s = special(fd)?;
    let mut s = s.lock().unwrap();
    let Special::Timer { wait, .. } = &mut *s else { return None };
    match what {
        3 => Some(if *wait { 2 } else { 2 | 0o4000 }),
        4 => {
            *wait = argument & 0o4000 == 0;
            Some(0)
        }
        _ => None,
    }
}

unsafe extern "C" fn eventfd(initial: u32, flags: c_int) -> c_int {
    // EFD_SEMAPHORE, EFD_NONBLOCK, EFD_CLOEXEC. Chromium probes with every bit set and expects EINVAL.
    if flags & !(1 | 0o4000 | 0o2000000) != 0 {
        return fail(errno::EINVAL);
    }
    let mut fds = [0; 2];
    if socketpair(1, 1, 0, fds.as_mut_ptr()) != 0 {
        return sys(-1);
    }
    // the other end goes out of the way of the numbers that programs expect to get
    let other = mac_fcntl(fds[1], 67, 700);
    let other = if other < 0 {
        mac_fcntl(fds[1], 2, 1);
        fds[1]
    } else {
        mac_close(fds[1]);
        other
    };
    mac_fcntl(other, 4, O_NONBLOCK);
    if flags & 0o2000000 != 0 {
        mac_fcntl(fds[0], 2, 1);
    }
    if flags & 0o4000 != 0 {
        mac_fcntl(fds[0], 4, O_NONBLOCK);
    }
    let fd = keep(fds[0], Special::Counter { other, count: 0, one: flags & 1 != 0 });
    if fd >= 0 && initial != 0 {
        write(fd, (&(initial as u64) as *const u64).cast(), 8);
    }
    fd
}

unsafe extern "C" fn eventfd_read(fd: c_int, to: *mut u64) -> c_int {
    if read(fd, to.cast(), 8) == 8 {
        0
    } else {
        -1
    }
}

unsafe extern "C" fn eventfd_write(fd: c_int, value: u64) -> c_int {
    if write(fd, (&value as *const u64).cast(), 8) == 8 {
        0
    } else {
        -1
    }
}

unsafe extern "C" fn timerfd_create(clock: c_int, flags: c_int) -> c_int {
    let fd = kqueue();
    if fd < 0 {
        return sys(fd);
    }
    if flags & 0o2000000 != 0 {
        mac_fcntl(fd, 2, 1);
    }
    keep(fd, Special::Timer { clock, interval: 0, next: 0, periodic: false, wait: flags & 0o4000 == 0 })
}

/// Sets the one timer of the queue to go off after `delay` nanoseconds, and then every time that much later if not `once`.
unsafe fn arm(fd: c_int, delay: u64, once: bool) {
    // EVFILT_TIMER, EV_ADD and EV_ONESHOT, NOTE_NSECONDS
    let e = Event { ident: 1, filter: -7, flags: 1 | if once { 0x10 } else { 0 }, fflags: 4, data: delay.max(1) as isize, udata: 0 };
    kevent(fd, &e, 1, std::ptr::null_mut(), 0, std::ptr::null());
}

fn nanoseconds(t: [i64; 2]) -> u64 {
    (t[0].max(0) as u64).saturating_mul(1_000_000_000).saturating_add(t[1] as u64)
}
fn time_of(n: u64) -> [i64; 2] {
    [(n / 1_000_000_000) as i64, (n % 1_000_000_000) as i64]
}

unsafe fn current(fd: c_int, to: *mut [[i64; 2]; 2]) -> c_int {
    let Some(s) = special(fd) else { return fail(errno::EBADF) };
    let s = s.lock().unwrap();
    let Special::Timer { clock, interval, next, .. } = *s else { return fail(errno::EINVAL) };
    let now = time::now(clock);
    let left = match next {
        0 => 0,
        n if n > now => n - now,
        _ if interval != 0 => interval - (now - next) % interval,
        _ => 0,
    };
    to.write([time_of(interval), time_of(left)]);
    0
}

unsafe extern "C" fn timerfd_gettime(fd: c_int, to: *mut [[i64; 2]; 2]) -> c_int {
    current(fd, to)
}

unsafe extern "C" fn timerfd_settime(fd: c_int, flags: c_int, new: *const [[i64; 2]; 2], old: *mut [[i64; 2]; 2]) -> c_int {
    if !old.is_null() && current(fd, old) != 0 {
        return -1;
    }
    let Some(s) = special(fd) else { return fail(errno::EBADF) };
    let mut s = s.lock().unwrap();
    let Special::Timer { clock, interval, next, periodic, .. } = &mut *s else { return fail(errno::EINVAL) };
    let [every, value] = *new;
    // EV_DELETE, which also forgets an expiry that was not read
    let e = Event { ident: 1, filter: -7, flags: 2, fflags: 0, data: 0, udata: 0 };
    errno::kept(|| kevent(fd, &e, 1, std::ptr::null_mut(), 0, std::ptr::null()));
    (*interval, *next, *periodic) = (nanoseconds(every), 0, false);
    let value = nanoseconds(value);
    if value != 0 {
        let now = time::now(*clock);
        let delay = if flags & 1 != 0 { value.saturating_sub(now) } else { value };
        *next = now + delay;
        *periodic = *interval != 0 && delay == *interval;
        arm(fd, delay, !*periodic);
    }
    0
}

/// Calls a function of the C library by its name with the registers of a system call.
pub unsafe fn find(name: &std::ffi::CStr, a: [u64; 6]) -> i64 {
    let f: unsafe extern "C" fn(u64, u64, u64, u64, u64, u64) -> i32 = std::mem::transmute(super::find(name).unwrap());
    f(a[0], a[1], a[2], a[3], a[4], a[5]) as i64
}

pub fn table() -> Table {
    table! {
        "read" => read, "write" => write, "close" => close, "eventfd" => eventfd, "eventfd_read" => eventfd_read, "eventfd_write" => eventfd_write,
        "timerfd_create" => timerfd_create, "timerfd_gettime" => timerfd_gettime, "timerfd_settime" => timerfd_settime,
    }
}
