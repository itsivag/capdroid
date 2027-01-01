//! What the Java runtime, a program of macOS's, needs to run a library of Android's: loading it, its methods in the form that the
//! runtime calls them, and a `JNIEnv` whose functions of any number of arguments can be called from it.
//!
//! The runtime calls a native method as Apple's C does: an argument that goes on the stack takes as many bytes as its type has. Android
//! gives each one eight. So each method gets a few instructions of its own that lay the arguments anew. The other way, the functions of
//! the `JNIEnv` table with any number of arguments (and those with a `va_list`) read them as Apple's C passes them; for calls that come
//! from a library of Android's they are read as Android passes them, by the method's signature, and handed on as an array.
use crate::mac::*;
use crate::va::VaList;
use crate::{libc, loader};
use std::cell::RefCell;
use std::collections::HashMap;
use std::ffi::{CStr, CString};
use std::sync::{Arc, Mutex, OnceLock};

const MAP_JIT: c_int = 0x800;
const ROOM: usize = 4 << 20;

extern "C" {
    fn pthread_jit_write_protect_np(on: c_int);
}

/// The signature of a method, in Dex's one letter for the result and one for each argument.
type Shorty = unsafe extern "C" fn(method: usize) -> *const c_char;
static SHORTY: OnceLock<Shorty> = OnceLock::new();

/// Writes instructions into memory of their own, and returns where. It is memory that counts as the guest's.
fn emit(code: &[u32]) -> usize {
    static LEFT: Mutex<(usize, usize)> = Mutex::new((0, 0));
    let mut left = LEFT.lock().unwrap();
    let size = (code.len() * 4).next_multiple_of(16);
    if left.0 + size > left.1 {
        let p = unsafe { mmap(std::ptr::null_mut(), ROOM, PROT_READ | PROT_WRITE | PROT_EXEC, MAP_PRIVATE | MAP_ANON | MAP_JIT, -1, 0) };
        assert!(p != MAP_FAILED, "no memory for the code of native methods");
        loader::add_range(p as usize, ROOM);
        *left = (p as usize, p as usize + ROOM);
    }
    let at = left.0;
    left.0 += size;
    unsafe {
        pthread_jit_write_protect_np(0);
        std::ptr::copy_nonoverlapping(code.as_ptr(), at as *mut u32, code.len());
        pthread_jit_write_protect_np(1);
        sys_icache_invalidate(at as *mut c_void, size);
    }
    at
}

/// Puts the addresses behind the instructions, and makes each `ldr` of a literal (marked `LOAD | n << 28 | register`) reach the `n`th.
fn with_addresses(mut code: Vec<u32>, addresses: &[usize]) -> usize {
    if code.len() % 2 != 0 {
        code.push(0);
    }
    let end = code.len();
    for (at, i) in code.iter_mut().enumerate().take(end) {
        if *i & 0x0fff_ff00 == LOAD {
            let (n, register) = ((*i >> 28) as usize, *i & 31);
            *i = 0x5800_0000 | ((end + 2 * n - at) as u32) << 5 | register;
        }
    }
    for &a in addresses {
        code.extend([a as u32, (a >> 32) as u32]);
    }
    emit(&code)
}
const LOAD: u32 = 0x0fee_d000;
const fn load(register: u32, n: u32) -> u32 {
    LOAD | n << 28 | register
}

/// What an argument of less than 32 bits is.
#[derive(Clone, Copy)]
pub enum Narrow {
    /// An unsigned byte
    Byte,
    /// A signed short
    Short,
}

/// A function that makes 32 bits of the narrow arguments in these registers and goes on at `function`: a caller of macOS's does that
/// itself, one of Android's does not. All other registers and the stack stay as they are.
pub fn widening(function: usize, registers: &[u32], size: Narrow) -> usize {
    // uxtb or sxth of a register to itself
    let extend = match size {
        Narrow::Byte => 0x5300_1c00,
        Narrow::Short => 0x1300_3c00,
    };
    let mut code: Vec<u32> = registers.iter().map(|&r| extend | r << 5 | r).collect();
    code.extend([load(16, 0), 0xd61f_0200]); // ldr x16; br x16
    with_addresses(code, &[function])
}

// ---- native methods

/// The instructions that lay the arguments on the stack anew and call `function`.
fn relaying(function: usize, shorty: &[u8], critical: bool) -> usize {
    let (mut integers, mut vectors, mut from, mut to) = (if critical { 0 } else { 2 }, 0, 0u32, 0u32);
    let mut moves = vec![];
    for &kind in &shorty[1..] {
        // the size of the type, and how to load it
        let (size, load) = match kind {
            b'Z' => (1, 0x3940_0000),
            b'B' => (1, 0x39c0_0000),
            b'C' => (2, 0x7940_0000),
            b'S' => (2, 0x79c0_0000),
            b'I' | b'F' => (4, 0xb940_0000),
            _ => (8, 0xf940_0000),
        };
        let count = if matches!(kind, b'F' | b'D') { &mut vectors } else { &mut integers };
        if *count < 8 {
            *count += 1;
            continue;
        }
        from = from.next_multiple_of(size);
        // ldr w9 or x9, [x29, #16 + from]; str x9, [sp, #to]
        moves.extend([load | ((16 + from) / size) << 10 | 29 << 5 | 9, 0xf900_03e9 | (to / 8) << 10]);
        from += size;
        to += 8;
    }
    // stp x29, x30, [sp, #-16]!; mov x29, sp; sub sp, sp, #room
    let mut code = vec![0xa9bf_7bfd, 0x9100_03fd, 0xd100_03ff | to.next_multiple_of(16) << 10];
    code.extend(moves);
    // ldr x16; blr x16; mov sp, x29; ldp x29, x30, [sp], #16; ret
    code.extend([load(16, 0), 0xd63f_0200, 0x9100_03bf, 0xa8c1_7bfd, 0xd65f_03c0]);
    with_addresses(code, &[function])
}

/// What the runtime is to call for a native method at `function`. That is the function itself when it is one of macOS's.
///
/// # Safety
/// `shorty` is a method's signature as a C text.
#[no_mangle]
pub unsafe extern "C" fn capdroid_guest_method(function: usize, shorty: *const c_char, critical: bool) -> usize {
    static MADE: Mutex<Option<HashMap<(usize, Vec<u8>, bool), usize>>> = Mutex::new(None);
    if !loader::defined_in(function).is_empty() {
        return function;
    }
    let shorty = CStr::from_ptr(shorty).to_bytes().to_vec();
    let mut made = MADE.lock().unwrap();
    let made = made.get_or_insert_with(HashMap::new);
    if made.values().any(|&m| m == function) {
        return function; // already one of ours
    }
    *made.entry((function, shorty.clone(), critical)).or_insert_with(|| relaying(function, &shorty, critical))
}

// ---- the JNIEnv's functions

/// The arguments that follow the first `kind & 255` of a call, as an array of `jvalue`; `kind & 256` says they are in a `va_list`.
/// `frame` is what `from_variadic` saved: the registers x0 to x7, q0 to q7, a list of what follows, and room for the array.
unsafe extern "C" fn prepare(frame: *mut u64, kind: usize) {
    let named = kind & 255;
    let list = if kind & 256 != 0 { *frame.add(named) as *mut VaList } else { frame.add(24).cast() };
    let mut list = (*list).copy();
    let shorty = CStr::from_ptr(SHORTY.get().unwrap()(*frame.add(named - 1) as usize)).to_bytes();
    let values = frame.add(30);
    for (i, &kind) in shorty[1..].iter().enumerate() {
        *values.add(i) = match kind {
            b'F' => (list.double() as f32).to_bits() as u64,
            b'D' => list.double().to_bits(),
            _ => list.word(),
        };
    }
    *frame.add(named) = values as u64;
}

/// A function of the table with any number of arguments. From macOS's code it is the original (x16). From the guest's, the one that
/// takes an array (x15) is called with what `prepare` made. x17 is `kind`. Which it is, the return address says.
#[unsafe(naked)]
unsafe extern "C" fn from_variadic() {
    std::arch::naked_asm!(
        "adrp x9, {ranges}@PAGE",
        "add x9, x9, {ranges}@PAGEOFF",
        "ldar x10, [x9]",
        "add x9, x9, #8",
        "1:",
        "cbz x10, 2f",
        "ldp x11, x12, [x9], #16",
        "sub x13, x30, x11",
        "cmp x13, x12",
        "b.lo 3f",
        "sub x10, x10, #1",
        "b 1b",
        "2:",
        "br x16",
        "3:",
        "stp x29, x30, [sp, #-16]!",
        "mov x29, sp",
        "sub sp, sp, #2288",
        "stp x0, x1, [sp]", "stp x2, x3, [sp, #16]", "stp x4, x5, [sp, #32]", "stp x6, x7, [sp, #48]",
        "stp q0, q1, [sp, #64]", "stp q2, q3, [sp, #96]", "stp q4, q5, [sp, #128]", "stp q6, q7, [sp, #160]",
        // Android's va_list: the stack, the ends of the saved registers, and how far before them the next ones are
        "add x9, x29, #16",
        "add x10, sp, #64",
        "stp x9, x10, [sp, #192]",
        "add x9, sp, #192",
        "str x9, [sp, #208]",
        "and x9, x17, #255",
        "lsl x9, x9, #3",
        "sub x9, x9, #64",
        "mov w10, #-128",
        "stp w9, w10, [sp, #216]",
        "str x15, [sp, #224]",
        "mov x0, sp",
        "mov x1, x17",
        "bl {prepare}",
        "ldp x0, x1, [sp]", "ldp x2, x3, [sp, #16]", "ldr x4, [sp, #32]",
        "ldr x16, [sp, #224]",
        "blr x16",
        "mov sp, x29",
        "ldp x29, x30, [sp], #16",
        "ret",
        ranges = sym loader::RANGES,
        prepare = sym prepare,
    )
}

/// The table's places of `NewObject` and `Call...Method`, each followed by its `V` and `A` form, and the arguments before the list.
const VARIADIC: [(usize, usize, usize); 4] = [(28, 1, 3), (34, 10, 3), (64, 10, 4), (114, 10, 3)];
/// The places of `Set...Field` with a type of less than 32 bits, and what makes w3 of 32: a caller of macOS's does that itself.
const NARROW: [(usize, u32); 8] =
    [(105, 0x5300_1c63), (106, 0x1300_1c63), (107, 0x5300_3c63), (108, 0x1300_3c63), (155, 0x5300_1c63), (156, 0x1300_1c63), (157, 0x5300_3c63), (158, 0x1300_3c63)];

/// The table to give a thread instead of the runtime's `original` of `count` places.
///
/// # Safety
/// `original` is a `JNINativeInterface`.
#[no_mangle]
pub unsafe extern "C" fn capdroid_guest_table(original: *const usize, count: usize) -> *const usize {
    static MADE: Mutex<Option<HashMap<usize, &'static [usize]>>> = Mutex::new(None);
    let mut made = MADE.lock().unwrap();
    let made = made.get_or_insert_with(HashMap::new);
    if let Some(t) = made.values().find(|t| t.as_ptr() == original) {
        return t.as_ptr();
    }
    made.entry(original as usize)
        .or_insert_with(|| {
            let mut table = std::slice::from_raw_parts(original, count).to_vec();
            for (first, types, named) in VARIADIC {
                for place in (0..types).map(|t| first + 3 * t) {
                    for (entry, kind) in [(place, named), (place + 1, named | 256)] {
                        // ldr x16; ldr x15; ldr x9; movz x17, #kind; br x9
                        let code = vec![load(16, 0), load(15, 1), load(9, 2), 0xd280_0011 | (kind as u32) << 5, 0xd61f_0120];
                        table[entry] = with_addresses(code, &[table[entry], table[place + 2], from_variadic as *const () as usize]);
                    }
                }
            }
            for (place, extend) in NARROW {
                table[place] = with_addresses(vec![extend, load(16, 0), 0xd61f_0200], &[table[place]]);
            }
            table.leak()
        })
        .as_ptr()
}

// ---- libraries

thread_local!(static ERROR: RefCell<CString> = RefCell::default());

/// To be called first: the folder with the system's libraries for macOS, the program's `sigaction` (which may put itself before the
/// guest's handlers, as the runtime's does), and what tells a method's signature.
///
/// # Safety
/// The arguments are what their names say.
#[no_mangle]
pub unsafe extern "C" fn capdroid_guest_setup(host_folder: *const c_char, sigaction: usize, shorty: Shorty) {
    loader::set_host_folder(&CStr::from_ptr(host_folder).to_string_lossy());
    libc::signals::set_sigaction(sigaction);
    let _ = SHORTY.set(shorty);
}

/// Loads a library; `folders` with colons between says where the libraries that it needs may be. Null if it cannot be.
///
/// # Safety
/// Both are C texts, or `folders` is null.
#[no_mangle]
pub unsafe extern "C" fn capdroid_guest_open(path: *const c_char, folders: *const c_char) -> *const c_void {
    let folders: Vec<String> = libc::text(folders).split(':').filter(|f| !f.is_empty()).map(str::to_string).collect();
    if !folders.is_empty() {
        libc::set_library_folders(&folders);
    }
    match loader::open(&CStr::from_ptr(path).to_string_lossy(), None, &folders) {
        Ok(l) => Arc::into_raw(l).cast(),
        Err(e) => {
            ERROR.with(|at| *at.borrow_mut() = CString::new(e.replace('\0', "")).unwrap());
            std::ptr::null()
        }
    }
}

/// Why the last `capdroid_guest_open` of this thread failed.
#[no_mangle]
pub extern "C" fn capdroid_guest_error() -> *const c_char {
    ERROR.with(|e| e.borrow().as_ptr())
}

/// A symbol of a library. `JNI_OnLoad` and `JNI_OnUnload` come ready to be called by the runtime.
///
/// # Safety
/// `library` is from `capdroid_guest_open`, `name` a C text.
#[no_mangle]
pub unsafe extern "C" fn capdroid_guest_symbol(library: *const loader::Library, name: *const c_char) -> usize {
    Arc::increment_strong_count(library);
    let library = Arc::from_raw(library);
    let name = CStr::from_ptr(name);
    if name.to_bytes().starts_with(b"JNI_On") {
        // two pointers and no JNIEnv before them
        return loader::guest_symbol(&library, name).map_or(0, |at| capdroid_guest_method(at, c"ILL".as_ptr(), true));
    }
    loader::symbol(&library, name).unwrap_or(0)
}
