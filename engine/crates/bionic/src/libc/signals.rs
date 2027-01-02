//! Signals: Linux's numbers and structures.
//!
//! macOS has no signal for Linux's 16 (`SIGSTKFLT`) and none of the real-time ones (32 to 64). Those travel on `SIGEMT`, with a note of which
//! was meant in the place of the thread they are for. `SIGPWR`, which garbage collectors use to stop threads, is macOS's `SIGINFO`.
use super::errno::{self, fail, sys, to_linux, EAGAIN, EINTR, EINVAL, ESRCH};
use super::{threads, time, Table};
use crate::mac::*;
use crate::table;
use std::sync::atomic::{AtomicPtr, AtomicU64, AtomicUsize, Ordering::*};
use std::sync::OnceLock;

extern "C" {
    #[link_name = "kill"]
    fn mac_kill(pid: c_int, signal: c_int) -> c_int;
    fn killpg(group: c_int, signal: c_int) -> c_int;
    fn pthread_kill(thread: usize, signal: c_int) -> c_int;
    #[link_name = "pthread_sigmask"]
    fn mac_sigmask(how: c_int, new: *const u32, old: *mut u32) -> c_int;
    #[link_name = "sigsuspend"]
    fn mac_sigsuspend(mask: *const u32) -> c_int;
    #[link_name = "sigpending"]
    fn mac_sigpending(set: *mut u32) -> c_int;
    #[link_name = "sigwait"]
    fn mac_sigwait(set: *const u32, signal: *mut c_int) -> c_int;
    #[link_name = "sigaltstack"]
    fn mac_sigaltstack(new: *const MacStack, old: *mut MacStack) -> c_int;
    fn __sigreturn(context: usize, what: c_int, token: usize) -> c_int;
    fn getpid() -> c_int;
    fn setitimer(which: c_int, new: *const Interval, old: *mut Interval) -> c_int;
    fn getitimer(which: c_int, now: *mut Interval) -> c_int;
    fn alarm(seconds: u32) -> u32;
    fn pause() -> c_int;
    fn nanosleep(time: *const [i64; 2], left: *mut [i64; 2]) -> c_int;
}

const SIGBUS_MAC: c_int = 10;
const SIGSEGV: c_int = 11; // the same number on both
const CARRIER: c_int = 7; // SIGEMT

/// Linux's numbers 1 to 31 in macOS's; 0 for what travels on the carrier.
const STANDARD: [u8; 32] = [0, 1, 2, 3, 4, 5, 6, 10, 8, 9, 30, 11, 31, 13, 14, 15, 0, 20, 19, 17, 18, 21, 22, 16, 24, 25, 26, 27, 28, 23, 29, 12];

pub fn mac_number(linux: c_int) -> c_int {
    STANDARD.get(linux as usize).map_or(0, |&m| m as c_int)
}

pub fn linux_number(mac: c_int) -> c_int {
    STANDARD.iter().position(|&m| m as c_int == mac && m != 0).map_or(0, |i| i as c_int)
}

fn carried(linux: c_int) -> bool {
    (1..=64).contains(&linux) && mac_number(linux) == 0
}

const CARRIED_SET: u64 = !0 << 31 | 1 << 15;

fn bit(linux: c_int) -> u64 {
    1 << (linux - 1)
}

/// The set of signals macOS has, from Linux's set.
fn mac_set(linux: u64) -> u32 {
    (1..32).filter(|&s| linux & bit(s) != 0 && mac_number(s) != 0).fold(0, |m, s| m | 1 << (mac_number(s) - 1))
}

fn linux_set(mac: u32) -> u64 {
    (1..32).filter(|&s| mac >> (s - 1) & 1 != 0 && linux_number(s) != 0).fold(0, |l, s| l | bit(linux_number(s)))
}

// ---- what the guest asked for

/// Linux's `sigaction` as Android's `struct` has it on 64 bits.
#[repr(C)]
#[derive(Clone, Copy)]
pub struct Action {
    pub flags: c_int,
    pub handler: usize,
    pub mask: u64,
    pub restorer: usize,
}

struct Kept {
    handler: AtomicUsize,
    flags: AtomicUsize,
    mask: AtomicU64,
}

static ACTIONS: [Kept; 65] = [const { Kept { handler: AtomicUsize::new(0), flags: AtomicUsize::new(0), mask: AtomicU64::new(0) } }; 65];

const SA_NOCLDSTOP: c_int = 1;
const SA_NOCLDWAIT: c_int = 2;
const SA_SIGINFO: c_int = 4;
const SA_ONSTACK: c_int = 0x0800_0000;
const SA_RESTART: c_int = 0x1000_0000;
const SA_NODEFER: c_int = 0x4000_0000;
const SA_RESETHAND: c_int = 0x8000_0000u32 as c_int;

/// macOS's `struct sigaction`.
#[repr(C)]
#[derive(Clone, Copy)]
struct MacAction {
    handler: usize,
    mask: u32,
    flags: c_int,
}

type SetAction = unsafe extern "C" fn(c_int, *const MacAction, *mut MacAction) -> c_int;

/// The process's `sigaction`: the runtime may have put its own in front of macOS's, to share signals with it.
static F: OnceLock<usize> = OnceLock::new();

/// For a program that has a `sigaction` of its own, which has to hear of the guest's handlers. Before the first of those.
pub fn set_sigaction(f: usize) {
    let _ = F.set(f);
}

unsafe fn set_action() -> SetAction {
    let f = *F.get_or_init(|| dlsym(RTLD_DEFAULT, c"sigaction".as_ptr()) as usize);
    std::mem::transmute(f)
}

/// What the host had for the faults before the guest's library came: a fault that is not the guest's to handle goes there.
static HOST: [OnceLock<MacAction>; 32] = [const { OnceLock::new() }; 32];

fn is_fault(mac: c_int) -> bool {
    mac == 11 || mac == SIGBUS_MAC
}

unsafe fn install(mac: c_int, flags: c_int, mask: u64) -> c_int {
    let mut m = MacAction { handler: trampoline as *const () as usize, mask: mac_set(mask), flags: 0x40 }; // SA_SIGINFO
    for (linux, bsd) in [(SA_ONSTACK, 1), (SA_RESTART, 2), (SA_RESETHAND, 4), (SA_NOCLDSTOP, 8), (SA_NODEFER, 0x10), (SA_NOCLDWAIT, 0x20)] {
        if flags & linux != 0 && !(is_fault(mac) && linux == SA_RESETHAND) {
            m.flags |= bsd;
        }
    }
    let mut before: MacAction = std::mem::zeroed();
    let r = set_action()(mac, &m, &mut before);
    if r == 0 && is_fault(mac) && before.handler != m.handler {
        let _ = HOST[mac as usize].set(before);
    }
    r
}

/// So that a signal on the carrier that nobody asked for does not end the process.
pub fn carrier_ready() {
    static DONE: OnceLock<()> = OnceLock::new();
    DONE.get_or_init(|| unsafe {
        install(CARRIER, SA_ONSTACK | SA_RESTART, 0);
    });
}

pub unsafe extern "C" fn sigaction(signal: c_int, new: *const Action, old: *mut Action) -> c_int {
    if !(1..=64).contains(&signal) || !new.is_null() && (signal == 9 || signal == 19) {
        return fail(EINVAL);
    }
    let kept = &ACTIONS[signal as usize];
    let before = Action { flags: kept.flags.load(Acquire) as c_int, handler: kept.handler.load(Acquire), mask: kept.mask.load(Acquire), restorer: 0 };
    if !new.is_null() {
        let a = *new;
        kept.flags.store(a.flags as u32 as usize, Release);
        kept.mask.store(a.mask, Release);
        kept.handler.store(a.handler, Release);
        let mac = mac_number(signal);
        if mac == 0 {
            carrier_ready();
        } else if signal != 9 && signal != 19 {
            if signal == SIGSEGV {
                // macOS says SIGBUS where Linux says SIGSEGV for memory that may not be used so: both must come here
                let flags = if a.handler > 1 { a.flags } else { SA_ONSTACK };
                if a.handler > 1 && install(SIGBUS_MAC, flags, a.mask) != 0 {
                    return sys(-1);
                }
            }
            // faults stay with us as long as the guest ever asked: pages of code and data are changed over there
            let ours = a.handler > 1 || is_fault(mac) && HOST[mac as usize].get().is_some();
            let r = if ours {
                install(mac, a.flags, a.mask)
            } else {
                let m = MacAction { handler: a.handler, mask: 0, flags: if a.flags & SA_NOCLDWAIT != 0 { 0x20 } else { 0 } };
                set_action()(mac, &m, std::ptr::null_mut())
            };
            if r != 0 {
                return sys(r);
            }
        }
    }
    if !old.is_null() {
        *old = before;
    }
    0
}

unsafe fn handle(signal: c_int, handler: extern "C" fn(c_int), old_flags: c_int) -> usize {
    let new = Action { flags: old_flags, handler: handler as *const () as usize, mask: if signal <= 64 && signal > 0 { bit(signal) } else { 0 }, restorer: 0 };
    let mut old = new;
    if sigaction(signal, &new, &mut old) != 0 {
        return usize::MAX; // SIG_ERR
    }
    old.handler
}

unsafe extern "C" fn signal(number: c_int, handler: usize) -> usize {
    let new = Action { flags: SA_RESTART, handler, mask: 0, restorer: 0 };
    let mut old = new;
    if sigaction(number, &new, &mut old) != 0 {
        return usize::MAX;
    }
    old.handler
}

unsafe extern "C" fn sysv_signal(number: c_int, handler: extern "C" fn(c_int)) -> usize {
    handle(number, handler, SA_RESETHAND | SA_NODEFER)
}

// ---- delivery

// how many of the guest's handlers are running on this thread, as far as their returns tell
thread_local!(static HANDLING: std::cell::Cell<u32> = const { std::cell::Cell::new(0) });

/// For a `longjmp` to where the stack is at `sp`. macOS notes that a thread is on its alternate stack until the handler returns: one that
/// jumps out has to say so itself, or later signals come on the normal stack and the thread cannot give its alternate one up.
unsafe fn leave_alternate_stack(sp: usize) {
    if HANDLING.get() == 0 {
        return;
    }
    let mut stack = MacStack { base: 0, size: 0, flags: 0 };
    mac_sigaltstack(std::ptr::null(), &mut stack);
    if stack.flags & 1 != 0 && sp.wrapping_sub(stack.base) >= stack.size {
        // UC_RESET_ALT_STACK
        __sigreturn(0, 0x8000_0000u32 as c_int, 0);
    }
    HANDLING.set(0);
}

/// Linux's `siginfo_t`: number, error, code, padding and a union of 112 bytes.
#[repr(C)]
struct Info {
    signal: c_int,
    error: c_int,
    code: c_int,
    pad: c_int,
    fields: [u64; 14],
}

/// Linux's `ucontext_t` on arm64.
#[repr(C, align(16))]
struct Context {
    flags: u64,
    link: u64,
    stack: [u64; 3],
    mask: u64,
    unused: [u64; 15],
    pad: u64,
    fault: u64,
    registers: [u64; 31],
    sp: u64,
    pc: u64,
    pstate: u64,
    reserved: Reserved,
}

/// The one record that handlers look for in the reserved room: the vector registers.
#[repr(C, align(16))]
struct Reserved {
    magic: u32,
    size: u32,
    status: u32,
    control: u32,
    vectors: [u128; 32],
    rest: [u64; 446],
}

/// macOS's `__darwin_mcontext64`.
#[repr(C)]
struct Machine {
    fault: u64,
    syndrome: u32,
    exception: u32,
    registers: [u64; 31],
    sp: u64,
    pc: u64,
    cpsr: u32,
    flags: u32,
    padding: u64,
    vectors: [u128; 32],
    status: u32,
    control: u32,
}

/// macOS's `ucontext_t`.
#[repr(C)]
struct MacContext {
    on_stack: c_int,
    mask: u32,
    stack: MacStack,
    link: usize,
    size: usize,
    machine: *mut Machine,
}

unsafe extern "C" fn trampoline(mac: c_int, info: *const u8, context: *mut MacContext) {
    let machine = &*(*context).machine;
    if is_fault(mac) && crate::loader::capdroid_native_fault(*(info.add(24) as *const usize), machine.pc as usize) {
        return;
    }
    let before = errno::get();
    if mac == CARRIER {
        carry(context);
    } else {
        // memory that may not be used so is Linux's SIGSEGV
        let refused = mac == SIGBUS_MAC && refused(*(info.add(24) as *const usize), machine.syndrome);
        let linux = if refused { SIGSEGV } else { linux_number(mac) };
        if linux != 0 && ACTIONS[linux as usize].handler.load(Acquire) > 1 {
            deliver(linux, info, context);
        } else if let Some(host) = HOST.get(mac as usize).and_then(OnceLock::get) {
            forward(mac, *host, info, context);
        }
    }
    errno::set(before);
}

/// Whether there is memory at `address` that does not allow what the processor's syndrome says was tried.
unsafe fn refused(address: usize, syndrome: u32) -> bool {
    extern "C" {
        static mach_task_self_: c_uint;
        fn mach_vm_region(task: c_uint, at: *mut u64, size: *mut u64, flavor: c_int, info: *mut c_int, count: *mut c_uint, object: *mut c_uint) -> c_int;
    }
    let (mut from, mut size, mut info, mut count, mut object) = (address as u64, 0u64, [0i32; 9], 9u32, 0u32);
    if mach_vm_region(mach_task_self_, &mut from, &mut size, 9, info.as_mut_ptr(), &mut count, &mut object) != 0 || from as usize > address {
        return false;
    }
    // the class says whether an instruction was fetched; bit 6 whether data was written
    let needed = if matches!(syndrome >> 26, 0x20 | 0x21) { 4 } else if syndrome & 0x40 != 0 { 2 } else { 1 };
    info[0] & needed == 0
}

/// A fault that the guest does not handle: the host's business, or the end.
unsafe fn forward(mac: c_int, host: MacAction, info: *const u8, context: *mut MacContext) {
    match host.handler {
        0 | 1 => {
            set_action()(mac, &host, std::ptr::null_mut()); // the instruction runs again and faults for good
        }
        f if host.flags & 0x40 != 0 => std::mem::transmute::<usize, unsafe extern "C" fn(c_int, *const u8, *mut MacContext)>(f)(mac, info, context),
        f => std::mem::transmute::<usize, extern "C" fn(c_int)>(f)(mac),
    }
}

/// Calls the guest's handler with Linux's structures, and takes back what it changed in them.
unsafe fn deliver(linux: c_int, mac_info: *const u8, context: *mut MacContext) {
    let kept = &ACTIONS[linux as usize];
    let (handler, flags) = (kept.handler.load(Acquire), kept.flags.load(Acquire) as c_int);
    if flags & SA_RESETHAND != 0 {
        kept.handler.store(0, Release);
    }
    let slot = threads::find(pthread_self() as usize);
    let blocked = slot.map(|s| s.blocked.load(Acquire));
    if let Some(s) = slot {
        let more = kept.mask.load(Acquire) | if flags & SA_NODEFER == 0 { bit(linux) } else { 0 };
        s.blocked.fetch_or(more & CARRIED_SET, AcqRel);
    }
    HANDLING.set(HANDLING.get() + 1);
    if flags & SA_SIGINFO == 0 {
        std::mem::transmute::<usize, extern "C" fn(c_int)>(handler)(linux);
    } else {
        let mut info = Info { signal: linux, error: 0, code: 0, pad: 0, fields: [0; 14] };
        if !mac_info.is_null() {
            let word = |at: usize| *(mac_info.add(at) as *const c_int);
            let code = word(8);
            let fault = is_fault(mac_number(linux)) || matches!(linux, 4 | 5 | 8);
            info.code = match code {
                _ if linux == SIGSEGV && word(0) == SIGBUS_MAC => 2, // SEGV_ACCERR
                0x10001 => 0, // SI_USER
                0x10002 => -1,
                c => c,
            };
            if fault {
                info.fields[0] = *(mac_info.add(24) as *const u64);
            } else {
                // who sent it; for a child, how it ended
                info.fields[0] = word(12) as u32 as u64 | (word(16) as u32 as u64) << 32;
                info.fields[1] = if linux == 17 { word(20) as u64 } else { *(mac_info.add(32) as *const u64) };
            }
        } else {
            info.code = -6; // SI_TKILL
            info.fields[0] = getpid() as u64;
        }
        let machine = (*context).machine;
        let m = &mut *machine;
        let mut c: Context = std::mem::zeroed();
        c.mask = linux_set((*context).mask) | blocked.unwrap_or(0);
        c.stack = [(*context).stack.base as u64, 0, (*context).stack.size as u64];
        c.fault = m.fault;
        (c.registers, c.sp, c.pc, c.pstate) = (m.registers, m.sp, m.pc, m.cpsr as u64);
        (c.reserved.magic, c.reserved.size, c.reserved.status, c.reserved.control) = (0x4650_8001, 528, m.status, m.control);
        c.reserved.vectors = m.vectors;
        let f: extern "C" fn(c_int, *mut Info, *mut Context) = std::mem::transmute(handler);
        f(linux, &mut info, &mut c);
        (m.registers, m.sp, m.pc, m.cpsr) = (c.registers, c.sp, c.pc, c.pstate as u32);
        (m.vectors, m.status, m.control) = (c.reserved.vectors, c.reserved.status, c.reserved.control);
        (*context).mask = mac_set(c.mask);
    }
    HANDLING.set(HANDLING.get().saturating_sub(1));
    if let (Some(s), Some(b)) = (slot, blocked) {
        s.blocked.store(b, Release);
    }
}

/// Delivers what waits for this thread on the carrier and is not blocked.
unsafe fn carry(context: *mut MacContext) {
    let Some(s) = threads::find(pthread_self() as usize) else { return };
    loop {
        let ready = s.pending.load(Acquire) & !s.blocked.load(Acquire);
        if ready == 0 {
            return;
        }
        let signal = ready.trailing_zeros() as c_int + 1;
        s.pending.fetch_and(!bit(signal), AcqRel);
        match ACTIONS[signal as usize].handler.load(Acquire) {
            0 => super::process::die("a real-time signal that nothing handles"),
            1 => {}
            _ => deliver(signal, std::ptr::null(), context),
        }
    }
}

/// Sends a signal of Linux's numbers to a thread. 0 or Linux's error number.
pub unsafe fn kill_thread(thread: usize, signal: c_int) -> c_int {
    if signal == 0 {
        return errno::kept(|| to_linux(pthread_kill(thread, 0)));
    }
    let mac = if carried(signal) {
        let tid = if thread == pthread_self() as usize {
            threads::tid()
        } else {
            0
        };
        let Some(s) = threads::slot(thread, tid) else { return EAGAIN };
        carrier_ready();
        s.pending.fetch_or(bit(signal), AcqRel);
        CARRIER
    } else {
        mac_number(signal)
    };
    if mac == 0 {
        return EINVAL;
    }
    errno::kept(|| to_linux(pthread_kill(thread, mac)))
}

unsafe extern "C" fn thread_kill(thread: usize, signal: c_int) -> c_int {
    kill_thread(thread, signal)
}

pub unsafe extern "C" fn kill(pid: c_int, signal: c_int) -> c_int {
    if carried(signal) {
        // only to this process: the thread that asks takes it
        if pid != getpid() {
            return fail(EINVAL);
        }
        return raise(signal);
    }
    sys(mac_kill(pid, mac_number(signal)))
}

unsafe extern "C" fn raise(signal: c_int) -> c_int {
    threads::tid();
    match kill_thread(pthread_self() as usize, signal) {
        0 => 0,
        e => fail(e),
    }
}

pub unsafe extern "C" fn tgkill(_process: c_int, tid: c_int, signal: c_int) -> c_int {
    let Some(s) = threads::by_tid(tid as u32) else { return fail(ESRCH) };
    match kill_thread(s.thread.load(Acquire), signal) {
        0 => 0,
        e => fail(e),
    }
}

unsafe extern "C" fn do_killpg(group: c_int, signal: c_int) -> c_int {
    if carried(signal) {
        return fail(EINVAL);
    }
    sys(killpg(group, mac_number(signal)))
}

// ---- masks

/// Applies Linux's `how` and set to this thread. Returns the mask from before.
unsafe fn change(how: c_int, new: Option<u64>) -> Result<u64, c_int> {
    if new.is_some() && !(0..=2).contains(&how) {
        return Err(EINVAL);
    }
    threads::tid();
    let slot = threads::find(pthread_self() as usize);
    let carried_before = slot.map_or(0, |s| s.blocked.load(Acquire));
    let mac = new.map(mac_set);
    let mut old = 0;
    mac_sigmask(how + 1, mac.as_ref().map_or(std::ptr::null(), |m| m), &mut old);
    if let (Some(s), Some(n)) = (slot, new) {
        let n = n & CARRIED_SET;
        match how {
            0 => s.blocked.fetch_or(n, AcqRel),
            1 => s.blocked.fetch_and(!n, AcqRel),
            _ => s.blocked.swap(n, AcqRel),
        };
        if s.pending.load(Acquire) & !s.blocked.load(Acquire) != 0 {
            pthread_kill(pthread_self() as usize, CARRIER);
        }
    }
    Ok(linux_set(old) | carried_before)
}

unsafe extern "C" fn pthread_sigmask(how: c_int, new: *const u64, old: *mut u64) -> c_int {
    errno::kept(|| match change(how, new.as_ref().copied()) {
        Ok(before) => {
            if !old.is_null() {
                *old = before;
            }
            0
        }
        Err(e) => e,
    })
}

pub unsafe extern "C" fn sigprocmask(how: c_int, new: *const u64, old: *mut u64) -> c_int {
    match pthread_sigmask(how, new, old) {
        0 => 0,
        e => fail(e),
    }
}

unsafe fn pending() -> u64 {
    let mut mac = 0;
    mac_sigpending(&mut mac);
    linux_set(mac) | threads::find(pthread_self() as usize).map_or(0, |s| s.pending.load(Acquire))
}

unsafe extern "C" fn sigpending(set: *mut u64) -> c_int {
    *set = pending();
    0
}

unsafe extern "C" fn sigsuspend(mask: *const u64) -> c_int {
    threads::tid();
    let Some(s) = threads::find(pthread_self() as usize) else { return sys(mac_sigsuspend(&mac_set(*mask))) };
    let before = s.blocked.swap(*mask & CARRIED_SET, AcqRel);
    // the carrier is held back until macOS waits, so that none slips in between the look and the wait
    let carrier = 1u32 << (CARRIER - 1);
    let mut old = 0;
    mac_sigmask(1, &carrier, &mut old);
    if s.pending.load(Acquire) & !s.blocked.load(Acquire) != 0 {
        mac_sigmask(2, &carrier, std::ptr::null_mut()); // runs the handlers
    } else {
        mac_sigsuspend(&(mac_set(*mask) & !carrier));
    }
    mac_sigmask(3, &old, std::ptr::null_mut());
    s.blocked.store(before, Release);
    fail(EINTR)
}

/// Waits for one of a set of blocked signals, looking every millisecond: macOS has no wait with a limit.
unsafe extern "C" fn sigtimedwait(set: *const u64, info: *mut Info, limit: *const [i64; 2]) -> c_int {
    let set = *set;
    let end = limit.as_ref().map(|l| time::now(1) + l[0] as u64 * 1_000_000_000 + l[1] as u64);
    loop {
        let ready = pending() & set;
        if ready != 0 {
            let signal = ready.trailing_zeros() as c_int + 1;
            if carried(signal) {
                if let Some(s) = threads::find(pthread_self() as usize) {
                    s.pending.fetch_and(!bit(signal), AcqRel);
                }
            } else {
                let mut got = 0;
                mac_sigwait(&mac_set(bit(signal)), &mut got);
            }
            if !info.is_null() {
                info.write(Info { signal, error: 0, code: 0, pad: 0, fields: [0; 14] });
            }
            return signal;
        }
        if end.is_some_and(|e| time::now(1) >= e) {
            return fail(EAGAIN);
        }
        nanosleep(&[0, 1_000_000], std::ptr::null_mut());
    }
}

unsafe extern "C" fn sigwaitinfo(set: *const u64, info: *mut Info) -> c_int {
    sigtimedwait(set, info, std::ptr::null())
}

unsafe extern "C" fn sigwait(set: *const u64, signal: *mut c_int) -> c_int {
    *signal = sigtimedwait(set, std::ptr::null_mut(), std::ptr::null());
    0
}

/// What `setjmp` and `longjmp` do with the signal mask (see `threads`).
pub unsafe extern "C" fn save_mask(buffer: *mut u64) -> c_int {
    errno::kept(|| *buffer.add(22) = change(0, None).unwrap_or(0));
    0
}

pub unsafe extern "C" fn restore_mask(buffer: *const u64) {
    leave_alternate_stack(*buffer.add(12) as usize);
    if *buffer.add(21) != 0 {
        errno::kept(|| change(2, Some(*buffer.add(22))).ok());
    }
}

// ---- the sets

unsafe extern "C" fn sigemptyset(set: *mut u64) -> c_int {
    *set = 0;
    0
}
unsafe extern "C" fn sigfillset(set: *mut u64) -> c_int {
    *set = !0;
    0
}
unsafe fn member(set: *mut u64, signal: c_int, f: impl FnOnce(&mut u64, u64) -> c_int) -> c_int {
    if set.is_null() || !(1..=64).contains(&signal) {
        return fail(EINVAL);
    }
    f(&mut *set, bit(signal))
}
unsafe extern "C" fn sigaddset(set: *mut u64, signal: c_int) -> c_int {
    member(set, signal, |s, b| {
        *s |= b;
        0
    })
}
unsafe extern "C" fn sigdelset(set: *mut u64, signal: c_int) -> c_int {
    member(set, signal, |s, b| {
        *s &= !b;
        0
    })
}
unsafe extern "C" fn sigismember(set: *mut u64, signal: c_int) -> c_int {
    member(set, signal, |s, b| (*s & b != 0) as c_int)
}
unsafe extern "C" fn sigrtmin() -> c_int {
    42 // Android keeps 32 to 41 for itself
}
unsafe extern "C" fn sigrtmax() -> c_int {
    64
}

// ---- the stack that handlers run on

#[repr(C)]
#[derive(Clone, Copy)]
struct MacStack {
    base: usize,
    size: usize,
    flags: c_int,
}

#[repr(C)]
#[derive(Clone, Copy)]
struct Stack {
    base: usize,
    flags: c_int,
    size: usize,
}

const ROOM: usize = 128 * 1024;

thread_local!(static ALTERNATE: std::cell::Cell<Stack> = const { std::cell::Cell::new(Stack { base: 0, flags: 2, size: 0 }) });
thread_local!(static OWN: std::cell::Cell<usize> = const { std::cell::Cell::new(0) });

/// macOS asks for at least 32 KB, and our translation needs some of it: smaller stacks of the guest's are replaced by one of our own.
unsafe extern "C" fn sigaltstack(new: *const Stack, old: *mut Stack) -> c_int {
    let before = ALTERNATE.with(std::cell::Cell::get);
    if let Some(&s) = new.as_ref() {
        let off = s.flags & 2 != 0; // SS_DISABLE
        if !off && s.size < 2048 {
            return fail(12); // ENOMEM
        }
        let mut mac = MacStack { base: s.base, size: s.size, flags: if off { 4 } else { 0 } };
        if !off && s.size < ROOM {
            if OWN.with(std::cell::Cell::get) == 0 {
                let p = mmap(std::ptr::null_mut(), ROOM, 3, 0x1002, -1, 0);
                OWN.with(|o| o.set(p as usize));
            }
            (mac.base, mac.size) = (OWN.with(std::cell::Cell::get), ROOM);
        }
        if mac_sigaltstack(&mac, std::ptr::null_mut()) != 0 {
            return sys(-1);
        }
        ALTERNATE.with(|a| a.set(s));
    }
    if !old.is_null() {
        *old = before;
    }
    0
}

// ---- timers that send a signal: macOS's `timeval` has 32 bits of microseconds

#[repr(C)]
#[derive(Clone, Copy, Default)]
struct Interval {
    every: [i64; 2],
    value: [i64; 2],
}

fn clean(i: Interval) -> Interval {
    Interval { every: [i.every[0], i.every[1] as u32 as i64], value: [i.value[0], i.value[1] as u32 as i64] }
}

unsafe extern "C" fn do_setitimer(which: c_int, new: *const Interval, old: *mut Interval) -> c_int {
    let mut before = Interval::default();
    let r = sys(setitimer(which, new, &mut before));
    if r == 0 && !old.is_null() {
        *old = clean(before);
    }
    r
}
unsafe extern "C" fn do_getitimer(which: c_int, value: *mut Interval) -> c_int {
    let mut now = Interval::default();
    let r = sys(getitimer(which, &mut now));
    if r == 0 {
        *value = clean(now);
    }
    r
}
unsafe extern "C" fn do_pause() -> c_int {
    sys(pause())
}

unsafe extern "C" fn strsignal(signal: c_int) -> *const c_char {
    if let Some(s) = super::messages::SIGNALS.iter().find(|s| s.0 == signal) {
        return s.1.as_ptr();
    }
    thread_local!(static ROOM: std::cell::UnsafeCell<[u8; 40]> = const { std::cell::UnsafeCell::new([0; 40]) });
    let text = if (32..=64).contains(&signal) { format!("Real-time signal {}", signal - 32) } else { format!("Unknown signal {signal}") };
    ROOM.with(|r| {
        crate::va::put(text.as_bytes(), r.get() as *mut c_char, 40);
        r.get() as *const c_char
    })
}

unsafe extern "C" fn psignal(signal: c_int, before: *const c_char) {
    let mut line = super::text(before);
    if !line.is_empty() {
        line += ": ";
    }
    line += &super::text(strsignal(signal));
    line.push('\n');
    write(2, line.as_ptr().cast(), line.len());
}

/// `sys_siglist` and `sys_signame`: a text for each of the 65 numbers.
struct Names([AtomicPtr<c_char>; 65]);
static LONG: Names = Names([const { AtomicPtr::new(std::ptr::null_mut()) }; 65]);
static SHORT: Names = Names([const { AtomicPtr::new(std::ptr::null_mut()) }; 65]);

fn name_tables() -> [(&'static str, usize); 2] {
    const NAMES: &str = "HUP INT QUIT ILL TRAP ABRT BUS FPE KILL USR1 SEGV USR2 PIPE ALRM TERM STKFLT CHLD CONT STOP TSTP TTIN TTOU URG XCPU \
         XFSZ VTALRM PROF WINCH IO PWR SYS";
    for (i, short) in NAMES.split_whitespace().enumerate() {
        SHORT.0[i + 1].store(std::ffi::CString::new(short).unwrap().into_raw(), Release);
    }
    for s in super::messages::SIGNALS {
        LONG.0[s.0 as usize].store(s.1.as_ptr() as *mut c_char, Release);
    }
    [("sys_siglist", &LONG as *const Names as usize), ("sys_signame", &SHORT as *const Names as usize)]
}

pub fn table() -> Table {
    let mut all = table! {
        "sigaction" => sigaction, "signal" => signal, "bsd_signal" => signal, "sysv_signal" => sysv_signal, "kill" => kill,
        "killpg" => do_killpg, "raise" => raise, "tgkill" => tgkill, "pthread_kill" => thread_kill, "pthread_sigmask" => pthread_sigmask,
        "sigprocmask" => sigprocmask, "sigpending" => sigpending, "sigsuspend" => sigsuspend, "sigtimedwait" => sigtimedwait,
        "sigwaitinfo" => sigwaitinfo, "sigwait" => sigwait, "sigemptyset" => sigemptyset, "sigfillset" => sigfillset,
        "sigaddset" => sigaddset, "sigdelset" => sigdelset, "sigismember" => sigismember, "__libc_current_sigrtmin" => sigrtmin,
        "__libc_current_sigrtmax" => sigrtmax, "sigaltstack" => sigaltstack, "setitimer" => do_setitimer, "getitimer" => do_getitimer,
        "alarm" => alarm, "pause" => do_pause, "strsignal" => strsignal, "psignal" => psignal,
    };
    // `sigset_t` has 64 bits here all along
    let twins: Vec<_> = all
        .iter()
        .filter(|a| ["sigaction", "sigemptyset", "sigfillset", "sigaddset", "sigdelset", "sigismember", "sigprocmask", "pthread_sigmask", "sigpending",
            "sigsuspend", "sigtimedwait", "sigwaitinfo", "sigwait"].contains(&a.0))
        .map(|&(name, f)| (&*Box::leak(format!("{name}64").into_boxed_str()), f))
        .collect();
    all.extend(twins);
    all.extend(name_tables());
    all
}
