//! Loads Android's native libraries: maps the file, binds it to what it needs, runs its constructors.
use crate::elf::*;
use crate::{gl, libc, mac::*, tls};
use std::collections::{BTreeSet, HashMap};
use std::ffi::{CStr, CString};
use std::fs::File;
use std::os::unix::fs::FileExt;
use std::sync::atomic::{AtomicUsize, AtomicBool, Ordering};
use std::sync::{Arc, Mutex, OnceLock, RwLock};

const PAGE: usize = 16384;

pub struct Library {
    pub name: String,
    pub path: String,
    pub base: usize,
    pub start: usize,
    pub size: usize,
    pub headers: Vec<Segment>,
    pub dynamic: Dynamic,
    needed: Vec<Needed>,
    tls: Option<usize>,
    keep: AtomicBool,
    /// Set once the library's code may run: its indirections are bound and its pages have their protections.
    bound: AtomicBool,
}

#[derive(Clone)]
enum Needed {
    Ours(Arc<Library>),
    System(&'static str),
}

/// What Android itself offers to apps.
pub const SYSTEM: &[&str] = &[
    "libc.so", "libm.so", "libdl.so", "libstdc++.so", "liblog.so", "libz.so", "libandroid.so", "libjnigraphics.so", "libEGL.so", "libGLESv1_CM.so",
    "libGLESv2.so", "libGLESv3.so", "libvulkan.so", "libOpenSLES.so", "libOpenMAXAL.so", "libaaudio.so", "libamidi.so", "libmediandk.so",
    "libcamera2ndk.so", "libnativewindow.so", "libnativehelper.so", "libsync.so", "libbinder_ndk.so", "libneuralnetworks.so", "libicu.so",
];

static LOADED: RwLock<Vec<Arc<Library>>> = RwLock::new(Vec::new());

/// CapDroid's bridge brings these two of its own: once it has loaded one, that stands in for the system's.
pub fn stand_in(name: &str) -> Option<Arc<Library>> {
    if !matches!(name, "libcamera2ndk.so" | "libvulkan.so") {
        return None;
    }
    LOADED.read().unwrap().iter().find(|l| l.name == name || short(&l.path) == name).cloned()
}

/// Where the guest's code is, for who has to tell without waiting whether an address is in it: how many there are, and start and size
/// of each.
#[repr(C)]
pub struct Ranges {
    count: AtomicUsize,
    all: [[AtomicUsize; 2]; 2048],
}
pub static RANGES: Ranges = Ranges { count: AtomicUsize::new(0), all: [const { [const { AtomicUsize::new(0) }; 2] }; 2048] };

pub fn add_range(start: usize, size: usize) {
    static ADDING: Mutex<()> = Mutex::new(());
    let _one = ADDING.lock().unwrap();
    // one that a library which failed to load has left is taken again
    let n = RANGES.count.load(Ordering::Acquire);
    let at = RANGES.all[..n].iter().position(|r| r[1].load(Ordering::Acquire) == 0).unwrap_or(n);
    RANGES.all[at][0].store(start, Ordering::Release);
    RANGES.all[at][1].store(size, Ordering::Release);
    if at == n {
        RANGES.count.store(n + 1, Ordering::Release);
    }
}

fn forget_range(start: usize) {
    let n = RANGES.count.load(Ordering::Acquire);
    for r in RANGES.all[..n].iter().filter(|r| r[0].load(Ordering::Acquire) == start) {
        r[1].store(0, Ordering::Release);
    }
}
/// Where the system's libraries for macOS are.
static HOST: OnceLock<String> = OnceLock::new();

pub fn set_host_folder(path: &str) {
    let _ = HOST.set(path.to_string());
}

/// Only one library is loaded at a time, but its constructors may load others.
pub fn turn<T>(f: impl FnOnce() -> T) -> T {
    static WHO: Mutex<(usize, usize)> = Mutex::new((0, 0));
    static FREE: std::sync::Condvar = std::sync::Condvar::new();
    let me = unsafe { pthread_self() } as usize;
    let mut who = WHO.lock().unwrap();
    while who.1 != 0 && who.0 != me {
        who = FREE.wait(who).unwrap();
    }
    *who = (me, who.1 + 1);
    drop(who);
    let result = f();
    let mut who = WHO.lock().unwrap();
    who.1 -= 1;
    FREE.notify_one();
    result
}

pub fn loaded() -> Vec<Arc<Library>> {
    LOADED.read().unwrap().clone()
}

/// The library whose code or data this address is in.
pub fn at(address: usize) -> Option<Arc<Library>> {
    LOADED.read().unwrap().iter().find(|l| address.wrapping_sub(l.start) < l.size).cloned()
}

fn short(path: &str) -> &str {
    path.rsplit('/').next().unwrap_or(path)
}

/// A symbol of the system, by the name of its library.
fn system(library: &str, name: &CStr) -> Option<usize> {
    if matches!(library, "libc.so" | "libm.so" | "libdl.so" | "libstdc++.so") {
        return libc::find(name);
    }
    // A library of the host's also shows what it uses itself, macOS's C library for one: the guest's comes first
    if let Some(f) = libc::override_of(name).or_else(|| libc::find(name)) {
        return Some(f);
    }
    // these would read their arguments as macOS passes them
    if [c"gzprintf", c"gzvprintf", c"jniThrowExceptionFmt"].contains(&name) {
        return None;
    }
    let found = |handle: *mut c_void| (!handle.is_null()).then(|| unsafe { dlsym(handle, name.as_ptr()) } as usize).filter(|&a| a != 0);
    if library == "libz.so" {
        return found(host_library("/usr/lib/libz.dylib")).filter(|&a| defined_in(a).ends_with("/libz.1.dylib"));
    }
    // `dlsym` also answers with what a library only uses, macOS's C++ runtime and unwinder among it: only what is the runtime's own counts
    let folder = HOST.get().map_or("", |h| h);
    let found = |handle| found(handle).filter(|&a| !folder.is_empty() && defined_in(a).starts_with(folder));
    let own = |file: &str| found(host_library(&format!("{folder}/{file}")));
    if gl::is(library) {
        return own("libangle.so").map(|a| gl::guest(name, a));
    }
    // An app that is linked with libandroid.so before libEGL.so asks the former for OpenGL's functions too, and is answered, as it uses ANGLE
    let own = |file: &str| own(file).map(|a| if defined_in(a).ends_with("/libangle.so") { gl::guest(name, a) } else { a });
    own(library).or_else(|| match library {
        // what these have is part of the runtime itself
        "liblog.so" => found(RTLD_DEFAULT as *mut c_void),
        // windows are the drawing library's and the app's runtime's
        _ if name.to_bytes().starts_with(b"ANativeWindow_") => own("libhwui.so").or_else(|| own("libcapdroid_app.so")),
        _ => None,
    })
}

/// The file of the image that has an address.
pub(crate) fn defined_in(address: usize) -> String {
    let mut info = DlInfo { file: std::ptr::null(), base: 0, symbol: std::ptr::null(), at: 0 };
    match unsafe { dladdr(address as *const c_void, &mut info) } {
        0 => String::new(),
        _ => unsafe { CStr::from_ptr(info.file) }.to_string_lossy().into_owned(),
    }
}

#[repr(C)]
struct DlInfo {
    file: *const std::ffi::c_char,
    base: usize,
    symbol: *const std::ffi::c_char,
    at: usize,
}

extern "C" {
    fn dladdr(address: *const c_void, info: *mut DlInfo) -> std::ffi::c_int;
}

/// A library of macOS's, loaded when it is first asked for; null when there is none.
fn host_library(path: &str) -> *mut c_void {
    static OPEN: Mutex<Option<HashMap<String, usize>>> = Mutex::new(None);
    *OPEN.lock().unwrap().get_or_insert_with(HashMap::new).entry(path.to_string()).or_insert_with(|| {
        unsafe { dlopen(CString::new(path).unwrap().as_ptr(), 2) as usize }
    }) as *mut c_void
}

/// All that a library can see, nearest first.
fn group(root: &Arc<Library>) -> Vec<Needed> {
    let mut all = vec![Needed::Ours(root.clone())];
    let mut i = 0;
    while i < all.len() {
        if let Needed::Ours(l) = all[i].clone() {
            for n in &l.needed {
                let have = all.iter().any(|a| match (a, n) {
                    (Needed::Ours(a), Needed::Ours(b)) => Arc::ptr_eq(a, b),
                    (Needed::System(a), Needed::System(b)) => a == b,
                    _ => false,
                });
                if !have {
                    all.push(n.clone());
                }
            }
        }
        i += 1;
    }
    all
}

#[derive(Clone, Copy)]
enum Found {
    At(usize),
    Thread { module: usize, offset: usize },
    /// An ifunc whose library is not executable yet. The resolver is called once its pages can run.
    Resolver(usize),
}

unsafe fn found(l: &Library, s: &Symbol) -> Found {
    if s.info & 15 == STT_TLS {
        return Found::Thread { module: l.tls.unwrap_or(0), offset: s.value as usize };
    }
    let address = l.base + s.value as usize;
    if s.info & 15 == STT_GNU_IFUNC {
        if !l.bound.load(Ordering::Acquire) {
            return Found::Resolver(address);
        }
        return Found::At(choose(address));
    }
    Found::At(address)
}

/// Asks a library which of several versions of a function this processor is to use.
unsafe fn choose(f: usize) -> usize {
    #[repr(C)]
    struct Processor {
        size: u64,
        hwcap: u64,
        hwcap2: u64,
    }
    let f: extern "C" fn(u64, *const Processor) -> usize = std::mem::transmute(f);
    f(libc::HWCAP | 1 << 62, &Processor { size: 24, hwcap: libc::HWCAP, hwcap2: libc::HWCAP2 })
}

unsafe fn search(group: &[Needed], name: &CStr) -> Option<Found> {
    group.iter().find_map(|n| match n {
        Needed::Ours(l) => l.dynamic.find(name).map(|s| found(l, s)),
        Needed::System(s) => system(s, name).map(Found::At),
    })
}

/// A function that tells what is missing when it is called: many libraries name more than they use.
unsafe fn missing(name: &CStr, library: &str) -> usize {
    static MADE: Mutex<Option<HashMap<CString, usize>>> = Mutex::new(None);
    static mut ROOM: (usize, usize) = (0, 0);
    unsafe extern "C" fn tell(text: *const c_char) -> ! {
        let text = format!("capdroid: a native library called what is not there: {}\n", CStr::from_ptr(text).to_string_lossy());
        libc::log(6, "linker", &text);
        write(2, text.as_ptr() as *const c_void, text.len());
        abort()
    }
    *MADE.lock().unwrap().get_or_insert_with(HashMap::new).entry(name.to_owned()).or_insert_with(|| {
        if ROOM.0 == ROOM.1 {
            let p = mmap(std::ptr::null_mut(), PAGE, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANON, -1, 0) as usize;
            ROOM = (p, p + PAGE);
        }
        let (at, page) = (ROOM.0, ROOM.0 & !(PAGE - 1));
        ROOM.0 += 32;
        mprotect(page as *mut c_void, PAGE, PROT_READ | PROT_WRITE);
        let text = CString::new(format!("{} (wanted by {library})", name.to_string_lossy())).unwrap().into_raw();
        // ldr x0, text; ldr x16, tell; br x16
        *(at as *mut [u32; 4]) = [0x5800_0080, 0x5800_00b0, 0xd61f_0200, 0xd503_201f];
        *((at + 16) as *mut [usize; 2]) = [text as usize, tell as *const () as usize];
        mprotect(page as *mut c_void, PAGE, PROT_READ | PROT_EXEC);
        sys_icache_invalidate(at as *mut c_void, 16);
        at
    })
}

/// The code of a library: what it asks of the processor and does not get on macOS.
unsafe fn adapt(code: &mut [u32]) {
    for i in code.iter_mut() {
        if *i & !31 == 0xd53b_d040 {
            *i |= 0x20; // mrs xN, tpidr_el0: see `tls`
        }
    }
    libc::system_calls(code);
}

/// Pages in which, in libraries made for pages of 4 KB, code and variables share one of macOS's 16 KB. They are one or the other at a time.
static SHARED: RwLock<BTreeSet<usize>> = RwLock::new(BTreeSet::new());

/// Has pages that were to be both written and run change between the two, as for memory that code is made in.
pub fn add_changing(start: usize, length: usize) {
    SHARED.write().unwrap().extend((start / PAGE..(start + length).div_ceil(PAGE)).map(|p| p * PAGE));
}

pub fn forget_changing(start: usize, length: usize) {
    if SHARED.read().unwrap().range(start & !(PAGE - 1)..start + length).next().is_some() {
        SHARED.write().unwrap().retain(|&p| p + PAGE <= start || p >= start + length);
    }
}

/// To be called when a thread was stopped by a fault. True if it can go on.
#[no_mangle]
pub unsafe extern "C" fn capdroid_native_fault(address: usize, pc: usize) -> bool {
    let page = address & !(PAGE - 1);
    if !SHARED.try_read().is_ok_and(|s| s.contains(&page)) {
        return false;
    }
    let code = address & !3 == pc & !3 || pc & !(PAGE - 1) == page && address == pc;
    mprotect(page as *mut c_void, PAGE, if code { PROT_READ | PROT_EXEC } else { PROT_READ | PROT_WRITE }) == 0
}

/// Loads the library at `offset` of a file. The offset is not 0 for one that lies uncompressed in an APK.
pub fn open(path: &str, file: Option<(&File, u64)>, folders: &[String]) -> Result<Arc<Library>, String> {
    turn(|| unsafe {
        let mut fresh = vec![];
        let made = load(path, file, folders, &mut fresh);
        let made = match made {
            Ok(l) => l,
            Err(e) => {
                forget(&fresh);
                return Err(e);
            }
        };
        let all = group(&made);
        for l in &fresh {
            if let Err(e) = bind(l, &all) {
                forget(&fresh);
                return Err(e);
            }
        }
        // `load` lists a library after those that it needs
        for l in &fresh {
            construct(l);
        }
        Ok(made)
    })
}

fn forget(some: &[Arc<Library>]) {
    LOADED.write().unwrap().retain(|l| !some.iter().any(|s| Arc::ptr_eq(s, l)));
    for l in some {
        forget_range(l.start);
        unsafe { munmap(l.start as *mut c_void, l.size) };
    }
}

unsafe fn load(path: &str, file: Option<(&File, u64)>, folders: &[String], fresh: &mut Vec<Arc<Library>>) -> Result<Arc<Library>, String> {
    if let Some(l) = LOADED.read().unwrap().iter().find(|l| l.path == path) {
        return Ok(l.clone());
    }
    let own;
    let (file, start) = match file {
        Some(f) => f,
        None => {
            own = place(path)?;
            (&own.0, own.1)
        }
    };
    let fail = |e: &str| format!("dlopen failed: {path}: {e}");
    let mut header = [0u8; size_of::<Header>()];
    file.read_exact_at(&mut header, start).map_err(|_| fail("too small to be an ELF executable"))?;
    let header = std::ptr::read_unaligned(header.as_ptr() as *const Header);
    if &header.ident[..4] != b"\x7fELF" {
        return Err(fail("has bad ELF magic"));
    }
    if header.ident[4] != 2 || header.machine != 183 || header.kind != 3 {
        return Err(fail("is not a shared library for arm64"));
    }
    let mut raw = vec![0u8; header.phnum as usize * size_of::<Segment>()];
    file.read_exact_at(&mut raw, start + header.phoff).map_err(|e| fail(&e.to_string()))?;
    let headers: Vec<Segment> = (0..header.phnum as usize).map(|i| std::ptr::read_unaligned((raw.as_ptr() as *const Segment).add(i))).collect();
    let loads: Vec<&Segment> = headers.iter().filter(|h| h.kind == PT_LOAD).collect();
    let low = loads.iter().map(|h| h.vaddr as usize).min().ok_or_else(|| fail("has no loadable segments"))? & !(PAGE - 1);
    let size = (loads.iter().map(|h| (h.vaddr + h.memsz) as usize).max().unwrap() - low).next_multiple_of(PAGE);
    let memory = mmap(std::ptr::null_mut(), size, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANON, -1, 0);
    if memory == MAP_FAILED {
        return Err(fail("no memory for it"));
    }
    let base = (memory as usize).wrapping_sub(low);
    let undo = |e: String| {
        munmap(memory, size);
        e
    };
    for h in &loads {
        let to = std::slice::from_raw_parts_mut((base + h.vaddr as usize) as *mut u8, h.filesz as usize);
        file.read_exact_at(to, start + h.offset).map_err(|e| undo(fail(&e.to_string())))?;
        if h.flags & PF_X != 0 {
            adapt(std::slice::from_raw_parts_mut(((base + h.vaddr as usize + 3) & !3) as *mut u32, h.filesz as usize / 4));
        }
    }
    let dynamic = headers.iter().find(|h| h.kind == PT_DYNAMIC).ok_or_else(|| undo(fail("missing PT_DYNAMIC")))?;
    let dynamic = Dynamic::read((base + dynamic.vaddr as usize) as *const (i64, u64), base);
    let name = dynamic.soname.map_or(short(path).to_string(), |s| dynamic.string(s).to_string_lossy().into_owned());
    let tls = headers.iter().find(|h| h.kind == PT_TLS && h.memsz != 0).map(|h| {
        tls::add(tls::Module { image: base + h.vaddr as usize, filled: h.filesz as usize, size: h.memsz as usize, align: h.align as usize })
    });

    let mut needed = vec![];
    for n in &dynamic.needed {
        let n = dynamic.string(*n).to_string_lossy().into_owned();
        if let Some(l) = stand_in(&n) {
            needed.push(Needed::Ours(l));
            continue;
        }
        if let Some(s) = SYSTEM.iter().find(|s| **s == n) {
            needed.push(Needed::System(s));
            continue;
        }
        if let Some(l) = LOADED.read().unwrap().iter().find(|l| l.name == n || short(&l.path) == n) {
            needed.push(Needed::Ours(l.clone()));
            continue;
        }
        let beside = path.rfind('/').map(|i| path[..i].to_string());
        let near = folders.iter().chain(&beside).map(|f| format!("{f}/{n}")).find(|p| place(p).is_ok());
        let near = near.ok_or_else(|| undo(format!("dlopen failed: library \"{n}\" not found: needed by {path}")))?;
        needed.push(Needed::Ours(load(&near, None, folders, fresh).map_err(undo)?));
    }
    let l = Arc::new(Library { name, path: path.to_string(), base, start: memory as usize, size, headers, dynamic, needed, tls, keep: AtomicBool::new(false), bound: AtomicBool::new(false) });
    LOADED.write().unwrap().push(l.clone());
    add_range(l.start, l.size);
    fresh.push(l.clone());
    Ok(l)
}

/// The file and the place in it, also for `…/base.apk!/lib/arm64-v8a/libx.so`.
fn place(path: &str) -> Result<(File, u64), String> {
    let fail = |e: String| format!("dlopen failed: library \"{path}\" not found: {e}");
    let Some((archive, inside)) = path.split_once("!/") else {
        return File::open(path).map(|f| (f, 0)).map_err(|e| fail(e.to_string()));
    };
    let f = File::open(archive).map_err(|e| fail(e.to_string()))?;
    let size = f.metadata().map_err(|e| fail(e.to_string()))?.len();
    let number = |b: &[u8], at: usize, n: usize| b[at..at + n].iter().rev().fold(0usize, |v, b| v << 8 | *b as usize);
    let mut tail = vec![0; size.min(65557) as usize];
    let from = size - tail.len() as u64;
    f.read_exact_at(&mut tail, from).map_err(|e| fail(e.to_string()))?;
    let end = (0..tail.len().saturating_sub(21)).rev().find(|&i| tail[i..].starts_with(b"PK\x05\x06")).ok_or_else(|| fail("not an archive".into()))?;
    let mut list = vec![0; number(&tail, end + 12, 4)];
    f.read_exact_at(&mut list, number(&tail, end + 16, 4) as u64).map_err(|e| fail(e.to_string()))?;
    let mut at = 0;
    while at + 46 <= list.len() {
        let (name, extra, note) = (number(&list, at + 28, 2), number(&list, at + 30, 2), number(&list, at + 32, 2));
        if &list[at + 46..at + 46 + name] == inside.as_bytes() {
            if number(&list, at + 10, 2) != 0 {
                return Err(fail("it is compressed in the archive".into()));
            }
            let head = number(&list, at + 42, 4) as u64;
            let mut local = [0; 30];
            f.read_exact_at(&mut local, head).map_err(|e| fail(e.to_string()))?;
            return Ok((f, head + 30 + (number(&local, 26, 2) + number(&local, 28, 2)) as u64));
        }
        at += 46 + name + extra + note;
    }
    Err(fail("not in the archive".into()))
}

unsafe fn bind(l: &Arc<Library>, all: &[Needed]) -> Result<(), String> {
    tls::key();
    // A library sees itself and what it needs even if another one with the same name was found first
    let own = group(l);
    let mut wrong = None;
    let mut known: HashMap<usize, Option<Found>> = HashMap::new();
    // ifunc resolvers run only after the code is executable: slot, resolver, addend
    let mut pending: Vec<(*mut usize, usize, usize)> = vec![];
    relocations(&l.dynamic, l.base, |r| {
        let to = (l.base + r.offset as usize) as *mut usize;
        let (kind, index) = (r.info as u32, (r.info >> 32) as usize);
        let mut symbol = || {
            known.entry(index).or_insert_with(|| {
                if index == 0 {
                    return Some(Found::Thread { module: l.tls.unwrap_or(0), offset: 0 }).filter(|_| matches!(kind, 1028..=1031));
                }
                let s = l.dynamic.symbol(index);
                let name = l.dynamic.string(s.name as u64);
                match search(all, name).or_else(|| search(&own, name)) {
                    Some(found) => Some(found),
                    None if s.info >> 4 == STB_WEAK => None,
                    None => Some(Found::At(missing(name, &l.name))),
                }
            }).as_ref().copied()
        };
        let add = r.addend as usize;
        match kind {
            0 => {}
            1027 => *to = l.base.wrapping_add(add), // RELATIVE
            257 | 1025 | 1026 => match symbol() { // ABS64, GLOB_DAT, JUMP_SLOT
                Some(Found::Resolver(f)) => pending.push((to, f, add)),
                Some(Found::At(a)) => *to = a.wrapping_add(add),
                Some(Found::Thread { .. }) | None => *to = 0,
            },
            1032 => pending.push((to, l.base.wrapping_add(add), 0)), // IRELATIVE
            1028 => *to = match symbol() { Some(Found::Thread { module, .. }) => module, _ => 0 }, // DTPMOD
            1029 => *to = match symbol() { Some(Found::Thread { offset, .. }) => offset.wrapping_add(add), _ => 0 }, // DTPREL
            1031 => {
                // TLSDESC
                let (f, x) = match symbol() {
                    Some(Found::Thread { module, offset }) => (tls::descriptor as *const () as usize, Box::into_raw(Box::new(tls::Index { module, offset: offset.wrapping_add(add) })) as usize),
                    _ => (tls::descriptor_of_nothing as *const () as usize, add),
                };
                *to = f;
                *to.add(1) = x;
            }
            other => wrong = Some(format!("dlopen failed: {}: unsupported relocation type {other}", l.path)),
        }
    });
    if let Some(e) = wrong {
        return Err(e);
    }

    let mut pages = vec![0; l.size / PAGE];
    let mut mark = |from: usize, to: usize, protection: c_int| pages[from / PAGE..to.div_ceil(PAGE)].iter_mut().for_each(|p| *p |= protection);
    let of = |h: &Segment| (l.base + h.vaddr as usize - l.start, l.base + (h.vaddr + h.memsz) as usize - l.start);
    let relro = l.headers.iter().find(|h| h.kind == PT_GNU_RELRO).map(of);
    let mut writable = vec![];
    for h in l.headers.iter().filter(|h| h.kind == PT_LOAD) {
        let (from, to) = of(h);
        if h.flags & PF_W == 0 {
            mark(from, to, PROT_READ | if h.flags & PF_X != 0 { PROT_EXEC } else { 0 });
            continue;
        }
        mark(from, to, PROT_READ);
        match relro {
            Some((a, b)) if a <= from && b > from => writable.push((b.min(to), to)),
            _ => writable.push((from, to)),
        }
    }
    for (from, to) in writable {
        if from < to {
            mark(from, to, PROT_WRITE);
        }
    }
    // code in a page that is also written to must not be what writes to it from there: see `stores_outside`
    for h in l.headers.iter().filter(|h| h.kind == PT_LOAD && h.flags & PF_X != 0) {
        let (from, to) = (l.base + h.vaddr as usize, l.base + (h.vaddr + h.filesz) as usize);
        for (i, _) in pages.iter().enumerate().filter(|(_, p)| **p & PROT_WRITE != 0 && **p & PROT_EXEC != 0) {
            let at = l.start + i * PAGE;
            let (from, to) = (from.max(at).next_multiple_of(4), to.min(at + PAGE));
            if from < to {
                libc::stores_outside(std::slice::from_raw_parts_mut(from as *mut u32, (to - from) / 4));
            }
        }
    }
    if !pending.is_empty() {
        // Resolvers are ordinary code of the library. The mapping is still writable, and macOS will not run that.
        for (i, _) in pages.iter().enumerate().filter(|(_, p)| **p & PROT_EXEC != 0) {
            let at = l.start + i * PAGE;
            if mprotect(at as *mut c_void, PAGE, PROT_READ | PROT_EXEC) != 0 {
                return Err(format!("dlopen failed: {}: macOS refused its memory", l.path));
            }
        }
        sys_icache_invalidate(l.start as *mut c_void, l.size);
        let mut resolved = Vec::with_capacity(pending.len());
        for (slot, resolver, add) in pending {
            resolved.push((slot, choose(resolver).wrapping_add(add)));
        }
        if mprotect(l.start as *mut c_void, l.size, PROT_READ | PROT_WRITE) != 0 {
            return Err(format!("dlopen failed: {}: macOS refused its memory", l.path));
        }
        for (slot, value) in resolved {
            *slot = value;
        }
    }
    for (i, p) in pages.iter().enumerate() {
        let at = l.start + i * PAGE;
        let both = p & PROT_WRITE != 0 && p & PROT_EXEC != 0;
        if both {
            SHARED.write().unwrap().insert(at);
        }
        // A page that no segment covers stays as it was mapped. Protection 0 would make it unreadable, and the instruction
        // cache is invalidated over the whole library.
        let protection = if both { PROT_READ | PROT_EXEC } else if *p == 0 { PROT_READ | PROT_WRITE } else { *p };
        if mprotect(at as *mut c_void, PAGE, protection) != 0 {
            return Err(format!("dlopen failed: {}: macOS refused its memory", l.path));
        }
    }
    sys_icache_invalidate(l.start as *mut c_void, l.size);
    l.bound.store(true, Ordering::Release);
    Ok(())
}

unsafe fn construct(l: &Library) {
    let (argc, argv, env) = libc::arguments();
    let run = |f: usize| {
        if f != 0 && f != usize::MAX {
            let f: extern "C" fn(c_int, *const *const c_char, *const *const c_char) = std::mem::transmute(f);
            f(argc, argv, env);
        }
    };
    if l.dynamic.init != 0 {
        run(l.dynamic.init);
    }
    (0..l.dynamic.init_array.1 / 8).for_each(|i| run(*(l.dynamic.init_array.0 as *const usize).add(i)));
    l.keep.store(true, Ordering::Release);
}

/// Loaded libraries stay: Java never closes one, and what they gave to threads and to the system could not be taken back.
pub fn symbol(l: &Arc<Library>, name: &CStr) -> Option<usize> {
    unsafe { search(&group(l), name) }.map(address)
}

/// A symbol of a library or of the app's others that it needs, and not of the system's. For `JNI_OnLoad`: libandroid.so leads to
/// libandroid_runtime.so, whose own would start the runtime a second time.
pub fn guest_symbol(l: &Arc<Library>, name: &CStr) -> Option<usize> {
    group(l).iter().find_map(|n| match n {
        Needed::Ours(l) => own_symbol(l, name),
        Needed::System(_) => None,
    })
}

pub fn own_symbol(l: &Arc<Library>, name: &CStr) -> Option<usize> {
    unsafe { l.dynamic.find(name).map(|s| address(found(l, s))) }
}

/// The next definition after a library's own, for `RTLD_NEXT`.
pub fn next_symbol(l: &Arc<Library>, name: &CStr) -> Option<usize> {
    unsafe { search(&group(l)[1..], name) }.map(address)
}

/// Whether there is such a library to load, a file or one stored in an archive.
pub fn exists(path: &str) -> bool {
    place(path).is_ok()
}

pub fn system_symbol(library: &str, name: &CStr) -> Option<usize> {
    system(library, name)
}

fn address(f: Found) -> usize {
    match f {
        Found::At(a) => a,
        Found::Thread { module, offset } => unsafe { tls::tls_get_addr(&tls::Index { module, offset }) },
        Found::Resolver(f) => unsafe { choose(f) },
    }
}

/// The nearest symbol before an address, for `dladdr` and for reports of crashes.
pub fn nearest(l: &Library, address: usize) -> Option<(&'static CStr, usize)> {
    unsafe {
        (1..l.dynamic.symbols())
            .map(|i| l.dynamic.symbol(i))
            .filter(|s| s.section != 0 && s.info & 15 != STT_TLS)
            .filter(|s| address.wrapping_sub(l.base + s.value as usize) < s.size.max(1) as usize)
            .max_by_key(|s| s.value)
            .map(|s| (l.dynamic.string(s.name as u64), l.base + s.value as usize))
    }
}
