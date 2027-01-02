//! Clocks and dates. `struct tm` and `struct timespec` are the same; the numbers of the clocks are not.
use super::errno::{self, fail, sys, to_linux, EINTR, EINVAL};
use super::Table;
use crate::mac::*;
use crate::table;

extern "C" {
    #[link_name = "clock_gettime"]
    fn mac_clock_gettime(clock: c_int, to: *mut [i64; 2]) -> c_int;
    #[link_name = "clock_getres"]
    fn mac_clock_getres(clock: c_int, to: *mut [i64; 2]) -> c_int;
    #[link_name = "nanosleep"]
    fn mac_nanosleep(time: *const [i64; 2], left: *mut [i64; 2]) -> c_int;
    #[link_name = "gettimeofday"]
    fn mac_gettimeofday(to: *mut [i64; 2], zone: *mut c_void) -> c_int;
    #[link_name = "strftime"]
    fn mac_strftime(to: *mut c_char, n: usize, format: *const c_char, tm: *const Tm) -> usize;
    fn tzset();
    fn usleep(microseconds: u32) -> c_int;
    fn sleep(seconds: u32) -> u32;
}

/// `struct tm`.
#[repr(C)]
struct Tm {
    fields: [c_int; 9],
    offset: c_long,
    zone: *const c_char,
}

/// macOS's clock for Linux's. The monotonic clock is the one that the runtime's `System.nanoTime` reads.
fn mac_clock(linux: c_int) -> Option<c_int> {
    Some(match linux {
        0 | 5 | 8 => 0,  // real time
        1 | 6 => 8,      // monotonic, without sleep
        2 => 12,         // this process's processor time
        3 => 16,         // this thread's
        4 => 4,          // raw
        7 | 9 => 6,      // since boot, with sleep
        _ => return None,
    })
}

/// A clock of Linux's in nanoseconds.
pub fn now(linux: c_int) -> u64 {
    let mut t = [0i64; 2];
    unsafe { mac_clock_gettime(mac_clock(linux).unwrap_or(8), &mut t) };
    t[0] as u64 * 1_000_000_000 + t[1] as u64
}

pub unsafe extern "C" fn clock_gettime(clock: c_int, to: *mut [i64; 2]) -> c_int {
    match mac_clock(clock) {
        Some(c) => sys(mac_clock_gettime(c, to)),
        None => fail(EINVAL),
    }
}

pub unsafe extern "C" fn clock_getres(clock: c_int, to: *mut [i64; 2]) -> c_int {
    let Some(c) = mac_clock(clock) else { return fail(EINVAL) };
    let mut t = [0; 2];
    let r = sys(mac_clock_getres(c, &mut t));
    if r == 0 && !to.is_null() {
        *to = t;
    }
    r
}

unsafe extern "C" fn clock_settime(_clock: c_int, _time: *const c_void) -> c_int {
    fail(errno::EPERM)
}

pub unsafe extern "C" fn nanosleep(time: *const [i64; 2], left: *mut [i64; 2]) -> c_int {
    sys(mac_nanosleep(time, left))
}

/// Gives the error number back, as this one does.
pub unsafe extern "C" fn clock_nanosleep(clock: c_int, flags: c_int, time: *const [i64; 2], left: *mut [i64; 2]) -> c_int {
    let [seconds, nanoseconds] = *time;
    if mac_clock(clock).is_none() || seconds < 0 || !(0..1_000_000_000).contains(&nanoseconds) {
        return EINVAL;
    }
    errno::kept(|| {
        if flags & 1 == 0 {
            return if mac_nanosleep(time, left) == 0 { 0 } else { to_linux(errno::get()) };
        }
        // TIMER_ABSTIME
        let end = seconds as u64 * 1_000_000_000 + nanoseconds as u64;
        loop {
            let at = now(clock);
            if at >= end {
                return 0;
            }
            let rest = end - at;
            if mac_nanosleep(&[(rest / 1_000_000_000) as i64, (rest % 1_000_000_000) as i64], std::ptr::null_mut()) != 0 {
                return EINTR;
            }
        }
    })
}

unsafe extern "C" fn clock_getcpuclockid(process: c_int, clock: *mut c_int) -> c_int {
    extern "C" {
        fn getpid() -> c_int;
    }
    if process != 0 && process != getpid() {
        return errno::EPERM;
    }
    *clock = 2;
    0
}

pub unsafe extern "C" fn gettimeofday(to: *mut [i64; 2], zone: *mut c_void) -> c_int {
    let r = sys(mac_gettimeofday(to, zone));
    if r == 0 && !to.is_null() {
        (*to)[1] &= 0xffff_ffff; // macOS's microseconds are 32 bits
    }
    r
}

unsafe extern "C" fn settimeofday(_time: *const c_void, _zone: *const c_void) -> c_int {
    fail(errno::EPERM)
}

unsafe extern "C" fn do_usleep(microseconds: u32) -> c_int {
    sys(usleep(microseconds))
}

unsafe extern "C" fn timespec_getres(to: *mut [i64; 2], base: c_int) -> c_int {
    if base == 1 && clock_getres(0, to) == 0 {
        base
    } else {
        0
    }
}

/// macOS's `strftime` lacks `%P`, the small "am" and "pm".
unsafe extern "C" fn strftime(to: *mut c_char, n: usize, format: *const c_char, tm: *const Tm) -> usize {
    let f = std::ffi::CStr::from_ptr(format).to_bytes();
    if !f.windows(2).any(|w| w == b"%P") {
        return mac_strftime(to, n, format, tm);
    }
    let half: &[u8] = if (*tm).fields[2] >= 12 { b"pm" } else { b"am" };
    let mut new = vec![];
    let mut i = 0;
    while i < f.len() {
        if f[i] == b'%' && i + 1 < f.len() {
            new.extend_from_slice(if f[i + 1] == b'P' { half } else { &f[i..i + 2] });
            i += 2;
        } else {
            new.push(f[i]);
            i += 1;
        }
    }
    new.push(0);
    mac_strftime(to, n, new.as_ptr().cast(), tm)
}

unsafe extern "C" fn strftime_l(to: *mut c_char, n: usize, format: *const c_char, tm: *const Tm, _locale: usize) -> usize {
    strftime(to, n, format, tm)
}

/// The variable `timezone`, which on macOS is a function: seconds west of Greenwich.
static mut TIMEZONE: c_long = 0;

unsafe extern "C" fn do_tzset() {
    extern "C" {
        fn time(to: *mut i64) -> i64;
        fn localtime_r(time: *const i64, to: *mut Tm) -> *mut Tm;
    }
    tzset();
    // the offset without daylight saving: of January or of July
    let year = time(std::ptr::null_mut()) / 31_556_952 * 31_556_952;
    let offsets = [year + 86_400, year + 15_778_476].map(|t| {
        let mut tm: Tm = std::mem::zeroed();
        localtime_r(&t, &mut tm);
        -tm.offset
    });
    TIMEZONE = offsets[0].max(offsets[1]);
}

unsafe extern "C" fn stime(_time: *const i64) -> c_int {
    fail(errno::EPERM)
}

pub fn table() -> Table {
    let mut all = table! {
        "clock_gettime" => clock_gettime, "clock_getres" => clock_getres, "clock_settime" => clock_settime, "clock_nanosleep" => clock_nanosleep,
        "clock_getcpuclockid" => clock_getcpuclockid, "nanosleep" => nanosleep, "gettimeofday" => gettimeofday, "settimeofday" => settimeofday,
        "usleep" => do_usleep, "sleep" => sleep, "timespec_getres" => timespec_getres, "strftime" => strftime, "strftime_l" => strftime_l,
        "tzset" => do_tzset, "stime" => stime,
    };
    unsafe {
        do_tzset();
        all.push(("timezone", std::ptr::addr_of!(TIMEZONE) as usize));
    }
    all
}
