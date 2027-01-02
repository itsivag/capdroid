//! What one asks the kernel: limits and facts about the machine, and system calls made by hand.
//!
//! Some libraries call the kernel themselves (`svc #0`), with Linux's numbers. Each such instruction becomes a branch to a few
//! instructions of our own, which hand the registers to `linux_call` and branch back.
use super::{getgid, getuid};
use super::errno::{self, fail, sys};
use super::{events, files, memory, process, signals, sockets, sync, threads, time, Table};
use crate::mac::*;
use crate::table;
use std::sync::atomic::{AtomicU32, Ordering};

extern "C" {
    #[link_name = "getrlimit"]
    fn mac_getrlimit(what: c_int, to: *mut [u64; 2]) -> c_int;
    #[link_name = "setrlimit"]
    fn mac_setrlimit(what: c_int, from: *const [u64; 2]) -> c_int;
    #[link_name = "getrusage"]
    fn mac_getrusage(who: c_int, to: *mut [i64; 18]) -> c_int;
    fn gethostname(to: *mut c_char, n: usize) -> c_int;
    fn getloadavg(to: *mut f64, n: c_int) -> c_int;
    fn getpid() -> c_int;
    fn getppid() -> c_int;
    fn sched_yield() -> c_int;
    static mach_task_self_: c_uint;
    fn task_threads(task: c_uint, list: *mut *mut c_uint, count: *mut c_uint) -> c_int;
    fn thread_get_register_pointer_values(thread: c_uint, sp: *mut usize, count: *mut usize, values: *mut usize) -> c_int;
    fn mach_port_deallocate(task: c_uint, port: c_uint) -> c_int;
    fn vm_deallocate(task: c_uint, address: usize, size: usize) -> c_int;
}

const PAGE: usize = 16384;

// ---- limits

/// macOS's number for Linux's resource.
fn resource(linux: c_int) -> Option<c_int> {
    [0, 1, 2, 3, 4, 5, 7, 8, 6, 5].get(linux as usize).copied()
}
const MAC_UNLIMITED: u64 = i64::MAX as u64;

unsafe extern "C" fn getrlimit(what: c_int, to: *mut [u64; 2]) -> c_int {
    let Some(w) = resource(what) else { return fail(errno::EINVAL) };
    let r = sys(mac_getrlimit(w, to));
    if r == 0 {
        (*to).iter_mut().filter(|v| **v >= MAC_UNLIMITED).for_each(|v| *v = u64::MAX);
    }
    r
}
unsafe extern "C" fn setrlimit(what: c_int, from: *const [u64; 2]) -> c_int {
    let Some(w) = resource(what) else { return fail(errno::EINVAL) };
    let limits = (*from).map(|v| v.min(MAC_UNLIMITED));
    sys(mac_setrlimit(w, &limits))
}
unsafe extern "C" fn prlimit(pid: c_int, what: c_int, new: *const [u64; 2], old: *mut [u64; 2]) -> c_int {
    if pid != 0 && pid != getpid() {
        return fail(errno::EPERM);
    }
    if !old.is_null() && getrlimit(what, old) != 0 || !new.is_null() && setrlimit(what, new) != 0 {
        return -1;
    }
    0
}

/// macOS's `struct rusage` has 32 bits of microseconds, and counts the memory in bytes where Linux counts kilobytes.
pub unsafe fn clean_usage(u: *mut [i64; 18]) {
    (*u)[1] &= 0xffff_ffff;
    (*u)[3] &= 0xffff_ffff;
    (*u)[4] /= 1024;
}
unsafe extern "C" fn getrusage(who: c_int, to: *mut [i64; 18]) -> c_int {
    if who == 1 {
        // RUSAGE_THREAD: only its time is known
        let t = time::now(3);
        *to = [0; 18];
        ((*to)[0], (*to)[1]) = ((t / 1_000_000_000) as i64, (t % 1_000_000_000 / 1000) as i64);
        return 0;
    }
    let r = sys(mac_getrusage(who, to));
    if r == 0 {
        clean_usage(to);
    }
    r
}

// ---- the machine

fn pages() -> (c_long, c_long) {
    let (total, free) = super::proc::memory();
    ((total / PAGE as u64) as c_long, (free / PAGE as u64) as c_long)
}

unsafe extern "C" fn sysconf(what: c_int) -> c_long {
    let limit = |r| {
        let mut l = [0; 2];
        getrlimit(r, &mut l);
        l[0].min(i64::MAX as u64) as c_long
    };
    match what {
        0 => 131072,                 // ARG_MAX
        5 => limit(6),               // CHILD_MAX
        6 => 100,                    // CLK_TCK
        10 => 65536,                 // NGROUPS_MAX
        11 | 27 => limit(7),         // OPEN_MAX, STREAM_MAX
        1..=4 => 99,                 // the limits of `bc` and the like
        9 | 26 => 2048,              // LINE_MAX
        25 => 200809,                // VERSION
        38 => 1024,                  // IOV_MAX
        39 | 40 => PAGE as c_long,   // PAGESIZE
        54 => 0x3fff_ffff,           // SEM_VALUE_MAX
        37 => i32::MAX as c_long,    // ATEXIT_MAX
        71 | 72 => 1024,             // GETGR_R_SIZE_MAX, GETPW_R_SIZE_MAX
        73 => 256,                   // LOGIN_NAME_MAX
        74 => 4,                     // THREAD_DESTRUCTOR_ITERATIONS
        75 => 128,                   // THREAD_KEYS_MAX
        76 => 16384,                 // THREAD_STACK_MIN
        78 => 32,                    // TTY_NAME_MAX
        79..=83 | 85 | 100 | 107..=110 | 114 | 118 | 127 => 200809, // threads, timers and the like are there
        96 | 97 => super::proc::processors() as c_long,
        98 => pages().0,
        99 => pages().1,
        111 => 255,                  // HOST_NAME_MAX
        121 => 40,                   // SYMLOOP_MAX
        148 | 151 => 64,             // sizes of the caches' lines
        143..=157 => 0,
        _ => fail(errno::EINVAL),
    }
}

unsafe extern "C" fn getpagesize() -> c_int {
    PAGE as c_int
}
unsafe extern "C" fn get_nprocs() -> c_int {
    super::proc::processors() as c_int
}
unsafe extern "C" fn get_phys_pages() -> c_long {
    pages().0
}
unsafe extern "C" fn get_avphys_pages() -> c_long {
    pages().1
}

static RANDOM: std::sync::OnceLock<[u8; 16]> = std::sync::OnceLock::new();

unsafe extern "C" fn getauxval(what: u64) -> u64 {
    match what {
        6 => PAGE as u64,
        11 => getuid() as u64,
        12 => getuid() as u64,
        13 => getgid() as u64,
        14 => getgid() as u64,
        15 => c"aarch64".as_ptr() as u64,
        16 => super::HWCAP,
        17 => 100,
        23 => 0,
        25 => RANDOM.get_or_init(|| {
            let mut r = [0; 16];
            process::arc4random_buf(r.as_mut_ptr().cast(), 16);
            r
        })
        .as_ptr() as u64,
        26 => super::HWCAP2,
        31 => c"/system/bin/app_process64".as_ptr() as u64,
        _ => {
            errno::set(errno::ENOENT);
            0
        }
    }
}

unsafe extern "C" fn uname(to: *mut [[u8; 65]; 6]) -> c_int {
    *to = [[0; 65]; 6];
    for (field, text) in (*to).iter_mut().zip(["Linux", "localhost", "6.1.99-capdroid", "#1 SMP PREEMPT", "aarch64", "localdomain"]) {
        field[..text.len()].copy_from_slice(text.as_bytes());
    }
    0
}

#[repr(C)]
struct Facts {
    uptime: i64,
    loads: [u64; 3],
    total: u64,
    free: u64,
    shared: u64,
    buffers: u64,
    swap: u64,
    swap_free: u64,
    processes: u16,
    pad: [u16; 3],
    high: u64,
    high_free: u64,
    unit: u32,
}

unsafe extern "C" fn sysinfo(to: *mut Facts) -> c_int {
    let mut loads = [0f64; 3];
    getloadavg(loads.as_mut_ptr(), 3);
    let (total, free) = super::proc::memory();
    to.write(Facts {
        uptime: super::proc::uptime() as i64, loads: loads.map(|l| (l * 65536.0) as u64), total, free, shared: 0, buffers: 0, swap: 0,
        swap_free: 0, processes: 1, pad: [0; 3], high: 0, high_free: 0, unit: 1,
    });
    0
}

unsafe extern "C" fn do_gethostname(to: *mut c_char, n: usize) -> c_int {
    sys(gethostname(to, n))
}

unsafe extern "C" fn getrandom(to: *mut c_void, n: usize, flags: c_uint) -> isize {
    if flags > 7 {
        return fail(errno::EINVAL);
    }
    process::arc4random_buf(to, n);
    n as isize
}

unsafe extern "C" fn getentropy(to: *mut c_void, n: usize) -> c_int {
    if n > 256 {
        return fail(errno::EIO);
    }
    process::arc4random_buf(to, n);
    0
}

// ---- system calls by number

/// Linux's futex. Waking cannot say how many it woke: 1 stands for "someone".
unsafe fn futex(at: *const AtomicU32, op: c_int, value: u32, limit: *const [i64; 2]) -> i64 {
    if at as usize % 4 != 0 {
        return -(errno::EINVAL as i64);
    }
    let at = &*at;
    match op & 127 {
        0 | 9 => {
            if at.load(Ordering::SeqCst) != value {
                return -(errno::EAGAIN as i64);
            }
            // FUTEX_WAIT takes a length of time, FUTEX_WAIT_BITSET a time on one of two clocks
            let clock = if op & 256 != 0 { 0 } else { 1 };
            let end;
            let until = if limit.is_null() {
                None
            } else if op & 127 == 9 {
                Some((clock, limit))
            } else {
                let [s, n] = *limit;
                let t = time::now(1).saturating_add((s.max(0) as u64).saturating_mul(1_000_000_000).saturating_add(n as u64));
                end = [(t / 1_000_000_000) as i64, (t % 1_000_000_000) as i64];
                Some((1, &end as *const [i64; 2]))
            };
            -(sync::wait(at, value, until) as i64)
        }
        1 | 10 => {
            if value > 16 {
                return sync::wake(at, true) as i64;
            }
            (0..value).take_while(|_| sync::wake(at, false)).count() as i64
        }
        // FUTEX_REQUEUE: all are woken, and those that are not due find that out by looking
        3 | 4 => sync::wake(at, true) as i64,
        _ => -(errno::ENOSYS as i64),
    }
}

/// Makes every other thread pass a memory barrier: asking for a thread's registers does.
unsafe fn barrier_on_all_threads() {
    let (mut list, mut count) = (std::ptr::null_mut::<c_uint>(), 0);
    if task_threads(mach_task_self_, &mut list, &mut count) != 0 {
        return;
    }
    for i in 0..count as usize {
        let (mut sp, mut n, mut values) = (0, 128, [0usize; 128]);
        thread_get_register_pointer_values(*list.add(i), &mut sp, &mut n, values.as_mut_ptr());
        mach_port_deallocate(mach_task_self_, *list.add(i));
    }
    vm_deallocate(mach_task_self_, list as usize, count as usize * 4);
}

/// The kernel's `struct sigaction`, which is not the C library's: handler, flags, restorer, mask.
unsafe fn kernel_sigaction(signal: c_int, new: *const [u64; 4], old: *mut [u64; 4]) -> c_int {
    let new = new.as_ref().map(|k| signals::Action { handler: k[0] as usize, flags: k[1] as c_int, restorer: k[2] as usize, mask: k[3] });
    let mut before = signals::Action { flags: 0, handler: 0, mask: 0, restorer: 0 };
    let r = signals::sigaction(signal, new.as_ref().map_or(std::ptr::null(), |n| n), &mut before);
    if r == 0 && !old.is_null() {
        *old = [before.handler as u64, before.flags as u32 as u64, before.restorer as u64, before.mask];
    }
    r
}

/// A system call of Linux's arm64 numbers, as the kernel does it: what it returns, or minus the error number.
unsafe fn linux(number: u64, a: [u64; 6]) -> i64 {
    let fd = a[0] as c_int;
    let path = |i: usize| a[i] as *const c_char;
    // what our own C functions do, in the kernel's form
    let before = errno::get();
    errno::set(0);
    let r: i64 = match number {
        19..=25 | 29 | 34 | 35 | 46 | 48 | 57 | 59 | 62 | 65..=68 | 73 | 78..=80 | 82 | 279 => files::fcntl_free(number, a),
        // Cronet asks for a timer by the system call, not by `timerfd_create`
        85 => events::find(c"timerfd_create", a),
        86 => events::find(c"timerfd_settime", a),
        87 => events::find(c"timerfd_gettime", a),
        56 => files::openat(fd, path(1), a[2] as c_int, a[3] as c_uint) as i64,
        63 => events::read(fd, a[1] as _, a[2] as usize) as i64,
        64 => events::write(fd, a[1] as _, a[2] as usize) as i64,
        93 => {
            let exit: unsafe extern "C" fn(*mut c_void) -> ! = std::mem::transmute(super::find(c"pthread_exit").unwrap());
            exit(a[0] as _)
        }
        94 => {
            extern "C" {
                fn _exit(code: c_int) -> !;
            }
            _exit(a[0] as c_int)
        }
        96 => threads::tid() as i64,
        98 => {
            errno::set(before);
            return futex(a[0] as _, a[1] as c_int, a[2] as u32, a[3] as _);
        }
        101 => time::nanosleep(a[0] as _, a[1] as _) as i64,
        113 => time::clock_gettime(a[0] as c_int, a[1] as _) as i64,
        114 => time::clock_getres(a[0] as c_int, a[1] as _) as i64,
        115 => {
            let e = time::clock_nanosleep(a[0] as c_int, a[1] as c_int, a[2] as _, a[3] as _);
            errno::set(e);
            -((e != 0) as i64)
        }
        122 => 0,
        123 => {
            let size = (a[1] as usize).min(8);
            let mask = (1u64 << super::proc::processors().min(63)) - 1;
            std::ptr::copy_nonoverlapping(mask.to_le_bytes().as_ptr(), a[2] as *mut u8, size);
            size as i64
        }
        124 => sched_yield() as i64,
        129 => signals::kill(fd, a[1] as c_int) as i64,
        130 => signals::tgkill(0, fd, a[1] as c_int) as i64,
        131 => signals::tgkill(fd, a[1] as c_int, a[2] as c_int) as i64,
        134 => kernel_sigaction(fd, a[1] as _, a[2] as _) as i64,
        135 => signals::sigprocmask(a[0] as c_int, a[1] as _, a[2] as _) as i64,
        160 => uname(a[0] as _) as i64,
        167 => process::prctl(a[0] as c_int, a[1] as usize, a[2] as usize, a[3] as usize, a[4] as usize) as i64,
        169 => time::gettimeofday(a[0] as _, a[1] as _) as i64,
        172 => getpid() as i64,
        173 => getppid() as i64,
        174 => getuid() as i64,
        175 => getuid() as i64,
        176 => getgid() as i64,
        177 => getgid() as i64,
        178 => threads::tid() as i64,
        179 => sysinfo(a[0] as _) as i64,
        198..=212 | 242 => sockets::by_number(number, a),
        215 | 222 | 226 | 227 | 228 | 233 => match number {
            215 => sys(crate::mac::munmap(a[0] as _, a[1] as usize)) as i64,
            222 => memory::mmap(a[0] as _, a[1] as usize, a[2] as c_int, a[3] as c_int, a[4] as c_int, a[5] as i64) as i64,
            226 => memory::mprotect(a[0] as _, a[1] as usize, a[2] as c_int) as i64,
            233 => memory::madvise(a[0] as _, a[1] as usize, a[2] as c_int) as i64,
            _ => 0, // msync and mlock: nothing to do for a caller that only wishes
        },
        278 => getrandom(a[0] as _, a[1] as usize, a[2] as c_uint) as i64,
        // membarrier: ask, the two private expedited commands and their registrations
        283 => match a[0] {
            0 => 8 | 16,
            8 => {
                barrier_on_all_threads();
                0
            }
            16 => 0,
            _ => fail(errno::EINVAL),
        },
        _ => fail(errno::ENOSYS),
    };
    let result = if r == -1 && errno::get() != 0 { -(errno::get() as i64) } else { r };
    errno::set(before);
    result
}

/// `syscall(2)`: the same, with the error in `errno`.
unsafe extern "C" fn syscall(number: u64, a: u64, b: u64, c: u64, d: u64, e: u64, f: u64) -> i64 {
    let r = linux(number, [a, b, c, d, e, f]);
    if (-4095..0).contains(&r) {
        fail(-r as c_int)
    } else {
        r
    }
}

// ---- `svc #0`

unsafe extern "C" fn from_svc(number: u64, registers: *const [u64; 6]) -> i64 {
    linux(number, *registers)
}

/// Where the branches lead, by way of a few instructions that saved x30 and x17. The kernel changes nothing but x0, so all else is kept.
#[unsafe(naked)]
unsafe extern "C" fn entry() {
    std::arch::naked_asm!(
        "stp x29, x30, [sp, #-16]!",
        "sub sp, sp, #672",
        "stp x0, x1, [sp, #0]", "stp x2, x3, [sp, #16]", "stp x4, x5, [sp, #32]", "stp x6, x7, [sp, #48]",
        "stp x8, x9, [sp, #64]", "stp x10, x11, [sp, #80]", "stp x12, x13, [sp, #96]", "stp x14, x15, [sp, #112]",
        "mrs x9, nzcv", "stp x16, x9, [sp, #128]", "str x18, [sp, #144]",
        "stp q0, q1, [sp, #160]", "stp q2, q3, [sp, #192]", "stp q4, q5, [sp, #224]", "stp q6, q7, [sp, #256]",
        "stp q8, q9, [sp, #288]", "stp q10, q11, [sp, #320]", "stp q12, q13, [sp, #352]", "stp q14, q15, [sp, #384]",
        "stp q16, q17, [sp, #416]", "stp q18, q19, [sp, #448]", "stp q20, q21, [sp, #480]", "stp q22, q23, [sp, #512]",
        "stp q24, q25, [sp, #544]", "stp q26, q27, [sp, #576]", "stp q28, q29, [sp, #608]", "stp q30, q31, [sp, #640]",
        "mov x0, x8", "mov x1, sp",
        "bl {call}",
        "ldp q0, q1, [sp, #160]", "ldp q2, q3, [sp, #192]", "ldp q4, q5, [sp, #224]", "ldp q6, q7, [sp, #256]",
        "ldp q8, q9, [sp, #288]", "ldp q10, q11, [sp, #320]", "ldp q12, q13, [sp, #352]", "ldp q14, q15, [sp, #384]",
        "ldp q16, q17, [sp, #416]", "ldp q18, q19, [sp, #448]", "ldp q20, q21, [sp, #480]", "ldp q22, q23, [sp, #512]",
        "ldp q24, q25, [sp, #544]", "ldp q26, q27, [sp, #576]", "ldp q28, q29, [sp, #608]", "ldp q30, q31, [sp, #640]",
        "ldp x16, x9, [sp, #128]", "msr nzcv, x9", "ldr x18, [sp, #144]",
        "ldp x2, x3, [sp, #16]", "ldp x4, x5, [sp, #32]", "ldp x6, x7, [sp, #48]",
        "ldp x8, x9, [sp, #64]", "ldp x10, x11, [sp, #80]", "ldp x12, x13, [sp, #96]", "ldp x14, x15, [sp, #112]",
        "ldr x1, [sp, #8]",
        "add sp, sp, #672",
        "ldp x29, x30, [sp], #16",
        "ret",
        call = sym from_svc,
    )
}

const SVC: u32 = 0xd400_0001;
const STUB: usize = 32;

/// Room within the reach of a branch (128 MB) of `code`.
unsafe fn room_near(code: usize, size: usize) -> Option<usize> {
    let reach = 120 << 20;
    for step in 1..60 {
        for hint in [code.wrapping_add(step << 21), code.wrapping_sub(step << 21)] {
            let p = mmap(hint as *mut c_void, size, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANON, -1, 0);
            if p == MAP_FAILED {
                continue;
            }
            if (p as usize).abs_diff(code) < reach {
                return Some(p as usize);
            }
            crate::mac::munmap(p, size);
        }
    }
    None
}

fn branch(from: usize, to: usize) -> u32 {
    0x1400_0000 | ((to.wrapping_sub(from) as isize >> 2) as u32 & 0x03ff_ffff)
}

/// Replaces the instructions that are `wanted` by branches to stubs of their own, which `fill` writes. Each call takes new pages:
/// those of an earlier one may be running.
fn redirect(code: &mut [u32], wanted: impl Fn(u32) -> bool, fill: impl Fn(&mut [u32; STUB / 4], u32, usize, usize)) {
    let found: Vec<usize> = code.iter().enumerate().filter(|(_, &i)| wanted(i)).map(|(n, _)| n).collect();
    let Some(&first) = found.first() else { return };
    let size = (found.len() * STUB).next_multiple_of(PAGE);
    let Some(stubs) = (unsafe { room_near(&code[first] as *const u32 as usize, size) }) else {
        return super::log(6, "linker", "no room near a library for its stubs: it may fail");
    };
    for (k, n) in found.into_iter().enumerate() {
        let (stub, site) = (stubs + k * STUB, &code[n] as *const u32 as usize);
        fill(unsafe { &mut *(stub as *mut [u32; STUB / 4]) }, code[n], stub, site + 4);
        code[n] = branch(site, stub);
    }
    unsafe {
        mprotect(stubs as *mut c_void, size, PROT_READ | PROT_EXEC);
        sys_icache_invalidate(stubs as *mut c_void, size);
    }
}

/// Replaces what macOS does not let a program do, in a library's code that is not yet executable: `svc #0` by branches to stubs, and
/// the reading of registers about the processor, which Linux answers for a program, by answers of our own.
pub fn system_calls(code: &mut [u32]) {
    for i in code.iter_mut() {
        // the `ID_` registers: no optional features are claimed there (`getauxval` says which there are)
        if *i & 0xffff_f000 == 0xd538_0000 {
            *i = 0xaa1f_03e0 | *i & 31; // mov xN, xzr
        }
    }
    // CTR_EL0, about the caches: lines of 64 bytes
    redirect(code, |i| i & !31 == 0xd53b_0020, |to, read, stub, back| {
        let n = read & 31;
        *to = [0xd298_0080 | n, 0xf2b0_8880 | n, branch(stub + 8, back), 0, 0, 0, 0, 0];
    });
    redirect(code, |i| i == SVC, |to, _, stub, back| {
        // stp x30, x17, [sp, #-16]!; ldr x17, entry; blr x17; ldp x30, x17, [sp], #16; b back
        *to = [0xa9bf_47fe, 0x5800_00b1, 0xd63f_0220, 0xa8c1_47fe, branch(stub + 16, back), 0xd503_201f, 0, 0];
        unsafe { *(to.as_mut_ptr().add(6) as *mut usize) = entry as *const () as usize };
    });
}

/// Whether an instruction writes to memory through a register other than the stack pointer. Exclusive stores are not counted: they
/// only work beside their exclusive load.
fn stores(i: u32) -> bool {
    if i & 0x0a00_0000 != 0x0800_0000 || i >> 5 & 31 == 31 {
        return false;
    }
    let (vector, load) = (i >> 26 & 1 == 1, i >> 22 & 1 == 1);
    match i >> 28 & 3 {
        0 if vector => !load,
        // store-release, and compare-and-swap, whose "load" bit is its order
        0 => i >> 23 & 1 == 1 && (i >> 21 & 1 == 1 || !load) || i >> 31 == 0 && i >> 21 & 0x7 == 1,
        1 => i >> 24 & 1 == 1 && i >> 22 & 3 == 0,
        2 => !load,
        _ => {
            // atomic operations (all but the load-acquire among them), then plain stores
            let atomic = i >> 24 & 1 == 0 && i >> 21 & 1 == 1 && i >> 10 & 3 == 0 && !vector;
            if atomic {
                !(i >> 12 & 15 == 0b1100 && i >> 16 & 31 == 31)
            } else if vector {
                !load
            } else {
                i >> 22 & 3 == 0
            }
        }
    }
}

/// For code that shares a page with data it writes to: each store runs outside the page, so that the page can be writable meanwhile.
pub fn stores_outside(code: &mut [u32]) {
    redirect(code, stores, |to, store, stub, back| {
        to[0] = store;
        to[1] = branch(stub + 4, back);
    });
}

pub fn table() -> Table {
    table! {
        "getrlimit" => getrlimit, "getrlimit64" => getrlimit, "setrlimit" => setrlimit, "setrlimit64" => setrlimit, "prlimit" => prlimit,
        "prlimit64" => prlimit, "getrusage" => getrusage, "sysconf" => sysconf, "getpagesize" => getpagesize, "get_nprocs" => get_nprocs,
        "get_nprocs_conf" => get_nprocs, "get_phys_pages" => get_phys_pages, "get_avphys_pages" => get_avphys_pages,
        "getauxval" => getauxval, "uname" => uname, "sysinfo" => sysinfo, "gethostname" => do_gethostname, "getrandom" => getrandom,
        "getentropy" => getentropy, "syscall" => syscall,
    }
}
