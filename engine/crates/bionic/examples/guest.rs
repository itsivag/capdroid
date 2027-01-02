//! Loads one of Android's native libraries and calls its `int test(void)`: 0 is good. Guest code and data sharing a page need the host to
//! hand faults on (`capdroid_native_fault`), which is done here as a runtime would.
//!
//! `guest --missing` reads names of functions and says which of them Android's C library here does not have.
use std::ffi::{c_void, CString};

/// macOS's `struct sigaction`.
#[repr(C)]
struct Action {
    handler: usize,
    mask: u32,
    flags: i32,
}

extern "C" {
    fn sigaction(signal: i32, new: *const Action, old: *mut Action) -> i32;
}

/// A fault: the library's pages may want to change over; else it is a real one.
unsafe extern "C" fn fault(signal: i32, info: *const u8, context: *const u8) {
    let address = *(info.add(24) as *const usize);
    let machine = *(context.add(48) as *const *const u8);
    let pc = *(machine.add(272) as *const usize);
    if !bionic::loader::capdroid_native_fault(address, pc) {
        eprintln!("fault {signal} at {address:#x}, pc {pc:#x}: {:?} {:#x}", bionic::loader::at(pc).map(|l| (l.name.clone(), pc - l.base)), *(pc as *const u32));
        sigaction(signal, &Action { handler: 0, mask: 0, flags: 0 }, std::ptr::null_mut());
    }
}

fn main() {
    let path = std::env::args().nth(1).expect("guest LIBRARY");
    if path == "--missing" {
        for name in std::io::stdin().lines().map(Result::unwrap) {
            if bionic::libc::find(&CString::new(name.as_str()).unwrap()).is_none() {
                println!("{name}");
            }
        }
        return;
    }
    // SIGSEGV and SIGBUS, with SA_SIGINFO
    for signal in [11, 10] {
        unsafe { sigaction(signal, &Action { handler: fault as *const c_void as usize, mask: 0, flags: 0x40 }, std::ptr::null_mut()) };
    }
    if let Ok(folder) = std::env::var("CAPDROID_TEST_DIR") {
        // the tests' own idea of a phone
        std::fs::create_dir_all(format!("{folder}/phone/data")).unwrap();
        bionic::libc::files::set_roots(&[("/data", &format!("{folder}/phone/data")), ("/system", &format!("{folder}/phone/system"))]);
        bionic::libc::set_library_folders(&[folder]);
    }
    let l = bionic::loader::open(&path, None, &[]).unwrap_or_else(|e| panic!("{e}"));
    let test = bionic::loader::symbol(&l, c"test").expect("no test()");
    let test: extern "C" fn() -> i32 = unsafe { std::mem::transmute(test) };
    let code = test();
    // through the guest's own `exit`, so that what it registered for the end runs
    let exit: extern "C" fn(i32) = unsafe { std::mem::transmute(bionic::libc::find(c"exit").unwrap()) };
    exit(code);
}
