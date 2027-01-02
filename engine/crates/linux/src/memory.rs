//! `madvise(MADV_DONTNEED)`: Linux gives private memory back at once, and it reads as zeros from then on. macOS only takes note of the
//! wish and leaves the old contents. Android's garbage collectors rely on the zeros.
use crate::sys::*;

/// The protection of the memory at or after `at`, whether it is shared, and where that stretch begins and ends.
unsafe fn stretch(at: usize) -> Option<(c_int, bool, usize, usize)> {
    let (mut from, mut size, mut info, mut count, mut object) = (at as u64, 0u64, [0i32; 9], 9u32, 0u32);
    let error = mach_vm_region(mach_task_self_, &mut from, &mut size, VM_REGION_BASIC_INFO_64, info.as_mut_ptr(), &mut count, &mut object);
    (error == 0).then_some((info[0], info[3] != 0, from as usize, (from + size) as usize))
}

/// # Safety
/// As for `madvise`: whoever uses the memory has to expect the zeros.
#[no_mangle]
pub unsafe extern "C" fn capdroid_madvise(address: *mut c_void, length: usize, advice: c_int) -> c_int {
    if advice != MADV_DONTNEED {
        return madvise(address, length, advice);
    }
    let (mut at, end) = (address as usize, address as usize + length);
    while at < end {
        let Some((protection, shared, from, to)) = stretch(at) else { break };
        let (from, to) = (from.max(at), to.min(end));
        if from >= end {
            break; // nothing there, which Linux reports and nobody minds
        }
        if shared {
            madvise(from as *mut c_void, to - from, advice);
        } else if mmap(from as *mut c_void, to - from, protection, MAP_PRIVATE | MAP_ANON | MAP_FIXED, -1, 0) == MAP_FAILED {
            return -1;
        }
        at = to;
    }
    0
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn given_back_memory_reads_as_zeros_and_keeps_its_protection() {
        const PAGE: usize = 16384;
        unsafe {
            let all = mmap(std::ptr::null_mut(), 4 * PAGE, 3, MAP_PRIVATE | MAP_ANON, -1, 0) as *mut u8;
            all.write_bytes(7, 4 * PAGE);
            assert_eq!(mprotect(all.add(2 * PAGE) as *mut c_void, PAGE, 0), 0);
            assert_eq!(capdroid_madvise(all.add(PAGE) as *mut c_void, 3 * PAGE, MADV_DONTNEED), 0);
            assert_eq!((*all, *all.add(PAGE - 1), *all.add(PAGE), *all.add(4 * PAGE - 1)), (7, 7, 0, 0));
            assert_eq!(stretch(all as usize + 2 * PAGE).unwrap().0, 0);
            all.add(PAGE).write(1);
            assert_eq!(mprotect(all.add(2 * PAGE) as *mut c_void, PAGE, 1), 0);
            assert_eq!(*all.add(2 * PAGE), 0);
        }
    }
}
