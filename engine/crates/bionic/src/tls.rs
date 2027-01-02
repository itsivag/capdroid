//! Where a thread's own data is.
//!
//! Android's code finds it from the register `tpidr_el0`, which macOS does not keep for a thread. When a library is loaded, each such read
//! becomes one of `tpidrro_el0`, where macOS has its own list of the thread's values. The only fixed place that Android's compilers use in it is
//! number 5, for a check of the stack that only needs a value that stays as it is, and that place does on macOS. All other
//! variables are asked for through the functions here.
use crate::mac::*;
use std::arch::naked_asm;
use std::sync::{Mutex, OnceLock};

#[derive(Clone, Copy)]
pub struct Module {
    pub image: usize,
    pub filled: usize,
    pub size: usize,
    pub align: usize,
}

static MODULES: Mutex<Vec<Module>> = Mutex::new(Vec::new());

/// A thread's blocks, by module. It never moves while the thread lives: the code below keeps no lock.
const MOST: usize = 1024;

#[repr(C)]
pub struct Index {
    pub module: usize,
    pub offset: usize,
}

pub fn add(m: Module) -> usize {
    let mut all = MODULES.lock().unwrap();
    assert!(all.len() < MOST, "too many native libraries with variables of a thread");
    all.push(m);
    all.len() - 1
}

/// Filled before the first library is bound. The code below reads it.
static mut KEY_OFFSET: usize = 0;

pub fn key() -> usize {
    static KEY: OnceLock<usize> = OnceLock::new();
    *KEY.get_or_init(|| unsafe {
        crate::libc::threads::destructors_key();
        let mut key = 0;
        assert_eq!(pthread_key_create(&mut key, Some(end)), 0);
        KEY_OFFSET = key * 8;
        key
    })
}

/// The guest's own destructors of keys may still use the variables: they are freed in macOS's third round of destructors.
unsafe extern "C" fn end(blocks: *mut c_void) {
    let blocks = blocks as *mut *mut c_void;
    let rounds = blocks.add(MOST) as *mut usize;
    if *rounds < 2 {
        *rounds += 1;
        pthread_setspecific(key(), blocks as *const c_void);
        return;
    }
    (0..MOST).for_each(|i| free(*blocks.add(i)));
    drop(Vec::from_raw_parts(blocks, MOST + 1, MOST + 1));
}

unsafe extern "C" fn block(module: usize) -> usize {
    let mut blocks = pthread_getspecific(key()) as *mut *mut c_void;
    if blocks.is_null() {
        blocks = vec![std::ptr::null_mut(); MOST + 1].leak().as_mut_ptr();
        pthread_setspecific(key(), blocks as *const c_void);
    }
    if (*blocks.add(module)).is_null() {
        let m = MODULES.lock().unwrap()[module];
        let mut p = std::ptr::null_mut();
        assert_eq!(posix_memalign(&mut p, m.align.max(16), m.size.max(1)), 0);
        std::ptr::write_bytes(p as *mut u8, 0, m.size);
        std::ptr::copy_nonoverlapping(m.image as *const u8, p as *mut u8, m.filled);
        *blocks.add(module) = p;
    }
    *blocks.add(module) as usize
}

pub unsafe extern "C" fn tls_get_addr(i: *const Index) -> usize {
    block((*i).module) + (*i).offset
}

/// Gives the distance from the thread's register to a variable. The caller expects every register but x0 to stay as it was.
#[unsafe(naked)]
pub unsafe extern "C" fn descriptor() {
    naked_asm!(
        "stp x1, x2, [sp, #-32]!",
        "stp x3, x30, [sp, #16]",
        "ldr x0, [x0, #8]",
        "ldp x1, x2, [x0]",
        "adrp x3, {offset}@PAGE",
        "ldr x3, [x3, {offset}@PAGEOFF]",
        "mrs x0, tpidrro_el0",
        "ldr x3, [x0, x3]",
        "cbz x3, 1f",
        "ldr x3, [x3, x1, lsl #3]",
        "cbz x3, 1f",
        "add x3, x3, x2",
        "sub x0, x3, x0",
        "ldp x3, x30, [sp, #16]",
        "ldp x1, x2, [sp], #32",
        "ret",
        "1:",
        "sub sp, sp, #640",
        "stp q0, q1, [sp, #128]", "stp q2, q3, [sp, #160]", "stp q4, q5, [sp, #192]", "stp q6, q7, [sp, #224]",
        "stp q8, q9, [sp, #256]", "stp q10, q11, [sp, #288]", "stp q12, q13, [sp, #320]", "stp q14, q15, [sp, #352]",
        "stp q16, q17, [sp, #384]", "stp q18, q19, [sp, #416]", "stp q20, q21, [sp, #448]", "stp q22, q23, [sp, #480]",
        "stp q24, q25, [sp, #512]", "stp q26, q27, [sp, #544]", "stp q28, q29, [sp, #576]", "stp q30, q31, [sp, #608]",
        "stp x4, x5, [sp, #0]", "stp x6, x7, [sp, #16]", "stp x8, x9, [sp, #32]", "stp x10, x11, [sp, #48]",
        "stp x12, x13, [sp, #64]", "stp x14, x15, [sp, #80]", "stp x16, x17, [sp, #96]", "stp x29, x2, [sp, #112]",
        "mov x0, x1",
        "bl {block}",
        "ldp x29, x2, [sp, #112]",
        "add x0, x0, x2",
        "mrs x1, tpidrro_el0",
        "sub x0, x0, x1",
        "ldp q0, q1, [sp, #128]", "ldp q2, q3, [sp, #160]", "ldp q4, q5, [sp, #192]", "ldp q6, q7, [sp, #224]",
        "ldp q8, q9, [sp, #256]", "ldp q10, q11, [sp, #288]", "ldp q12, q13, [sp, #320]", "ldp q14, q15, [sp, #352]",
        "ldp q16, q17, [sp, #384]", "ldp q18, q19, [sp, #416]", "ldp q20, q21, [sp, #448]", "ldp q22, q23, [sp, #480]",
        "ldp q24, q25, [sp, #512]", "ldp q26, q27, [sp, #544]", "ldp q28, q29, [sp, #576]", "ldp q30, q31, [sp, #608]",
        "ldp x4, x5, [sp, #0]", "ldp x6, x7, [sp, #16]", "ldp x8, x9, [sp, #32]", "ldp x10, x11, [sp, #48]",
        "ldp x12, x13, [sp, #64]", "ldp x14, x15, [sp, #80]", "ldp x16, x17, [sp, #96]",
        "add sp, sp, #640",
        "ldp x3, x30, [sp, #16]",
        "ldp x1, x2, [sp], #32",
        "ret",
        offset = sym KEY_OFFSET,
        block = sym block,
    )
}

/// The same for a variable that may be missing: a distance that leads to address 0, plus the wish of the caller.
#[unsafe(naked)]
pub unsafe extern "C" fn descriptor_of_nothing() {
    naked_asm!("ldr x0, [x0, #8]", "str x1, [sp, #-16]!", "mrs x1, tpidrro_el0", "sub x0, x0, x1", "ldr x1, [sp], #16", "ret")
}
