//! Mutexes, conditions and their kin. Android's are smaller than macOS's and may be made by writing constants into them, so they are done
//! here, inside the guest's own bytes, on macOS's waiting for an address to change (`os_sync_wait_on_address`, Linux's futex).
//! What is shared between processes is treated as private.
use super::errno::{self, EAGAIN, EBUSY, EDEADLK, EINVAL, EPERM, ETIMEDOUT};
use super::{threads, time, Table};
use crate::mac::*;
use crate::table;
use std::sync::atomic::{AtomicU32, Ordering::*};

extern "C" {
    fn os_sync_wait_on_address(address: *const c_void, value: u64, size: usize, flags: u32) -> c_int;
    fn os_sync_wait_on_address_with_timeout(address: *const c_void, value: u64, size: usize, flags: u32, clock: u32, nanoseconds: u64) -> c_int;
    fn os_sync_wake_by_address_any(address: *const c_void, size: usize, flags: u32) -> c_int;
    fn os_sync_wake_by_address_all(address: *const c_void, size: usize, flags: u32) -> c_int;
    fn sched_yield() -> c_int;
}

/// Until when to wait: a clock of Linux's and a time on it.
pub type Deadline = Option<(c_int, *const [i64; 2])>;

/// Sleeps while `*at` is `value`. 0 when woken or the value was another one, else Linux's error number. `errno` stays as it was.
pub unsafe fn wait(at: &AtomicU32, value: u32, until: Deadline) -> c_int {
    let address = at.as_ptr() as *const c_void;
    errno::kept(|| {
        let r = match until {
            None => os_sync_wait_on_address(address, value as u64, 4, 0),
            Some((clock, when)) => {
                let [seconds, nanoseconds] = *when;
                if !(0..1_000_000_000).contains(&nanoseconds) {
                    return EINVAL;
                }
                let when = (seconds.max(0) as u64).saturating_mul(1_000_000_000).saturating_add(nanoseconds as u64);
                let now = time::now(clock);
                if when <= now {
                    return ETIMEDOUT;
                }
                // OS_CLOCK_MACH_ABSOLUTE_TIME
                os_sync_wait_on_address_with_timeout(address, value as u64, 4, 0, 32, when - now)
            }
        };
        if r >= 0 {
            0
        } else {
            errno::to_linux(errno::get())
        }
    })
}

/// Wakes one of those that sleep on the address, or all. True if someone was there.
pub unsafe fn wake(at: &AtomicU32, all: bool) -> bool {
    let address = at.as_ptr() as *const c_void;
    errno::kept(|| if all { os_sync_wake_by_address_all(address, 4, 0) == 0 } else { os_sync_wake_by_address_any(address, 4, 0) == 0 })
}

/// The word of a guest's object at a place counted in words.
unsafe fn word<'a>(object: *mut u32, i: usize) -> &'a AtomicU32 {
    AtomicU32::from_ptr(object.add(i))
}

/// Waits on the monotonic and real clocks only; anything else is the caller's mistake.
fn clock_is_good(clock: c_int) -> bool {
    clock == 0 || clock == 1
}

// ---- mutex: word 0 is the state (0 free, 1 taken, 2 taken and waited for) with the kind in bits 14 and 15, as Android's constants have
// it; word 1 the owner and word 2 how often again, for the kinds that care

const RECURSIVE: u32 = 1;

unsafe extern "C" fn mutex_init(m: *mut u32, attributes: *const i64) -> c_int {
    let kind = if attributes.is_null() { 0 } else { *attributes as u32 & 15 };
    std::ptr::write_bytes(m, 0, 10);
    *m = kind << 14;
    0
}

/// Takes the lock whose kind bits are `kind`, waiting if it must.
unsafe fn acquire(m: &AtomicU32, kind: u32, until: Deadline) -> c_int {
    if m.compare_exchange(kind, kind | 1, Acquire, Relaxed).is_ok() {
        return 0;
    }
    while m.swap(kind | 2, Acquire) != kind {
        match wait(m, kind | 2, until) {
            ETIMEDOUT => return ETIMEDOUT,
            EINVAL => return EINVAL,
            _ => {}
        }
    }
    0
}

/// The kinds that know their owner.
#[cold]
unsafe fn lock_owned(m: *mut u32, until: Deadline, try_only: bool) -> c_int {
    let state = word(m, 0);
    let bits = state.load(Relaxed) & 0xc000;
    let me = threads::tid();
    let (owner, again) = (word(m, 1), word(m, 2));
    if owner.load(Relaxed) == me && state.load(Relaxed) != bits {
        if bits >> 14 == RECURSIVE {
            return if again.fetch_add(1, Relaxed) == u32::MAX { EAGAIN } else { 0 };
        }
        return if try_only { EBUSY } else { EDEADLK };
    }
    let r = if try_only {
        state.compare_exchange(bits, bits | 1, Acquire, Relaxed).map_or(EBUSY, |_| 0)
    } else {
        acquire(state, bits, until)
    };
    if r == 0 {
        owner.store(me, Relaxed);
    }
    r
}

#[inline]
unsafe fn lock(m: *mut u32, until: Deadline) -> c_int {
    let state = word(m, 0);
    if state.compare_exchange(0, 1, Acquire, Relaxed).is_ok() {
        return 0;
    }
    if state.load(Relaxed) & 0xc000 == 0 {
        acquire(state, 0, until)
    } else {
        lock_owned(m, until, false)
    }
}

unsafe extern "C" fn mutex_lock(m: *mut u32) -> c_int {
    lock(m, None)
}

unsafe extern "C" fn mutex_trylock(m: *mut u32) -> c_int {
    let state = word(m, 0);
    if state.compare_exchange(0, 1, Acquire, Relaxed).is_ok() {
        return 0;
    }
    if state.load(Relaxed) & 0xc000 == 0 {
        EBUSY
    } else {
        lock_owned(m, None, true)
    }
}

#[cold]
unsafe fn unlock_other(m: *mut u32, seen: u32) -> c_int {
    let state = word(m, 0);
    let bits = seen & 0xc000;
    if bits != 0 {
        if word(m, 1).load(Relaxed) != threads::tid() || seen == bits {
            return EPERM;
        }
        let again = word(m, 2);
        if again.load(Relaxed) > 0 {
            again.fetch_sub(1, Relaxed);
            return 0;
        }
        word(m, 1).store(0, Relaxed);
    }
    if state.swap(bits, Release) == bits | 2 {
        wake(state, false);
    }
    0
}

#[inline]
unsafe extern "C" fn mutex_unlock(m: *mut u32) -> c_int {
    let state = word(m, 0);
    match state.compare_exchange(1, 0, Release, Relaxed) {
        Ok(_) => 0,
        Err(seen) => unlock_other(m, seen),
    }
}

unsafe extern "C" fn mutex_destroy(m: *mut u32) -> c_int {
    if *m & 3 != 0 {
        EBUSY
    } else {
        0
    }
}

unsafe extern "C" fn mutex_timedlock(m: *mut u32, when: *const [i64; 2]) -> c_int {
    lock(m, Some((0, when)))
}
unsafe extern "C" fn mutex_timedlock_monotonic(m: *mut u32, when: *const [i64; 2]) -> c_int {
    lock(m, Some((1, when)))
}
unsafe extern "C" fn mutex_clocklock(m: *mut u32, clock: c_int, when: *const [i64; 2]) -> c_int {
    if clock_is_good(clock) {
        lock(m, Some((clock, when)))
    } else {
        EINVAL
    }
}

// ---- attributes: a `long` with the kind in bits 0 to 3, "shared" in bit 4, the protocol in bit 5

unsafe extern "C" fn attr_init(a: *mut i64) -> c_int {
    *a = 0;
    0
}
unsafe extern "C" fn attr_destroy(a: *mut i64) -> c_int {
    *a = -1;
    0
}

/// `set` and `get` of one field of an attribute.
macro_rules! field {
    ($set:ident, $get:ident, $shift:literal, $mask:literal, $most:literal) => {
        unsafe extern "C" fn $set(a: *mut i64, value: c_int) -> c_int {
            if !(0..=$most).contains(&value) {
                return EINVAL;
            }
            *a = *a & !($mask << $shift) | (value as i64) << $shift;
            0
        }
        unsafe extern "C" fn $get(a: *const i64, value: *mut c_int) -> c_int {
            *value = (*a >> $shift & $mask) as c_int;
            0
        }
    };
}

field!(mutexattr_settype, mutexattr_gettype, 0, 15, 2);
field!(mutexattr_setpshared, mutexattr_getpshared, 4, 1, 1);
field!(mutexattr_setprotocol, mutexattr_getprotocol, 5, 1, 1);
// of a condition: "shared" in bit 0, the monotonic clock in bit 1
field!(condattr_setpshared, condattr_getpshared, 0, 1, 1);
field!(rwlockattr_setpshared, rwlockattr_getpshared, 0, 1, 1);
field!(rwlockattr_setkind, rwlockattr_getkind, 1, 1, 1);

unsafe extern "C" fn condattr_setclock(a: *mut i64, clock: c_int) -> c_int {
    if !clock_is_good(clock) {
        return EINVAL;
    }
    *a = *a & !2 | (clock as i64) << 1;
    0
}
unsafe extern "C" fn condattr_getclock(a: *const i64, clock: *mut c_int) -> c_int {
    *clock = (*a >> 1 & 1) as c_int;
    0
}

// ---- condition: word 0 is "shared" (bit 0), "monotonic" (bit 1) and above them how often it was signalled

unsafe extern "C" fn cond_init(c: *mut u32, attributes: *const i64) -> c_int {
    std::ptr::write_bytes(c, 0, 12);
    if !attributes.is_null() {
        *c = *attributes as u32 & 3;
    }
    0
}

unsafe fn signal(c: *mut u32, all: bool) -> c_int {
    let state = word(c, 0);
    state.fetch_add(4, SeqCst);
    wake(state, all);
    0
}
unsafe extern "C" fn cond_signal(c: *mut u32) -> c_int {
    signal(c, false)
}
unsafe extern "C" fn cond_broadcast(c: *mut u32) -> c_int {
    signal(c, true)
}

unsafe fn cond_sleep(c: *mut u32, m: *mut u32, until: Deadline) -> c_int {
    let state = word(c, 0);
    let seen = state.load(SeqCst);
    let r = mutex_unlock(m);
    if r != 0 {
        return r;
    }
    let r = wait(state, seen, until);
    lock(m, None);
    match r {
        ETIMEDOUT | EINVAL => r,
        _ => 0,
    }
}

unsafe extern "C" fn cond_wait(c: *mut u32, m: *mut u32) -> c_int {
    cond_sleep(c, m, None)
}
unsafe extern "C" fn cond_timedwait(c: *mut u32, m: *mut u32, when: *const [i64; 2]) -> c_int {
    let clock = (*c >> 1 & 1) as c_int;
    cond_sleep(c, m, Some((clock, when)))
}
unsafe extern "C" fn cond_timedwait_monotonic(c: *mut u32, m: *mut u32, when: *const [i64; 2]) -> c_int {
    cond_sleep(c, m, Some((1, when)))
}
unsafe extern "C" fn cond_clockwait(c: *mut u32, m: *mut u32, clock: c_int, when: *const [i64; 2]) -> c_int {
    if clock_is_good(clock) {
        cond_sleep(c, m, Some((clock, when)))
    } else {
        EINVAL
    }
}
unsafe extern "C" fn cond_timedwait_relative(c: *mut u32, m: *mut u32, length: *const [i64; 2]) -> c_int {
    let [seconds, nanoseconds] = *length;
    let end = time::now(1).saturating_add((seconds.max(0) as u64).saturating_mul(1_000_000_000).saturating_add(nanoseconds as u64));
    let end = [(end / 1_000_000_000) as i64, (end % 1_000_000_000) as i64];
    cond_sleep(c, m, Some((1, &end)))
}
unsafe extern "C" fn cond_destroy(_c: *mut u32) -> c_int {
    0
}

// ---- read-write lock: word 0 is the writer's bit or the number of readers, 1 how many sleep, 2 how many writers wait, 3 whether writers
// go first, 4 the writer, 5 how often it was let go, which is what sleepers watch

const WRITER: u32 = 1 << 31;

unsafe extern "C" fn rwlock_init(l: *mut u32, attributes: *const i64) -> c_int {
    std::ptr::write_bytes(l, 0, 14);
    if !attributes.is_null() {
        *l.add(3) = (*attributes >> 1 & 1) as u32;
    }
    0
}

unsafe fn read_now(l: *mut u32) -> bool {
    let state = word(l, 0);
    let mut s = state.load(SeqCst);
    loop {
        if s & WRITER != 0 || *l.add(3) != 0 && word(l, 2).load(SeqCst) != 0 {
            return false;
        }
        match state.compare_exchange_weak(s, s + 1, Acquire, SeqCst) {
            Ok(_) => return true,
            Err(now) => s = now,
        }
    }
}

unsafe fn write_now(l: *mut u32) -> bool {
    let taken = word(l, 0).compare_exchange(0, WRITER, Acquire, Relaxed).is_ok();
    if taken {
        word(l, 4).store(threads::tid(), Relaxed);
    }
    taken
}

unsafe fn rw_lock(l: *mut u32, write: bool, until: Deadline) -> c_int {
    let take = if write { write_now } else { read_now };
    if take(l) {
        return 0;
    }
    if word(l, 0).load(Relaxed) & WRITER != 0 && word(l, 4).load(Relaxed) == threads::tid() {
        return EDEADLK;
    }
    let (sleepers, writers, turns) = (word(l, 1), word(l, 2), word(l, 5));
    if write {
        writers.fetch_add(1, SeqCst);
    }
    sleepers.fetch_add(1, SeqCst);
    let r = loop {
        let turn = turns.load(SeqCst);
        if take(l) {
            break 0;
        }
        match wait(turns, turn, until) {
            e @ (ETIMEDOUT | EINVAL) => break e,
            _ => {}
        }
    };
    sleepers.fetch_sub(1, SeqCst);
    if write {
        writers.fetch_sub(1, SeqCst);
        if r != 0 {
            // readers may have held back for this writer
            turns.fetch_add(1, SeqCst);
            wake(turns, true);
        }
    }
    r
}

unsafe extern "C" fn rwlock_unlock(l: *mut u32) -> c_int {
    let state = word(l, 0);
    let s = state.load(Relaxed);
    if s == 0 {
        return EPERM;
    }
    if s & WRITER != 0 {
        if word(l, 4).load(Relaxed) != threads::tid() {
            return EPERM;
        }
        word(l, 4).store(0, Relaxed);
        state.store(0, SeqCst);
    } else if state.fetch_sub(1, SeqCst) != 1 {
        return 0;
    }
    let turns = word(l, 5);
    turns.fetch_add(1, SeqCst);
    if word(l, 1).load(SeqCst) != 0 {
        wake(turns, true);
    }
    0
}

unsafe extern "C" fn rwlock_destroy(l: *mut u32) -> c_int {
    if *l != 0 {
        EBUSY
    } else {
        0
    }
}
unsafe extern "C" fn rdlock(l: *mut u32) -> c_int {
    rw_lock(l, false, None)
}
unsafe extern "C" fn wrlock(l: *mut u32) -> c_int {
    rw_lock(l, true, None)
}
unsafe extern "C" fn tryrdlock(l: *mut u32) -> c_int {
    if read_now(l) {
        0
    } else {
        EBUSY
    }
}
unsafe extern "C" fn trywrlock(l: *mut u32) -> c_int {
    if write_now(l) {
        0
    } else {
        EBUSY
    }
}
unsafe extern "C" fn timedrdlock(l: *mut u32, when: *const [i64; 2]) -> c_int {
    rw_lock(l, false, Some((0, when)))
}
unsafe extern "C" fn timedwrlock(l: *mut u32, when: *const [i64; 2]) -> c_int {
    rw_lock(l, true, Some((0, when)))
}
unsafe extern "C" fn timedrdlock_monotonic(l: *mut u32, when: *const [i64; 2]) -> c_int {
    rw_lock(l, false, Some((1, when)))
}
unsafe extern "C" fn timedwrlock_monotonic(l: *mut u32, when: *const [i64; 2]) -> c_int {
    rw_lock(l, true, Some((1, when)))
}
unsafe extern "C" fn clockrdlock(l: *mut u32, clock: c_int, when: *const [i64; 2]) -> c_int {
    if clock_is_good(clock) {
        rw_lock(l, false, Some((clock, when)))
    } else {
        EINVAL
    }
}
unsafe extern "C" fn clockwrlock(l: *mut u32, clock: c_int, when: *const [i64; 2]) -> c_int {
    if clock_is_good(clock) {
        rw_lock(l, true, Some((clock, when)))
    } else {
        EINVAL
    }
}

// ---- once: an `int`, 0 before, 1 while, 2 after

unsafe extern "C" fn once(state: *mut u32, f: extern "C" fn()) -> c_int {
    let state = word(state, 0);
    loop {
        match state.compare_exchange(0, 1, Acquire, Acquire) {
            Ok(_) => {
                f();
                state.store(2, Release);
                wake(state, true);
                return 0;
            }
            Err(2) => return 0,
            Err(_) => {
                wait(state, 1, None);
            }
        }
    }
}

// ---- semaphore: word 0 the count, word 1 how many sleep

const SEM_MOST: u32 = 0x3fff_ffff;

unsafe extern "C" fn sem_init(s: *mut u32, _shared: c_int, value: u32) -> c_int {
    if value > SEM_MOST {
        return errno::fail(EINVAL);
    }
    std::ptr::write_bytes(s, 0, 4);
    *s = value;
    0
}
unsafe extern "C" fn sem_destroy(_s: *mut u32) -> c_int {
    0
}

unsafe fn sem_take(s: *mut u32) -> bool {
    word(s, 0).fetch_update(SeqCst, SeqCst, |v| v.checked_sub(1)).is_ok()
}

unsafe fn sem_sleep(s: *mut u32, until: Deadline) -> c_int {
    let (value, sleepers) = (word(s, 0), word(s, 1));
    loop {
        if sem_take(s) {
            return 0;
        }
        sleepers.fetch_add(1, SeqCst);
        let r = wait(value, 0, until);
        sleepers.fetch_sub(1, SeqCst);
        if r != 0 && !sem_take(s) {
            return errno::fail(r);
        } else if r != 0 {
            return 0;
        }
    }
}

unsafe extern "C" fn sem_wait(s: *mut u32) -> c_int {
    sem_sleep(s, None)
}
unsafe extern "C" fn sem_trywait(s: *mut u32) -> c_int {
    if sem_take(s) {
        0
    } else {
        errno::fail(EAGAIN)
    }
}
unsafe extern "C" fn sem_timedwait(s: *mut u32, when: *const [i64; 2]) -> c_int {
    sem_sleep(s, Some((0, when)))
}
unsafe extern "C" fn sem_timedwait_monotonic(s: *mut u32, when: *const [i64; 2]) -> c_int {
    sem_sleep(s, Some((1, when)))
}
unsafe extern "C" fn sem_clockwait(s: *mut u32, clock: c_int, when: *const [i64; 2]) -> c_int {
    if clock_is_good(clock) {
        sem_sleep(s, Some((clock, when)))
    } else {
        errno::fail(EINVAL)
    }
}
unsafe extern "C" fn sem_post(s: *mut u32) -> c_int {
    if word(s, 0).fetch_update(SeqCst, SeqCst, |v| (v < SEM_MOST).then(|| v + 1)).is_err() {
        return errno::fail(super::errno::EOVERFLOW);
    }
    if word(s, 1).load(SeqCst) != 0 {
        wake(word(s, 0), false);
    }
    0
}
unsafe extern "C" fn sem_getvalue(s: *mut u32, value: *mut c_int) -> c_int {
    *value = word(s, 0).load(SeqCst) as c_int;
    0
}

// ---- barrier: word 0 how many it takes, 1 how many are there, 2 how often it opened

unsafe extern "C" fn barrier_init(b: *mut u32, _attributes: *const c_int, count: u32) -> c_int {
    if count == 0 {
        return EINVAL;
    }
    std::ptr::write_bytes(b, 0, 8);
    *b = count;
    0
}

unsafe extern "C" fn barrier_wait(b: *mut u32) -> c_int {
    let (arrived, opened) = (word(b, 1), word(b, 2));
    let turn = opened.load(SeqCst);
    if arrived.fetch_add(1, SeqCst) + 1 == *b {
        arrived.store(0, SeqCst);
        opened.fetch_add(1, SeqCst);
        wake(opened, true);
        return -1; // PTHREAD_BARRIER_SERIAL_THREAD
    }
    while opened.load(SeqCst) == turn {
        wait(opened, turn, None);
    }
    0
}
unsafe extern "C" fn barrier_destroy(b: *mut u32) -> c_int {
    if word(b, 1).load(SeqCst) != 0 {
        EBUSY
    } else {
        0
    }
}
unsafe extern "C" fn barrierattr_init(a: *mut c_int) -> c_int {
    *a = 0;
    0
}
unsafe extern "C" fn barrierattr_destroy(_a: *mut c_int) -> c_int {
    0
}
unsafe extern "C" fn barrierattr_setpshared(a: *mut c_int, value: c_int) -> c_int {
    *a = value & 1;
    0
}
unsafe extern "C" fn barrierattr_getpshared(a: *const c_int, value: *mut c_int) -> c_int {
    *value = *a;
    0
}

// ---- spin lock

unsafe extern "C" fn spin_init(l: *mut u32, _shared: c_int) -> c_int {
    *l = 0;
    0
}
unsafe extern "C" fn spin_destroy(_l: *mut u32) -> c_int {
    0
}
unsafe extern "C" fn spin_trylock(l: *mut u32) -> c_int {
    word(l, 0).compare_exchange(0, 1, Acquire, Relaxed).map_or(EBUSY, |_| 0)
}
unsafe extern "C" fn spin_lock(l: *mut u32) -> c_int {
    let mut tries = 0u32;
    while spin_trylock(l) != 0 {
        tries += 1;
        if tries % 64 == 0 {
            sched_yield();
        }
        std::hint::spin_loop();
    }
    0
}
unsafe extern "C" fn spin_unlock(l: *mut u32) -> c_int {
    word(l, 0).store(0, Release);
    0
}

pub fn table() -> Table {
    table! {
        "pthread_mutex_init" => mutex_init, "pthread_mutex_destroy" => mutex_destroy, "pthread_mutex_lock" => mutex_lock,
        "pthread_mutex_trylock" => mutex_trylock, "pthread_mutex_unlock" => mutex_unlock, "pthread_mutex_timedlock" => mutex_timedlock,
        "pthread_mutex_timedlock_monotonic_np" => mutex_timedlock_monotonic, "pthread_mutex_clocklock" => mutex_clocklock,
        "pthread_mutexattr_init" => attr_init, "pthread_mutexattr_destroy" => attr_destroy, "pthread_mutexattr_settype" => mutexattr_settype,
        "pthread_mutexattr_gettype" => mutexattr_gettype, "pthread_mutexattr_setpshared" => mutexattr_setpshared,
        "pthread_mutexattr_getpshared" => mutexattr_getpshared, "pthread_mutexattr_setprotocol" => mutexattr_setprotocol,
        "pthread_mutexattr_getprotocol" => mutexattr_getprotocol,
        "pthread_cond_init" => cond_init, "pthread_cond_destroy" => cond_destroy, "pthread_cond_signal" => cond_signal,
        "pthread_cond_broadcast" => cond_broadcast, "pthread_cond_wait" => cond_wait, "pthread_cond_timedwait" => cond_timedwait,
        "pthread_cond_timedwait_monotonic_np" => cond_timedwait_monotonic, "pthread_cond_timedwait_monotonic" => cond_timedwait_monotonic,
        "pthread_cond_clockwait" => cond_clockwait, "pthread_cond_timedwait_relative_np" => cond_timedwait_relative,
        "pthread_condattr_init" => attr_init, "pthread_condattr_destroy" => attr_destroy, "pthread_condattr_setclock" => condattr_setclock,
        "pthread_condattr_getclock" => condattr_getclock, "pthread_condattr_setpshared" => condattr_setpshared,
        "pthread_condattr_getpshared" => condattr_getpshared,
        "pthread_rwlock_init" => rwlock_init, "pthread_rwlock_destroy" => rwlock_destroy, "pthread_rwlock_rdlock" => rdlock,
        "pthread_rwlock_wrlock" => wrlock, "pthread_rwlock_tryrdlock" => tryrdlock, "pthread_rwlock_trywrlock" => trywrlock,
        "pthread_rwlock_unlock" => rwlock_unlock, "pthread_rwlock_timedrdlock" => timedrdlock, "pthread_rwlock_timedwrlock" => timedwrlock,
        "pthread_rwlock_timedrdlock_monotonic_np" => timedrdlock_monotonic, "pthread_rwlock_timedwrlock_monotonic_np" => timedwrlock_monotonic,
        "pthread_rwlock_clockrdlock" => clockrdlock, "pthread_rwlock_clockwrlock" => clockwrlock,
        "pthread_rwlockattr_init" => attr_init, "pthread_rwlockattr_destroy" => attr_destroy,
        "pthread_rwlockattr_setpshared" => rwlockattr_setpshared, "pthread_rwlockattr_getpshared" => rwlockattr_getpshared,
        "pthread_rwlockattr_setkind_np" => rwlockattr_setkind, "pthread_rwlockattr_getkind_np" => rwlockattr_getkind,
        "pthread_once" => once,
        "sem_init" => sem_init, "sem_destroy" => sem_destroy, "sem_wait" => sem_wait, "sem_trywait" => sem_trywait,
        "sem_timedwait" => sem_timedwait, "sem_timedwait_monotonic_np" => sem_timedwait_monotonic, "sem_clockwait" => sem_clockwait,
        "sem_post" => sem_post, "sem_getvalue" => sem_getvalue,
        "pthread_barrier_init" => barrier_init, "pthread_barrier_wait" => barrier_wait, "pthread_barrier_destroy" => barrier_destroy,
        "pthread_barrierattr_init" => barrierattr_init, "pthread_barrierattr_destroy" => barrierattr_destroy,
        "pthread_barrierattr_setpshared" => barrierattr_setpshared, "pthread_barrierattr_getpshared" => barrierattr_getpshared,
        "pthread_spin_init" => spin_init, "pthread_spin_destroy" => spin_destroy, "pthread_spin_lock" => spin_lock,
        "pthread_spin_trylock" => spin_trylock, "pthread_spin_unlock" => spin_unlock,
    }
}
