//! Sockets and pipes, whose Linux calls take "close on exec" and "do not block" along.
use crate::sys::*;

const FLAGS: c_int = LINUX_CLOEXEC | LINUX_NONBLOCK;

#[no_mangle]
pub unsafe extern "C" fn capdroid_socket(domain: c_int, kind: c_int, protocol: c_int) -> c_int {
    with_flags(socket(domain, kind & !FLAGS, protocol), kind)
}

#[no_mangle]
pub unsafe extern "C" fn capdroid_socketpair(domain: c_int, kind: c_int, protocol: c_int, fds: *mut c_int) -> c_int {
    let made = socketpair(domain, kind & !FLAGS, protocol, fds);
    if made == 0 {
        with_flags(*fds, kind);
        with_flags(*fds.add(1), kind);
    }
    made
}

/// On macOS the new socket takes over "do not block" from the one that listens, on Linux it does not.
#[no_mangle]
pub unsafe extern "C" fn accept4(fd: c_int, address: *mut c_void, length: *mut c_uint, flags: c_int) -> c_int {
    let new = accept(fd, address, length);
    if new >= 0 {
        fcntl(new, F_SETFL, fcntl(new, F_GETFL) & !O_NONBLOCK);
    }
    with_flags(new, flags)
}

#[no_mangle]
pub unsafe extern "C" fn pipe2(fds: *mut c_int, flags: c_int) -> c_int {
    let made = pipe(fds);
    if made == 0 {
        with_flags(*fds, flags);
        with_flags(*fds.add(1), flags);
    }
    made
}

#[no_mangle]
pub unsafe extern "C" fn dup3(from: c_int, to: c_int, flags: c_int) -> c_int {
    if from == to {
        return fail(EINVAL);
    }
    with_flags(dup2(from, to), flags & LINUX_CLOEXEC)
}
