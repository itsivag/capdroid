//! C11's `threads.h`, in terms of the POSIX functions here, whose objects it shares.
use super::errno::{EBUSY, ENOMEM, ETIMEDOUT};
use super::Table;
use crate::mac::*;
use crate::table;

/// A function of Android's C library, by name.
unsafe fn posix<F: Copy>(name: &std::ffi::CStr) -> F {
    std::mem::transmute_copy(&super::find(name).unwrap())
}

/// `thrd_success`, `thrd_busy`, `thrd_error`, `thrd_nomem`, `thrd_timedout`
fn result(posix: c_int) -> c_int {
    match posix {
        0 => 0,
        EBUSY => 1,
        ENOMEM => 3,
        ETIMEDOUT => 4,
        _ => 2,
    }
}

macro_rules! same_arguments {
    ($($name:ident = $of:literal($($a:ident),*);)*) => {$(
        unsafe extern "C" fn $name($($a: usize),*) -> c_int {
            let f: unsafe extern "C" fn($($a: usize),*) -> c_int = posix($of);
            result(f($($a),*))
        }
    )*};
}

same_arguments! {
    thrd_join = c"pthread_join"(thread, to); thrd_detach = c"pthread_detach"(thread); mtx_lock = c"pthread_mutex_lock"(mutex);
    mtx_trylock = c"pthread_mutex_trylock"(mutex); mtx_unlock = c"pthread_mutex_unlock"(mutex);
    mtx_timedlock = c"pthread_mutex_timedlock"(mutex, until); cnd_init = c"pthread_cond_init"(condition, none);
    cnd_signal = c"pthread_cond_signal"(condition); cnd_broadcast = c"pthread_cond_broadcast"(condition);
    cnd_wait = c"pthread_cond_wait"(condition, mutex); cnd_timedwait = c"pthread_cond_timedwait"(condition, mutex, until);
    tss_create = c"pthread_key_create"(key, end); tss_set = c"pthread_setspecific"(key, value);
}

unsafe extern "C" fn thrd_create(thread: usize, f: usize, argument: usize) -> c_int {
    let create: unsafe extern "C" fn(usize, usize, usize, usize) -> c_int = posix(c"pthread_create");
    result(create(thread, 0, f, argument))
}

unsafe extern "C" fn condition_init(condition: usize) -> c_int {
    cnd_init(condition, 0)
}

/// Android's mutex with the recursive kind is what `PTHREAD_RECURSIVE_MUTEX_INITIALIZER_NP` writes.
unsafe extern "C" fn mtx_init(m: *mut u32, kind: c_int) -> c_int {
    std::ptr::write_bytes(m, 0, 10);
    *m = ((kind & 1) as u32) << 14;
    0
}

unsafe extern "C" fn thrd_sleep(time: *const [i64; 2], left: *mut [i64; 2]) -> c_int {
    let before = super::errno::get();
    let r = super::time::nanosleep(time, left);
    let interrupted = super::errno::get() == super::errno::EINTR;
    super::errno::set(before);
    match r {
        0 => 0,
        _ if interrupted => -1,
        _ => -2,
    }
}

unsafe extern "C" fn nothing(_object: usize) {}

pub fn table() -> Table {
    let mut all = table! {
        "thrd_create" => thrd_create, "thrd_join" => thrd_join, "thrd_detach" => thrd_detach, "thrd_sleep" => thrd_sleep,
        "mtx_init" => mtx_init, "mtx_lock" => mtx_lock, "mtx_trylock" => mtx_trylock, "mtx_unlock" => mtx_unlock,
        "mtx_timedlock" => mtx_timedlock, "mtx_destroy" => nothing, "cnd_init" => condition_init, "cnd_signal" => cnd_signal,
        "cnd_broadcast" => cnd_broadcast, "cnd_wait" => cnd_wait, "cnd_timedwait" => cnd_timedwait, "cnd_destroy" => nothing,
        "tss_create" => tss_create, "tss_set" => tss_set,
    };
    all.extend([("thrd_current", "pthread_self"), ("thrd_equal", "pthread_equal"), ("thrd_exit", "pthread_exit"), ("tss_get", "pthread_getspecific"),
        ("tss_delete", "pthread_key_delete"), ("call_once", "pthread_once")]
        .map(|(c11, posix)| (c11, super::threads::table().into_iter().chain(super::sync::table()).find(|t| t.0 == posix).unwrap().1)));
    all.push(("thrd_yield", sched_yield as *const () as usize));
    all
}

extern "C" {
    fn sched_yield() -> c_int;
}
