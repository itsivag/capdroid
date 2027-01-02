//! Threads, their attributes and keys, what runs when they or the process end, and `setjmp`.
use super::errno::{self, to_linux, EINVAL, ERANGE, ESRCH};
use super::{signals, Table};
use crate::mac::*;
use crate::table;
use std::cell::Cell;
use std::sync::atomic::{AtomicU32, AtomicU64, AtomicUsize, Ordering};
use std::sync::{Mutex, OnceLock};

type Thread = *mut c_void;

extern "C" {
    fn pthread_attr_init(a: *mut [u64; 8]) -> c_int;
    fn pthread_attr_destroy(a: *mut [u64; 8]) -> c_int;
    fn pthread_attr_setstacksize(a: *mut [u64; 8], size: usize) -> c_int;
    fn pthread_attr_setstack(a: *mut [u64; 8], base: *mut c_void, size: usize) -> c_int;
    fn pthread_attr_setguardsize(a: *mut [u64; 8], size: usize) -> c_int;
    fn pthread_attr_setdetachstate(a: *mut [u64; 8], state: c_int) -> c_int;
    fn pthread_create(t: *mut Thread, a: *const [u64; 8], f: unsafe extern "C" fn(*mut c_void) -> *mut c_void, arg: *mut c_void) -> c_int;
    fn pthread_join(t: Thread, result: *mut *mut c_void) -> c_int;
    fn pthread_detach(t: Thread) -> c_int;
    fn pthread_exit(result: *mut c_void) -> !;
    fn pthread_setname_np(name: *const c_char) -> c_int;
    fn pthread_getname_np(t: Thread, to: *mut c_char, n: usize) -> c_int;
    fn pthread_get_stackaddr_np(t: Thread) -> usize;
    fn pthread_get_stacksize_np(t: Thread) -> usize;
    fn pthread_key_delete(key: usize) -> c_int;
    fn pthread_atfork(prepare: usize, parent: usize, child: usize) -> c_int;
    fn atexit(f: extern "C" fn()) -> c_int;
    fn exit(code: c_int) -> !;
    fn _exit(code: c_int) -> !;
}

// ---- what is known of each thread, readable from a signal handler

/// One thread: who it is, and the signals that macOS does not have (see `signals`).
pub struct Slot {
    pub thread: AtomicUsize,
    pub tid: AtomicU32,
    pub pending: AtomicU64,
    pub blocked: AtomicU64,
}

static SLOTS: [Slot; 1024] =
    [const { Slot { thread: AtomicUsize::new(0), tid: AtomicU32::new(0), pending: AtomicU64::new(0), blocked: AtomicU64::new(0) } }; 1024];

/// Names that a thread gave to another one, which macOS cannot take.
static NAMES: Mutex<Vec<(u32, String)>> = Mutex::new(Vec::new());

pub fn find(thread: usize) -> Option<&'static Slot> {
    SLOTS.iter().find(|s| s.thread.load(Ordering::Acquire) == thread)
}

pub fn by_tid(tid: u32) -> Option<&'static Slot> {
    SLOTS.iter().find(|s| s.thread.load(Ordering::Acquire) != 0 && s.tid.load(Ordering::Acquire) == tid)
}

pub fn all() -> Vec<u32> {
    SLOTS.iter().filter(|s| s.thread.load(Ordering::Acquire) != 0).map(|s| s.tid.load(Ordering::Acquire)).collect()
}

fn tid_of(thread: Thread) -> u32 {
    let mut id = 0;
    unsafe { pthread_threadid_np(thread, &mut id) };
    id as u32
}

/// The place of a thread, made on first sight.
pub fn slot(thread: usize, tid: u32) -> Option<&'static Slot> {
    find(thread).or_else(|| {
        let s = SLOTS.iter().find(|s| s.thread.compare_exchange(0, usize::MAX, Ordering::AcqRel, Ordering::Relaxed).is_ok())?;
        s.pending.store(0, Ordering::Relaxed);
        s.blocked.store(0, Ordering::Relaxed);
        s.tid.store(tid, Ordering::Release);
        s.thread.store(thread, Ordering::Release);
        Some(s)
    })
}

thread_local!(static TID: Cell<u32> = const { Cell::new(0) });

/// Linux's number of this thread. The host's own says it if it has one (`capdroid_gettid`), so that guest and host agree.
pub fn tid() -> u32 {
    let known = TID.with(Cell::get);
    if known != 0 {
        return known;
    }
    static HOST: OnceLock<usize> = OnceLock::new();
    let host = *HOST.get_or_init(|| unsafe { dlsym(RTLD_DEFAULT, c"capdroid_gettid".as_ptr()) } as usize);
    let me = unsafe { pthread_self() };
    let id = if host != 0 { unsafe { std::mem::transmute::<usize, extern "C" fn() -> c_int>(host)() as u32 } } else { tid_of(me) };
    TID.with(|t| t.set(id));
    slot(me as usize, id);
    id
}

pub fn name(tid: u32) -> Option<String> {
    if let Some(n) = NAMES.lock().unwrap().iter().find(|n| n.0 == tid) {
        return Some(n.1.clone());
    }
    let thread = by_tid(tid)?.thread.load(Ordering::Acquire);
    let mut name = [0u8; 64];
    unsafe { pthread_getname_np(thread as Thread, name.as_mut_ptr().cast(), 64) };
    let name = String::from_utf8_lossy(name.split(|&c| c == 0).next()?).into_owned();
    (!name.is_empty()).then_some(name)
}

// ---- what runs at the end

type Destructor = unsafe extern "C" fn(*mut c_void);

/// The mac key under which a thread keeps its list of destructors. Made before the key of `tls`, so that it is ended first.
pub fn destructors_key() -> usize {
    static KEY: OnceLock<usize> = OnceLock::new();
    *KEY.get_or_init(|| unsafe {
        let mut key = 0;
        assert_eq!(pthread_key_create(&mut key, Some(end_of_thread)), 0);
        key
    })
}

type List = Vec<(Destructor, *mut c_void)>;

unsafe fn run_list(list: *mut List) {
    // one may register more while it runs
    while let Some((f, object)) = (*list).pop() {
        f(object);
    }
}

/// For a thread that ends without passing through our own code.
unsafe extern "C" fn end_of_thread(list: *mut c_void) {
    pthread_setspecific(destructors_key(), list);
    run_list(list as *mut List);
    pthread_setspecific(destructors_key(), std::ptr::null());
    drop(Box::from_raw(list as *mut List));
    forget();
}

unsafe fn run_thread_destructors() {
    let list = pthread_getspecific(destructors_key()) as *mut List;
    if !list.is_null() {
        run_list(list);
    }
}

fn forget() {
    let me = unsafe { pthread_self() } as usize;
    if let Some(s) = find(me) {
        let tid = s.tid.load(Ordering::Relaxed);
        NAMES.lock().unwrap().retain(|n| n.0 != tid);
        s.thread.store(0, Ordering::Release);
    }
}

/// `__cxa_thread_atexit_impl`: the destructor of a `thread_local`.
unsafe extern "C" fn thread_atexit(f: Destructor, object: *mut c_void, _library: *mut c_void) -> c_int {
    let mut list = pthread_getspecific(destructors_key()) as *mut List;
    if list.is_null() {
        list = Box::into_raw(Box::default());
        pthread_setspecific(destructors_key(), list as *const c_void);
    }
    (*list).push((f, object));
    0
}

/// What `__cxa_atexit` registered: function, argument, library.
static AT_EXIT: Mutex<Vec<(usize, usize, usize)>> = Mutex::new(Vec::new());

unsafe extern "C" fn cxa_atexit(f: Option<Destructor>, argument: *mut c_void, library: *mut c_void) -> c_int {
    static HOOKED: OnceLock<()> = OnceLock::new();
    HOOKED.get_or_init(|| {
        atexit(at_exit);
    });
    if let Some(f) = f {
        AT_EXIT.lock().unwrap().push((f as usize, argument as usize, library as usize));
    }
    0
}

/// Runs what a library registered, newest first, or all of it for no library.
unsafe extern "C" fn finalize(library: usize) {
    loop {
        let mut list = AT_EXIT.lock().unwrap();
        let Some(i) = list.iter().rposition(|e| library == 0 || e.2 == library) else { return };
        let (f, argument, _) = list.remove(i);
        drop(list);
        std::mem::transmute::<usize, Destructor>(f)(argument as *mut c_void);
    }
}

extern "C" fn at_exit() {
    unsafe { finalize(0) }
}

unsafe extern "C" fn guest_exit(code: c_int) -> ! {
    run_thread_destructors();
    exit(code)
}

unsafe extern "C" fn register_atfork(prepare: usize, parent: usize, child: usize, _library: *mut c_void) -> c_int {
    to_linux(pthread_atfork(prepare, parent, child))
}

// ---- threads

/// Android's `pthread_attr_t`.
#[repr(C)]
#[derive(Clone, Copy)]
struct Attributes {
    flags: u32,
    stack: usize,
    stack_size: usize,
    guard: usize,
    policy: i32,
    priority: i32,
    reserved: [u8; 16],
}

const DETACHED: u32 = 1;
const DEFAULT_STACK: usize = 1024 * 1024;

fn defaults() -> Attributes {
    Attributes { flags: 0, stack: 0, stack_size: DEFAULT_STACK, guard: 16384, policy: 0, priority: 0, reserved: [0; 16] }
}

struct Start {
    f: unsafe extern "C" fn(*mut c_void) -> *mut c_void,
    argument: *mut c_void,
    blocked: u64,
}

unsafe extern "C" fn begin(start: *mut c_void) -> *mut c_void {
    let Start { f, argument, blocked } = *Box::from_raw(start as *mut Start);
    tid();
    if let Some(s) = find(pthread_self() as usize) {
        s.blocked.store(blocked, Ordering::Release);
    }
    let result = f(argument);
    run_thread_destructors();
    forget();
    result
}

unsafe extern "C" fn create(thread: *mut Thread, attributes: *const Attributes, f: unsafe extern "C" fn(*mut c_void) -> *mut c_void, argument: *mut c_void) -> c_int {
    let a = if attributes.is_null() { defaults() } else { *attributes };
    destructors_key();
    signals::carrier_ready();
    let mut mac = [0u64; 8];
    pthread_attr_init(&mut mac);
    // Android's frames are not larger than macOS's, but ours under them need some room too
    let size = a.stack_size.max(512 * 1024).next_multiple_of(16384);
    if a.stack == 0 || a.stack % 16384 != 0 || pthread_attr_setstack(&mut mac, a.stack as *mut c_void, a.stack_size & !16383) != 0 {
        pthread_attr_setstacksize(&mut mac, size);
        pthread_attr_setguardsize(&mut mac, a.guard.next_multiple_of(16384));
    }
    if a.flags & DETACHED != 0 {
        pthread_attr_setdetachstate(&mut mac, 2);
    }
    let blocked = find(pthread_self() as usize).map_or(0, |s| s.blocked.load(Ordering::Acquire));
    let start = Box::into_raw(Box::new(Start { f, argument, blocked }));
    let r = errno::kept(|| pthread_create(thread, &mac, begin, start.cast()));
    pthread_attr_destroy(&mut mac);
    if r != 0 {
        drop(Box::from_raw(start));
    }
    to_linux(r)
}

unsafe extern "C" fn join(thread: Thread, result: *mut *mut c_void) -> c_int {
    to_linux(errno::kept(|| pthread_join(thread, result)))
}

unsafe extern "C" fn detach(thread: Thread) -> c_int {
    to_linux(errno::kept(|| pthread_detach(thread)))
}

unsafe extern "C" fn thread_exit(result: *mut c_void) -> ! {
    run_thread_destructors();
    forget();
    pthread_exit(result)
}

unsafe extern "C" fn equal(a: Thread, b: Thread) -> c_int {
    (a == b) as c_int
}

unsafe extern "C" fn gettid() -> c_int {
    tid() as c_int
}

unsafe extern "C" fn gettid_np(thread: Thread) -> c_int {
    if thread == pthread_self() {
        return tid() as c_int;
    }
    find(thread as usize).map_or_else(|| tid_of(thread), |s| s.tid.load(Ordering::Acquire)) as c_int
}

unsafe extern "C" fn setname(thread: Thread, name: *const c_char) -> c_int {
    let text = std::ffi::CStr::from_ptr(name).to_bytes();
    if text.len() > 15 {
        return ERANGE;
    }
    if thread == pthread_self() {
        return to_linux(pthread_setname_np(name));
    }
    let tid = gettid_np(thread) as u32;
    let mut names = NAMES.lock().unwrap();
    names.retain(|n| n.0 != tid);
    names.push((tid, String::from_utf8_lossy(text).into_owned()));
    0
}

unsafe extern "C" fn getname(thread: Thread, to: *mut c_char, n: usize) -> c_int {
    if n < 16 {
        return ERANGE;
    }
    let name = name(gettid_np(thread) as u32).unwrap_or_default();
    crate::va::put(name.as_bytes(), to, 16);
    0
}

unsafe extern "C" fn attr_init(a: *mut Attributes) -> c_int {
    a.write(defaults());
    0
}
unsafe extern "C" fn attr_destroy(a: *mut Attributes) -> c_int {
    std::ptr::write_bytes(a, 0x42, 1);
    0
}

/// `set` and `get` of a field of the attributes.
macro_rules! attribute {
    ($set:ident, $get:ident, $field:ident, $t:ty, $good:expr) => {
        unsafe extern "C" fn $set(a: *mut Attributes, value: $t) -> c_int {
            #[allow(clippy::redundant_closure_call)]
            if !($good)(value) {
                return EINVAL;
            }
            (*a).$field = value;
            0
        }
        unsafe extern "C" fn $get(a: *const Attributes, value: *mut $t) -> c_int {
            *value = (*a).$field;
            0
        }
    };
}

attribute!(attr_setstacksize, attr_getstacksize, stack_size, usize, |v| v >= 16384);
attribute!(attr_setguardsize, attr_getguardsize, guard, usize, |_| true);
attribute!(attr_setschedpolicy, attr_getschedpolicy, policy, i32, |_| true);

unsafe extern "C" fn attr_setdetachstate(a: *mut Attributes, state: c_int) -> c_int {
    match state {
        0 => (*a).flags &= !DETACHED,
        1 => (*a).flags |= DETACHED,
        _ => return EINVAL,
    }
    0
}
unsafe extern "C" fn attr_getdetachstate(a: *const Attributes, state: *mut c_int) -> c_int {
    *state = ((*a).flags & DETACHED) as c_int;
    0
}
unsafe extern "C" fn attr_setstack(a: *mut Attributes, base: usize, size: usize) -> c_int {
    if size < 16384 || base % 16 != 0 {
        return EINVAL;
    }
    ((*a).stack, (*a).stack_size) = (base, size);
    0
}
unsafe extern "C" fn attr_getstack(a: *const Attributes, base: *mut usize, size: *mut usize) -> c_int {
    (*base, *size) = ((*a).stack, (*a).stack_size);
    0
}
unsafe extern "C" fn attr_setschedparam(a: *mut Attributes, priority: *const i32) -> c_int {
    (*a).priority = *priority;
    0
}
unsafe extern "C" fn attr_getschedparam(a: *const Attributes, priority: *mut i32) -> c_int {
    *priority = (*a).priority;
    0
}
unsafe extern "C" fn attr_setinheritsched(_a: *mut Attributes, _value: c_int) -> c_int {
    0
}
unsafe extern "C" fn attr_getinheritsched(_a: *const Attributes, value: *mut c_int) -> c_int {
    *value = 1;
    0
}
unsafe extern "C" fn attr_setscope(_a: *mut Attributes, scope: c_int) -> c_int {
    if scope == 0 {
        0
    } else {
        95 // ENOTSUP: all threads compete with all, as on Android
    }
}
unsafe extern "C" fn attr_getscope(_a: *const Attributes, scope: *mut c_int) -> c_int {
    *scope = 0;
    0
}

unsafe extern "C" fn getattr(thread: Thread, a: *mut Attributes) -> c_int {
    let (top, size) = (pthread_get_stackaddr_np(thread), pthread_get_stacksize_np(thread));
    a.write(Attributes { stack: top - size, stack_size: size, ..defaults() });
    0
}

// Priorities are Linux's and mean nothing to macOS's scheduler: every thread has the ordinary one.
unsafe extern "C" fn getschedparam(_thread: Thread, policy: *mut c_int, priority: *mut i32) -> c_int {
    (*policy, *priority) = (0, 0);
    0
}
unsafe extern "C" fn setschedparam(_thread: Thread, policy: c_int, _priority: *const i32) -> c_int {
    if policy == 0 {
        0
    } else {
        errno::EPERM // no real-time scheduling for apps
    }
}
unsafe extern "C" fn setschedprio(_thread: Thread, _priority: c_int) -> c_int {
    0
}

unsafe extern "C" fn getcpuclockid(thread: Thread, clock: *mut c_int) -> c_int {
    if thread != pthread_self() {
        return ESRCH; // macOS only tells a thread's own time
    }
    *clock = 3;
    0
}

unsafe extern "C" fn key_create(key: *mut c_int, destructor: Option<Destructor>) -> c_int {
    let mut made = 0;
    let r = pthread_key_create(&mut made, destructor);
    *key = made as c_int;
    to_linux(r)
}
// The upper half of the register that brings an `int` may hold anything: it is taken as 32 bits.
unsafe extern "C" fn key_delete(key: u32) -> c_int {
    to_linux(pthread_key_delete(key as usize))
}
unsafe extern "C" fn getspecific(key: u32) -> *mut c_void {
    pthread_getspecific(key as usize)
}
unsafe extern "C" fn setspecific(key: u32, value: *const c_void) -> c_int {
    to_linux(pthread_setspecific(key as usize, value))
}

// ---- setjmp: Android's `jmp_buf` is 32 words. Here: x19 to x30 (words 0 to 11), sp (12), d8 to d15 (13 to 20), whether the signal mask
// was saved (21) and the mask (22).

#[unsafe(naked)]
unsafe extern "C" fn sigsetjmp() {
    std::arch::naked_asm!(
        "stp x19, x20, [x0, #0]", "stp x21, x22, [x0, #16]", "stp x23, x24, [x0, #32]", "stp x25, x26, [x0, #48]",
        "stp x27, x28, [x0, #64]", "stp x29, x30, [x0, #80]", "mov x2, sp", "str x2, [x0, #96]",
        "stp d8, d9, [x0, #104]", "stp d10, d11, [x0, #120]", "stp d12, d13, [x0, #136]", "stp d14, d15, [x0, #152]",
        "sxtw x1, w1", "str x1, [x0, #168]",
        "cbz x1, 1f",
        "b {save}",
        "1:",
        "mov w0, #0", "ret",
        save = sym signals::save_mask,
    )
}
#[unsafe(naked)]
unsafe extern "C" fn setjmp() {
    std::arch::naked_asm!("mov w1, #1", "b {all}", all = sym sigsetjmp)
}
#[unsafe(naked)]
unsafe extern "C" fn setjmp_plain() {
    std::arch::naked_asm!("mov w1, #0", "b {all}", all = sym sigsetjmp)
}
#[unsafe(naked)]
unsafe extern "C" fn longjmp() {
    std::arch::naked_asm!(
        "mov x19, x0", "mov w20, w1",
        "bl {restore}",
        "ldr x2, [x19, #96]", "mov sp, x2",
        "ldp d8, d9, [x19, #104]", "ldp d10, d11, [x19, #120]", "ldp d12, d13, [x19, #136]", "ldp d14, d15, [x19, #152]",
        "cmp w20, #0", "csinc w0, w20, wzr, ne",
        "ldp x21, x22, [x19, #16]", "ldp x23, x24, [x19, #32]", "ldp x25, x26, [x19, #48]", "ldp x27, x28, [x19, #64]",
        "ldp x29, x30, [x19, #80]", "ldp x19, x20, [x19, #0]",
        "ret",
        restore = sym signals::restore_mask,
    )
}

pub fn table() -> Table {
    table! {
        "pthread_create" => create, "pthread_join" => join, "pthread_detach" => detach, "pthread_exit" => thread_exit,
        "pthread_self" => pthread_self, "pthread_equal" => equal, "gettid" => gettid, "pthread_gettid_np" => gettid_np,
        "pthread_setname_np" => setname, "pthread_getname_np" => getname, "pthread_getattr_np" => getattr,
        "pthread_getschedparam" => getschedparam, "pthread_setschedparam" => setschedparam, "pthread_setschedprio" => setschedprio,
        "pthread_getcpuclockid" => getcpuclockid,
        "pthread_attr_init" => attr_init, "pthread_attr_destroy" => attr_destroy, "pthread_attr_setstacksize" => attr_setstacksize,
        "pthread_attr_getstacksize" => attr_getstacksize, "pthread_attr_setguardsize" => attr_setguardsize,
        "pthread_attr_getguardsize" => attr_getguardsize, "pthread_attr_setschedpolicy" => attr_setschedpolicy,
        "pthread_attr_getschedpolicy" => attr_getschedpolicy, "pthread_attr_setdetachstate" => attr_setdetachstate,
        "pthread_attr_getdetachstate" => attr_getdetachstate, "pthread_attr_setstack" => attr_setstack,
        "pthread_attr_getstack" => attr_getstack, "pthread_attr_setschedparam" => attr_setschedparam,
        "pthread_attr_getschedparam" => attr_getschedparam, "pthread_attr_setinheritsched" => attr_setinheritsched,
        "pthread_attr_getinheritsched" => attr_getinheritsched, "pthread_attr_setscope" => attr_setscope,
        "pthread_attr_getscope" => attr_getscope,
        "pthread_key_create" => key_create, "pthread_key_delete" => key_delete, "pthread_getspecific" => getspecific,
        "pthread_setspecific" => setspecific,
        "__cxa_thread_atexit_impl" => thread_atexit, "__cxa_atexit" => cxa_atexit, "__cxa_finalize" => finalize,
        "__register_atfork" => register_atfork, "pthread_atfork" => register_atfork, "exit" => guest_exit, "_exit" => _exit, "_Exit" => _exit,
        "setjmp" => setjmp, "_setjmp" => setjmp_plain, "sigsetjmp" => sigsetjmp, "longjmp" => longjmp, "_longjmp" => longjmp,
        "siglongjmp" => longjmp,
    }
}
