//! `epoll` on macOS's `kqueue`. There, reading and writing are two entries of one descriptor. Here they are put together again.
use crate::sys::*;

pub const EPOLLIN: u32 = 1;
pub const EPOLLOUT: u32 = 4;
pub const EPOLLERR: u32 = 8;
pub const EPOLLHUP: u32 = 0x10;
pub const EPOLLRDHUP: u32 = 0x2000;
pub const EPOLLONESHOT: u32 = 1 << 30;
pub const EPOLLET: u32 = 1 << 31;
pub const EPOLL_CTL_ADD: c_int = 1;
pub const EPOLL_CTL_DEL: c_int = 2;
pub const EPOLL_CTL_MOD: c_int = 3;

const READ: i16 = -1;
const WRITE: i16 = -2;
const ADD: u16 = 1;
const DELETE: u16 = 2;
const ONESHOT: u16 = 0x10;
const CLEAR: u16 = 0x20;
const ERROR: u16 = 0x4000;
const EOF: u16 = 0x8000;

#[repr(C)]
#[derive(Clone, Copy)]
pub struct epoll_event {
    pub events: u32,
    pub data: u64,
}

#[no_mangle]
pub unsafe extern "C" fn epoll_create1(flags: c_int) -> c_int {
    with_flags(kqueue(), flags & LINUX_CLOEXEC)
}

#[no_mangle]
pub unsafe extern "C" fn epoll_create(_size: c_int) -> c_int {
    epoll_create1(0)
}

unsafe fn change(queue: c_int, fd: c_int, filter: i16, flags: u16, data: u64) -> c_int {
    let one = kevent { ident: fd as usize, filter, flags, fflags: 0, data: 0, udata: data };
    kevent(queue, &one, 1, std::ptr::null_mut(), 0, std::ptr::null())
}

/// Adding a descriptor that is there already changes it, where Linux refuses with `EEXIST`. Nobody can tell from `kqueue`.
#[no_mangle]
pub unsafe extern "C" fn epoll_ctl(queue: c_int, what: c_int, fd: c_int, event: *const epoll_event) -> c_int {
    if what == EPOLL_CTL_DEL {
        let read = change(queue, fd, READ, DELETE, 0);
        let write = change(queue, fd, WRITE, DELETE, 0);
        return read.max(write);
    }
    if event.is_null() || (what != EPOLL_CTL_ADD && what != EPOLL_CTL_MOD) {
        return fail(EINVAL);
    }
    let epoll_event { events, data } = *event;
    let mut flags = ADD;
    if events & EPOLLET != 0 {
        flags |= CLEAR;
    }
    if events & EPOLLONESHOT != 0 {
        flags |= ONESHOT;
    }
    for (filter, bits) in [(READ, EPOLLIN | EPOLLRDHUP), (WRITE, EPOLLOUT)] {
        if events & bits != 0 {
            if change(queue, fd, filter, flags, data) == -1 {
                return -1;
            }
        } else {
            let error = *__error();
            change(queue, fd, filter, DELETE, 0); // not there is fine
            *__error() = error;
        }
    }
    0
}

#[no_mangle]
pub unsafe extern "C" fn epoll_wait(queue: c_int, events: *mut epoll_event, max: c_int, timeout: c_int) -> c_int {
    if max <= 0 {
        return fail(EINVAL);
    }
    let limit = timespec { tv_sec: (timeout / 1000) as c_long, tv_nsec: (timeout % 1000) as c_long * 1_000_000 };
    let limit = if timeout < 0 { std::ptr::null() } else { &limit as *const timespec };
    // Never more than there is room for: what is not fetched now comes the next time.
    let mut got = [kevent { ident: 0, filter: 0, flags: 0, fflags: 0, data: 0, udata: 0 }; 64];
    let n = kevent(queue, std::ptr::null(), 0, got.as_mut_ptr(), max.min(64), limit);
    if n < 0 {
        return -1;
    }
    let got = &got[..n as usize];
    let mut out = 0;
    for (i, e) in got.iter().enumerate() {
        let mut bits = if e.filter == WRITE { EPOLLOUT } else { EPOLLIN };
        if e.flags & EOF != 0 {
            bits |= if e.filter == WRITE { EPOLLERR | EPOLLHUP } else { EPOLLHUP };
            if e.fflags != 0 {
                bits |= EPOLLERR;
            }
        }
        if e.flags & ERROR != 0 {
            bits = EPOLLERR;
        }
        if e.flags & ONESHOT != 0 {
            let other = if e.filter == WRITE { READ } else { WRITE };
            change(queue, e.ident as c_int, other, DELETE, 0);
        }
        // the other half of a descriptor that is in the list already?
        match got[..i].iter().position(|o| o.ident == e.ident) {
            Some(before) => {
                let at = got[..before].iter().enumerate().filter(|(j, o)| !got[..*j].iter().any(|p| p.ident == o.ident)).count();
                (*events.add(at)).events |= bits;
            }
            None => {
                *events.add(out) = epoll_event { events: bits, data: e.udata };
                out += 1;
            }
        }
    }
    out as c_int
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::sockets::{capdroid_socketpair, pipe2};

    unsafe fn wait(queue: c_int, timeout: c_int) -> Vec<(u32, u64)> {
        let mut events = [epoll_event { events: 0, data: 0 }; 8];
        let n = epoll_wait(queue, events.as_mut_ptr(), 8, timeout);
        assert!(n >= 0);
        events[..n as usize].iter().map(|e| (e.events, e.data)).collect()
    }

    #[test]
    fn both_halves_of_a_socket_come_as_one() {
        unsafe {
            let (queue, mut fds) = (epoll_create1(LINUX_CLOEXEC), [0; 2]);
            assert_eq!(capdroid_socketpair(1, 1 | LINUX_NONBLOCK, 0, fds.as_mut_ptr()), 0);
            let event = epoll_event { events: EPOLLIN | EPOLLOUT, data: 0x1234_5678_9abc_def0 };
            assert_eq!(epoll_ctl(queue, EPOLL_CTL_ADD, fds[0], &event), 0);
            assert_eq!(wait(queue, 0), [(EPOLLOUT, event.data)]);
            write(fds[1], b"x".as_ptr().cast(), 1);
            assert_eq!(wait(queue, 1000), [(EPOLLIN | EPOLLOUT, event.data)]);
            let only = epoll_event { events: EPOLLIN, data: 7 };
            assert_eq!(epoll_ctl(queue, EPOLL_CTL_MOD, fds[0], &only), 0);
            assert_eq!(wait(queue, 0), [(EPOLLIN, 7)]);
            assert_eq!(epoll_ctl(queue, EPOLL_CTL_DEL, fds[0], std::ptr::null()), 0);
            assert_eq!(wait(queue, 0), []);
            assert_eq!(epoll_ctl(queue, EPOLL_CTL_DEL, fds[0], std::ptr::null()), -1);
            let _ = fds.map(|f| close(f));
            close(queue);
        }
    }

    #[test]
    fn once_is_once_until_asked_again() {
        unsafe {
            let (queue, mut fds) = (epoll_create1(0), [0; 2]);
            assert_eq!(pipe2(fds.as_mut_ptr(), LINUX_NONBLOCK | LINUX_CLOEXEC), 0);
            let event = epoll_event { events: EPOLLIN | EPOLLONESHOT, data: 1 };
            epoll_ctl(queue, EPOLL_CTL_ADD, fds[0], &event);
            write(fds[1], b"x".as_ptr().cast(), 1);
            assert_eq!(wait(queue, 1000).len(), 1);
            assert_eq!(wait(queue, 0).len(), 0);
            epoll_ctl(queue, EPOLL_CTL_MOD, fds[0], &event);
            assert_eq!(wait(queue, 0).len(), 1);
            close(fds[1]);
            let always = epoll_event { events: EPOLLIN, data: 1 };
            epoll_ctl(queue, EPOLL_CTL_MOD, fds[0], &always);
            assert_eq!(wait(queue, 0), [(EPOLLIN | EPOLLHUP, 1)]);
            close(fds[0]);
            close(queue);
        }
    }

    #[test]
    fn waits_no_longer_than_told() {
        unsafe {
            let queue = epoll_create1(0);
            let start = std::time::Instant::now();
            assert_eq!(wait(queue, 60), []);
            assert!((55..1000).contains(&start.elapsed().as_millis()));
            close(queue);
        }
    }
}
