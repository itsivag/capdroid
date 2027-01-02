//! Memory: `mmap` and what goes with it, and what Android's `malloc` offers beyond macOS's.
//!
//! macOS does not let memory be written and run at the same time. What asks for both is one or the other at a time, and changes over when a
//! thread tries the other (`capdroid_native_fault`): compilers inside apps (V8, LuaJIT, Mono) work that way, with a fault for each change.
use super::errno::{self, fail, sys};
use super::Table;
use crate::mac::*;
use crate::{loader, table};

extern "C" {
    #[link_name = "mmap"]
    fn mac_mmap(address: *mut c_void, length: usize, protection: c_int, flags: c_int, fd: c_int, offset: i64) -> *mut c_void;
    fn msync(address: *mut c_void, length: usize, flags: c_int) -> c_int;
    fn mlock(address: *const c_void, length: usize) -> c_int;
    fn munlock(address: *const c_void, length: usize) -> c_int;
    fn mincore(address: *const c_void, length: usize, into: *mut u8) -> c_int;
    fn pread(fd: c_int, to: *mut c_void, n: usize, at: i64) -> isize;
    fn malloc_size(p: *const c_void) -> usize;
    fn realloc(p: *mut c_void, size: usize) -> *mut c_void;
    fn mstats() -> Statistics;
}

const PAGE: usize = 16384;

/// Linux's flags of `mmap` to macOS's.
fn flags_of(linux: c_int) -> c_int {
    let mut mac = if linux & 3 == 2 { 2 } else { 1 }; // private, shared
    if linux & 0x10 != 0 {
        mac |= 0x10; // fixed
    }
    if linux & 0x20 != 0 {
        mac |= 0x1000; // anonymous
    }
    if linux & 0x4000 != 0 {
        mac |= 0x40; // no reserve
    }
    mac
}

fn both(protection: c_int) -> bool {
    protection & 6 == 6
}

pub unsafe extern "C" fn mmap(address: *mut c_void, length: usize, protection: c_int, flags: c_int, fd: c_int, offset: i64) -> *mut c_void {
    let protection = protection & 7;
    // MAP_ANONYMOUS is 0x20. A memory file sealed against writing cannot get a new mapping that writes.
    if flags & 0x20 == 0 && protection & 2 != 0 && super::files::memfd_write_sealed(fd) {
        errno::set(errno::EPERM);
        return MAP_FAILED;
    }
    let first = if both(protection) { protection & !4 } else { protection };
    // a private part of a file that does not begin at one of macOS's pages is read into memory of its own
    let copied = flags & 0x20 == 0 && offset as usize % PAGE != 0 && flags & 3 == 2;
    let mac = if copied { flags_of(flags | 0x20) } else { flags_of(flags) };
    let fd_given = if flags & 0x20 != 0 || copied { -1 } else { fd };
    let exclusive = flags & 0x100000 != 0;
    let p = sys(mac_mmap(address, length, if copied { 3 } else { first }, mac, fd_given, if copied { 0 } else { offset }));
    if p == MAP_FAILED {
        return p;
    }
    if exclusive && p != address {
        crate::mac::munmap(p, length);
        errno::set(errno::EEXIST);
        return MAP_FAILED;
    }
    if copied {
        let mut done = 0;
        while done < length {
            let n = pread(fd, p.byte_add(done), length - done, offset + done as i64);
            if n <= 0 {
                break;
            }
            done += n as usize;
        }
        crate::mac::mprotect(p, length, first);
    }
    loader::forget_changing(p as usize, length);
    if both(protection) {
        loader::add_changing(p as usize, length);
    }
    p
}

unsafe extern "C" fn munmap(address: *mut c_void, length: usize) -> c_int {
    loader::forget_changing(address as usize, length);
    sys(crate::mac::munmap(address, length))
}

pub unsafe extern "C" fn mprotect(address: *mut c_void, length: usize, protection: c_int) -> c_int {
    let protection = protection & 7;
    let (mut from, mut to) = (address as usize, address as usize + length.next_multiple_of(4096));
    if from % 4096 != 0 {
        return fail(errno::EINVAL);
    }
    // Code that takes pages to be of 4 KB: more rights go to the whole page, fewer only to pages that are asked for whole.
    if protection != 0 {
        (from, to) = (from & !(PAGE - 1), to.next_multiple_of(PAGE));
    } else {
        (from, to) = (from.next_multiple_of(PAGE), to & !(PAGE - 1));
        if from >= to {
            return 0;
        }
    }
    loader::forget_changing(from, to - from);
    let now = if both(protection) { protection & !4 } else { protection };
    let r = sys(crate::mac::mprotect(from as *mut c_void, to - from, now));
    if r == 0 && both(protection) {
        loader::add_changing(from, to - from);
    }
    r
}

pub unsafe extern "C" fn madvise(address: *mut c_void, length: usize, advice: c_int) -> c_int {
    match advice {
        0..=4 => sys(capdroid_linux::memory::capdroid_madvise(address, length, advice)),
        8 => sys(capdroid_linux::memory::capdroid_madvise(address, length, 5)), // MADV_FREE
        _ => 0,                                                             // other wishes, which Linux may ignore too
    }
}

unsafe extern "C" fn posix_madvise(address: *mut c_void, length: usize, advice: c_int) -> c_int {
    errno::kept(|| if advice == 4 || madvise(address, length, advice) == 0 { 0 } else { errno::get() })
}

/// Only for memory without a file, as allocators use it.
unsafe extern "C" fn mremap(old: *mut c_void, size: usize, new_size: usize, flags: c_int, new: *mut c_void) -> *mut c_void {
    let (size, new_size) = (size.next_multiple_of(PAGE), new_size.next_multiple_of(PAGE));
    let fixed = flags & 2 != 0;
    if old as usize % PAGE != 0 || new_size == 0 {
        errno::set(errno::EINVAL);
        return MAP_FAILED;
    }
    if !fixed && new_size <= size {
        if new_size < size {
            crate::mac::munmap(old.byte_add(new_size), size - new_size);
        }
        return old;
    }
    if !fixed {
        // room right behind it?
        let want = old.byte_add(size);
        let got = mac_mmap(want, new_size - size, 3, 0x1002, -1, 0);
        if got == want {
            return old;
        }
        if got != MAP_FAILED {
            crate::mac::munmap(got, new_size - size);
        }
    }
    if flags & 1 == 0 {
        errno::set(errno::ENOMEM);
        return MAP_FAILED;
    }
    let to = sys(mac_mmap(if fixed { new } else { std::ptr::null_mut() }, new_size, 3, if fixed { 0x1012 } else { 0x1002 }, -1, 0));
    if to != MAP_FAILED {
        std::ptr::copy_nonoverlapping(old as *const u8, to as *mut u8, size.min(new_size));
        crate::mac::munmap(old, size);
    }
    to
}

unsafe extern "C" fn do_msync(address: *mut c_void, length: usize, flags: c_int) -> c_int {
    sys(msync(address, length, flags & 3 | if flags & 4 != 0 { 0x10 } else { 0 }))
}
unsafe extern "C" fn do_mlock(address: *const c_void, length: usize) -> c_int {
    sys(mlock(address, length))
}
unsafe extern "C" fn do_munlock(address: *const c_void, length: usize) -> c_int {
    sys(munlock(address, length))
}
unsafe extern "C" fn do_mincore(address: *const c_void, length: usize, into: *mut u8) -> c_int {
    let r = sys(mincore(address, length, into));
    if r == 0 {
        (0..length.div_ceil(PAGE)).for_each(|i| *into.add(i) &= 1);
    }
    r
}
unsafe extern "C" fn mlockall(_flags: c_int) -> c_int {
    fail(errno::ENOSYS)
}

unsafe extern "C" fn mempcpy(to: *mut u8, from: *const u8, n: usize) -> *mut u8 {
    std::ptr::copy_nonoverlapping(from, to, n);
    to.add(n)
}
unsafe extern "C" fn wmempcpy(to: *mut u32, from: *const u32, n: usize) -> *mut u32 {
    std::ptr::copy_nonoverlapping(from, to, n);
    to.add(n)
}
unsafe extern "C" fn memset_explicit(to: *mut u8, byte: c_int, n: usize) -> *mut u8 {
    // written so that it stays even if nobody reads it
    (0..n).for_each(|i| std::ptr::write_volatile(to.add(i), byte as u8));
    to
}
unsafe extern "C" fn gnu_basename(path: *const c_char) -> *const c_char {
    let bytes = std::ffi::CStr::from_ptr(path).to_bytes();
    path.add(bytes.iter().rposition(|&c| c == b'/').map_or(0, |i| i + 1))
}

/// Android's compares as GNU's does, with the caller's argument last; macOS's `qsort_r` passes it first.
unsafe extern "C" fn qsort_r(all: *mut c_void, n: usize, size: usize, compare: Compare, argument: *mut c_void) {
    unsafe extern "C" fn swapped(with: *mut c_void, a: *const c_void, b: *const c_void) -> c_int {
        let (compare, argument) = *(with as *const (Compare, *mut c_void));
        compare(a, b, argument)
    }
    extern "C" {
        #[link_name = "qsort_r"]
        fn mac_qsort_r(all: *mut c_void, n: usize, size: usize, with: *mut c_void, compare: unsafe extern "C" fn(*mut c_void, *const c_void, *const c_void) -> c_int);
    }
    let mut with = (compare, argument);
    mac_qsort_r(all, n, size, &mut with as *mut _ as *mut c_void, swapped)
}
type Compare = unsafe extern "C" fn(*const c_void, *const c_void, *mut c_void) -> c_int;

// ---- malloc

unsafe extern "C" fn memalign(align: usize, size: usize) -> *mut c_void {
    let align = align.max(8).next_power_of_two();
    let mut p = std::ptr::null_mut();
    let e = posix_memalign(&mut p, align, size);
    if e != 0 {
        errno::set(e);
    }
    p
}

pub unsafe extern "C" fn memrchr(at: *const u8, byte: c_int, n: usize) -> *const u8 {
    (0..n).rev().map(|i| at.add(i)).find(|&p| *p == byte as u8).unwrap_or(std::ptr::null())
}

unsafe extern "C" fn reallocarray(p: *mut c_void, n: usize, size: usize) -> *mut c_void {
    match n.checked_mul(size) {
        Some(all) => realloc(p, all),
        None => {
            errno::set(errno::ENOMEM);
            std::ptr::null_mut()
        }
    }
}

unsafe extern "C" fn usable_size(p: *const c_void) -> usize {
    if p.is_null() {
        0
    } else {
        malloc_size(p)
    }
}

/// macOS's `struct mstats`.
#[repr(C)]
struct Statistics {
    total: usize,
    chunks_used: usize,
    bytes_used: usize,
    chunks_free: usize,
    bytes_free: usize,
}

/// Android's `struct mallinfo`: ten sizes.
#[repr(C)]
struct Mallinfo([usize; 10]);

unsafe extern "C" fn mallinfo() -> Mallinfo {
    let s = mstats();
    Mallinfo([s.total, s.chunks_free, 0, 0, 0, s.total, 0, s.bytes_used, s.bytes_free, 0])
}

unsafe extern "C" fn mallopt(_what: c_int, _value: c_int) -> c_int {
    0 // no setting of Android's allocator is there to change
}

pub fn table() -> Table {
    table! {
        "mmap" => mmap, "mmap64" => mmap, "munmap" => munmap, "mprotect" => mprotect, "madvise" => madvise, "posix_madvise" => posix_madvise,
        "mremap" => mremap, "msync" => do_msync, "mlock" => do_mlock, "munlock" => do_munlock, "mlockall" => mlockall, "mincore" => do_mincore,
        "qsort_r" => qsort_r, "mempcpy" => mempcpy, "wmempcpy" => wmempcpy, "memset_explicit" => memset_explicit, "__gnu_basename" => gnu_basename, "memalign" => memalign, "memrchr" => memrchr, "reallocarray" => reallocarray, "malloc_usable_size" => usable_size,
        "mallinfo" => mallinfo, "mallopt" => mallopt,
    }
}
