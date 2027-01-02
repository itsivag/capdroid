//! `libdl`: loading libraries and asking for symbols, through `loader`.
use super::{files, Table};
use crate::loader::{self, Library};
use crate::mac::*;
use crate::table;
use std::cell::RefCell;
use std::collections::HashMap;
use std::ffi::{CStr, CString};
use std::os::fd::FromRawFd;
use std::sync::{Arc, Mutex, RwLock};

static FOLDERS: RwLock<Vec<String>> = RwLock::new(Vec::new());

/// Where `dlopen` looks for a library that is named without a path, as folders of the Mac.
pub fn set_library_folders(folders: &[String]) {
    *FOLDERS.write().unwrap() = folders.to_vec();
}

thread_local!(static ERROR: RefCell<(CString, bool)> = RefCell::new((CString::default(), false)));

fn failed(text: String) -> *mut c_void {
    ERROR.with(|e| *e.borrow_mut() = (CString::new(text.replace('\0', "")).unwrap(), true));
    std::ptr::null_mut()
}

unsafe extern "C" fn dlerror() -> *const c_char {
    ERROR.with(|e| {
        let mut e = e.borrow_mut();
        if std::mem::take(&mut e.1) {
            e.0.as_ptr()
        } else {
            std::ptr::null()
        }
    })
}

/// The handle of `dlopen(NULL)`.
static EVERYTHING: u8 = 0;

enum Handle {
    Everything,
    Next,
    System(&'static str),
    Own(Arc<Library>),
}

fn handle(h: *mut c_void) -> Option<Handle> {
    // RTLD_DEFAULT is 0 and RTLD_NEXT is -1
    if h.is_null() || h as *const u8 == &EVERYTHING {
        return Some(Handle::Everything);
    }
    if h as isize == -1 {
        return Some(Handle::Next);
    }
    if let Some(s) = loader::SYSTEM.iter().find(|s| *s as *const &str == h as *const &str) {
        return Some(Handle::System(s));
    }
    loader::loaded().into_iter().find(|l| Arc::as_ptr(l) == h as *const Library).map(Handle::Own)
}

/// As on Android, whoever asks while another thread loads a library waits for it: one that is listed may not be ready yet.
unsafe fn load(name: *const c_char, flags: c_int, file: Option<(&std::fs::File, u64)>, caller: usize) -> *mut c_void {
    loader::turn(|| load_now(name, flags, file, caller))
}

unsafe fn load_now(name: *const c_char, flags: c_int, file: Option<(&std::fs::File, u64)>, caller: usize) -> *mut c_void {
    if name.is_null() {
        return &EVERYTHING as *const u8 as *mut c_void;
    }
    let name = CStr::from_ptr(name).to_string_lossy().into_owned();
    let short = name.rsplit('/').next().unwrap();
    let system = !name.contains('/') || name.starts_with("/system/") || name.starts_with("/apex/");
    if let Some(l) = loader::stand_in(short).filter(|_| system) {
        return Arc::as_ptr(&l) as *mut c_void;
    }
    if let Some(s) = loader::SYSTEM.iter().find(|s| system && **s == short) {
        return s as *const &str as *mut c_void;
    }
    let own = |l: &Arc<Library>| Arc::as_ptr(l) as *mut c_void;
    let real = if name.contains('/') {
        let c = CString::new(name.as_str()).unwrap();
        files::path(c.as_ptr()).to_string_lossy().into_owned()
    } else {
        name.clone()
    };
    if file.is_none() {
        if let Some(l) = loader::loaded().iter().find(|l| l.path == real || !name.contains('/') && (l.name == name || l.path.ends_with(&format!("/{name}")))) {
            return own(l);
        }
    }
    if flags & 4 != 0 {
        return std::ptr::null_mut(); // RTLD_NOLOAD
    }
    let mut folders = FOLDERS.read().unwrap().clone();
    if let Some((folder, _)) = loader::at(caller).as_ref().and_then(|l| l.path.rsplit_once('/')) {
        folders.push(folder.to_string());
    }
    let path = if real.contains('/') || file.is_some() {
        real
    } else {
        // the first folder that has it, a plain one or inside an archive
        let found = folders.iter().map(|f| format!("{f}/{name}")).find(|p| loader::exists(p));
        match found {
            Some(p) => p,
            None => return failed(format!("dlopen failed: library \"{name}\" not found")),
        }
    };
    match loader::open(&path, file, &folders) {
        Ok(l) => own(&l),
        Err(e) => failed(e),
    }
}

unsafe extern "C" fn open_from(name: *const c_char, flags: c_int, caller: usize) -> *mut c_void {
    load(name, flags, None, caller)
}

/// Android's `android_dlextinfo`: flags, a place to load to, a folder's descriptor, then the file's and the place in it.
#[repr(C)]
struct Extra {
    flags: u64,
    address: usize,
    size: usize,
    relro: c_int,
    file: c_int,
    offset: i64,
}

unsafe extern "C" fn open_ext_from(name: *const c_char, flags: c_int, extra: *const Extra, caller: usize) -> *mut c_void {
    extern "C" {
        fn dup(fd: c_int) -> c_int;
    }
    match extra.as_ref() {
        // ANDROID_DLEXT_USE_LIBRARY_FD, and with OFFSET the place in it
        Some(e) if e.flags & 0x10 != 0 => {
            let file = std::fs::File::from_raw_fd(dup(e.file));
            load(name, flags, Some((&file, if e.flags & 0x20 != 0 { e.offset as u64 } else { 0 })), caller)
        }
        _ => load(name, flags, None, caller),
    }
}

/// The last argument of each is the address that the call came from.
macro_rules! with_caller {
    ($($name:ident = $of:ident in $register:literal;)*) => {$(
        #[unsafe(naked)]
        unsafe extern "C" fn $name() {
            std::arch::naked_asm!(concat!("mov ", $register, ", x30"), "b {f}", f = sym $of)
        }
    )*};
}

with_caller! {
    dlopen_entry = open_from in "x2";
    dlopen_ext_entry = open_ext_from in "x3";
    dlsym_entry = symbol_from in "x2";
    dlvsym_entry = version_from in "x3";
}

unsafe fn lookup(h: *mut c_void, name: &CStr, caller: usize) -> Option<usize> {
    let everywhere = || loader::SYSTEM.iter().find_map(|s| loader::system_symbol(s, name));
    match handle(h)? {
        Handle::Everything => loader::turn(|| loader::loaded().iter().find_map(|l| loader::own_symbol(l, name))).or_else(everywhere),
        Handle::Next => loader::at(caller).and_then(|l| loader::next_symbol(&l, name)).or_else(everywhere),
        Handle::System(s) => loader::system_symbol(s, name),
        Handle::Own(l) => loader::symbol(&l, name),
    }
}

unsafe extern "C" fn symbol_from(h: *mut c_void, name: *const c_char, caller: usize) -> *mut c_void {
    let name = CStr::from_ptr(name);
    match lookup(h, name, caller) {
        Some(a) => a as *mut c_void,
        None => failed(format!("undefined symbol: {}", name.to_string_lossy())),
    }
}

unsafe extern "C" fn version_from(h: *mut c_void, name: *const c_char, _version: *const c_char, caller: usize) -> *mut c_void {
    symbol_from(h, name, caller)
}

unsafe extern "C" fn dlclose(h: *mut c_void) -> c_int {
    // loaded libraries stay (see `loader`)
    match handle(h) {
        Some(_) => 0,
        None => {
            failed("invalid handle".to_string());
            -1
        }
    }
}

/// A library's path as a C text that stays.
fn path_of(l: &Library) -> *const c_char {
    static ALL: Mutex<Option<HashMap<String, &'static CStr>>> = Mutex::new(None);
    ALL.lock()
        .unwrap()
        .get_or_insert_with(HashMap::new)
        .entry(l.path.clone())
        .or_insert_with(|| Box::leak(CString::new(l.path.as_str()).unwrap().into_boxed_c_str()))
        .as_ptr()
}

#[repr(C)]
struct Found {
    file: *const c_char,
    base: usize,
    symbol: *const c_char,
    address: usize,
}

unsafe extern "C" fn dladdr(address: usize, to: *mut Found) -> c_int {
    let Some(l) = loader::at(address) else { return 0 };
    let symbol = loader::nearest(&l, address);
    to.write(Found {
        file: path_of(&l),
        base: l.start,
        symbol: symbol.map_or(std::ptr::null(), |s| s.0.as_ptr()),
        address: symbol.map_or(0, |s| s.1),
    });
    1
}

#[repr(C)]
struct PhdrInfo {
    base: usize,
    name: *const c_char,
    headers: *const c_void,
    count: u16,
    loads: u64,
    unloads: u64,
    tls: usize,
    tls_data: *const c_void,
}

/// Used by a library's own search for exception handlers.
unsafe extern "C" fn dl_iterate_phdr(f: extern "C" fn(*mut PhdrInfo, usize, *mut c_void) -> c_int, data: *mut c_void) -> c_int {
    let all = loader::loaded();
    for l in &all {
        let headers = l.headers.as_ptr() as *const c_void;
        let mut info = PhdrInfo {
            base: l.base, name: path_of(l), headers, count: l.headers.len() as u16, loads: all.len() as u64, unloads: 0, tls: 0,
            tls_data: std::ptr::null(),
        };
        let r = f(&mut info, size_of::<PhdrInfo>(), data);
        if r != 0 {
            return r;
        }
    }
    0
}

unsafe extern "C" fn target_sdk() -> c_int {
    super::properties::get("ro.capdroid.target_sdk").and_then(|v| v.parse().ok()).unwrap_or(37)
}

pub fn table() -> Table {
    table! {
        "dlopen" => dlopen_entry, "android_dlopen_ext" => dlopen_ext_entry, "dlsym" => dlsym_entry, "dlvsym" => dlvsym_entry,
        "dlerror" => dlerror, "dlclose" => dlclose, "dladdr" => dladdr, "dl_iterate_phdr" => dl_iterate_phdr,
        "android_get_application_target_sdk_version" => target_sdk, "__tls_get_addr" => crate::tls::tls_get_addr,
    }
}
