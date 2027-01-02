//! What Linux knows about a process and a thread.
use crate::sys::*;

const PR_SET_NAME: c_int = 15;
const PR_GET_NAME: c_int = 16;
const PR_GET_DUMPABLE: c_int = 3;
const PR_SET_DUMPABLE: c_int = 4;
const PR_SET_VMA: c_int = 0x53564d41;

/// Names of threads are real. Names of memory and "may be dumped" are taken and have no effect. Anything else is unknown.
#[no_mangle]
pub unsafe extern "C" fn capdroid_prctl(what: c_int, argument: usize) -> c_int {
    match what {
        PR_SET_NAME => {
            pthread_setname_np(argument as *const c_char);
            0
        }
        PR_GET_NAME => {
            let mut name = [0u8; 64];
            pthread_getname_np(pthread_self(), name.as_mut_ptr().cast(), name.len());
            name[15] = 0;
            std::ptr::copy_nonoverlapping(name.as_ptr(), argument as *mut u8, 16);
            0
        }
        PR_GET_DUMPABLE => 1,
        PR_SET_DUMPABLE | PR_SET_VMA => 0,
        _ => fail(EINVAL),
    }
}

/// No process here has any of Linux's special rights.
#[no_mangle]
pub unsafe extern "C" fn capget(_header: *mut c_void, data: *mut [c_uint; 6]) -> c_int {
    if !data.is_null() {
        *data = [0; 6];
    }
    0
}
#[no_mangle]
pub extern "C" fn capset(_header: *mut c_void, _data: *const c_void) -> c_int {
    fail(1) // not permitted
}
