//! Files and directories: the paths of an Android phone, and the flags and structures that differ.
use super::errno::{self, fail, sys};
use super::{events, proc, Table};
use crate::mac::*;
use crate::table;
use std::borrow::Cow;
use std::ffi::{CStr, CString};
use std::sync::{Arc, Mutex, OnceLock, RwLock};

extern "C" {
    #[link_name = "openat"]
    fn mac_openat(dir: c_int, path: *const c_char, flags: c_int, ...) -> c_int;
    #[link_name = "fcntl"]
    fn mac_fcntl(fd: c_int, what: c_int, ...) -> c_int;
    #[link_name = "ioctl"]
    fn mac_ioctl(fd: c_int, what: u64, ...) -> c_int;
    #[link_name = "stat"]
    fn mac_stat(path: *const c_char, to: *mut MacStat) -> c_int;
    #[link_name = "lstat"]
    fn mac_lstat(path: *const c_char, to: *mut MacStat) -> c_int;
    #[link_name = "fstat"]
    fn mac_fstat(fd: c_int, to: *mut MacStat) -> c_int;
    #[link_name = "fstatat"]
    fn mac_fstatat(dir: c_int, path: *const c_char, to: *mut MacStat, flags: c_int) -> c_int;
    #[link_name = "statfs"]
    fn mac_statfs(path: *const c_char, to: *mut u8) -> c_int;
    #[link_name = "fstatfs"]
    fn mac_fstatfs(fd: c_int, to: *mut u8) -> c_int;
    #[link_name = "statvfs"]
    fn mac_statvfs(path: *const c_char, to: *mut MacStatvfs) -> c_int;
    #[link_name = "fstatvfs"]
    fn mac_fstatvfs(fd: c_int, to: *mut MacStatvfs) -> c_int;
    #[link_name = "opendir"]
    fn mac_opendir(path: *const c_char) -> *mut c_void;
    #[link_name = "fdopendir"]
    fn mac_fdopendir(fd: c_int) -> *mut c_void;
    #[link_name = "readdir"]
    fn mac_readdir(dir: *mut c_void) -> *const MacDirent;
    #[link_name = "closedir"]
    fn mac_closedir(dir: *mut c_void) -> c_int;
    #[link_name = "rewinddir"]
    fn mac_rewinddir(dir: *mut c_void);
    #[link_name = "seekdir"]
    fn mac_seekdir(dir: *mut c_void, at: c_long);
    #[link_name = "telldir"]
    fn mac_telldir(dir: *mut c_void) -> c_long;
    #[link_name = "dirfd"]
    fn mac_dirfd(dir: *mut c_void) -> c_int;
    #[link_name = "access"]
    fn mac_access(path: *const c_char, mode: c_int) -> c_int;
    #[link_name = "faccessat"]
    fn mac_faccessat(dir: c_int, path: *const c_char, mode: c_int, flags: c_int) -> c_int;
    #[link_name = "readlinkat"]
    fn mac_readlinkat(dir: c_int, path: *const c_char, to: *mut c_char, n: usize) -> isize;
    fn mkdirat(dir: c_int, path: *const c_char, mode: u32) -> c_int;
    fn mkfifo(path: *const c_char, mode: u32) -> c_int;
    fn mknod(path: *const c_char, mode: u32, device: i32) -> c_int;
    fn rmdir(path: *const c_char) -> c_int;
    fn unlinkat(dir: c_int, path: *const c_char, flags: c_int) -> c_int;
    fn unlink(path: *const c_char) -> c_int;
    fn remove(path: *const c_char) -> c_int;
    fn rename(from: *const c_char, to: *const c_char) -> c_int;
    fn renameat(from_dir: c_int, from: *const c_char, to_dir: c_int, to: *const c_char) -> c_int;
    fn renameatx_np(from_dir: c_int, from: *const c_char, to_dir: c_int, to: *const c_char, flags: u32) -> c_int;
    fn link(from: *const c_char, to: *const c_char) -> c_int;
    fn linkat(from_dir: c_int, from: *const c_char, to_dir: c_int, to: *const c_char, flags: c_int) -> c_int;
    fn symlink(from: *const c_char, to: *const c_char) -> c_int;
    fn symlinkat(from: *const c_char, dir: c_int, to: *const c_char) -> c_int;
    fn chdir(path: *const c_char) -> c_int;
    fn fchdir(fd: c_int) -> c_int;
    fn chmod(path: *const c_char, mode: u32) -> c_int;
    fn fchmod(fd: c_int, mode: u32) -> c_int;
    fn fchmodat(dir: c_int, path: *const c_char, mode: u32, flags: c_int) -> c_int;
    fn chown(path: *const c_char, user: u32, group: u32) -> c_int;
    fn lchown(path: *const c_char, user: u32, group: u32) -> c_int;
    fn fchown(fd: c_int, user: u32, group: u32) -> c_int;
    fn fchownat(dir: c_int, path: *const c_char, user: u32, group: u32, flags: c_int) -> c_int;
    fn truncate(path: *const c_char, length: i64) -> c_int;
    fn ftruncate(fd: c_int, length: i64) -> c_int;
    #[link_name = "getcwd"]
    fn mac_getcwd(to: *mut c_char, n: usize) -> *mut c_char;
    #[link_name = "realpath$DARWIN_EXTSN"]
    fn mac_realpath(path: *const c_char, to: *mut c_char) -> *mut c_char;
    fn utime(path: *const c_char, times: *const c_void) -> c_int;
    fn utimes(path: *const c_char, times: *const c_void) -> c_int;
    fn lutimes(path: *const c_char, times: *const c_void) -> c_int;
    fn futimes(fd: c_int, times: *const c_void) -> c_int;
    fn utimensat(dir: c_int, path: *const c_char, times: *const [i64; 2], flags: c_int) -> c_int;
    fn futimens(fd: c_int, times: *const [i64; 2]) -> c_int;
    #[link_name = "lseek"]
    fn mac_lseek(fd: c_int, at: i64, from: c_int) -> i64;
    #[link_name = "pread"]
    fn mac_pread(fd: c_int, to: *mut c_void, n: usize, at: i64) -> isize;
    #[link_name = "pwrite"]
    fn mac_pwrite(fd: c_int, from: *const c_void, n: usize, at: i64) -> isize;
    fn preadv(fd: c_int, parts: *const c_void, n: c_int, at: i64) -> isize;
    fn pwritev(fd: c_int, parts: *const c_void, n: c_int, at: i64) -> isize;
    fn readv(fd: c_int, parts: *const c_void, n: c_int) -> isize;
    fn writev(fd: c_int, parts: *const c_void, n: c_int) -> isize;
    fn fsync(fd: c_int) -> c_int;
    fn sync();
    fn dup(fd: c_int) -> c_int;
    fn dup2(from: c_int, to: c_int) -> c_int;
    fn pipe(fds: *mut c_int) -> c_int;
    fn isatty(fd: c_int) -> c_int;
    fn flock(fd: c_int, how: c_int) -> c_int;
    fn lockf(fd: c_int, what: c_int, length: i64) -> c_int;
    fn mkstemps(template: *mut c_char, suffix: c_int) -> c_int;
    fn mkostemps(template: *mut c_char, suffix: c_int, flags: c_int) -> c_int;
    fn mkdtemp(template: *mut c_char) -> *mut c_char;
    fn mktemp(template: *mut c_char) -> *mut c_char;
    fn fpathconf(fd: c_int, what: c_int) -> c_long;
}

/// What an Android path is on this Mac: prefix and folder, the longest prefix first.
static ROOTS: RwLock<Vec<(String, String)>> = RwLock::new(Vec::new());

/// Where the phone's `/system`, `/data`, `/sdcard` and the like are.
pub fn set_roots(roots: &[(&str, &str)]) {
    // the Mac's folders as they are really called, so that what macOS answers can be turned back
    let real = |m: &str| std::fs::canonicalize(m).map_or_else(|_| m.to_string(), |p| p.to_string_lossy().into_owned());
    let mut all: Vec<_> = roots.iter().map(|(a, m)| (a.trim_end_matches('/').to_string(), real(m).trim_end_matches('/').to_string())).collect();
    all.sort_by_key(|r| std::cmp::Reverse(r.0.len()));
    *ROOTS.write().unwrap() = all;
}

fn moved(path: &[u8], from: &str, to: &str) -> Option<CString> {
    let rest = path.strip_prefix(from.as_bytes())?;
    (rest.is_empty() || rest[0] == b'/').then(|| CString::new([to.as_bytes(), rest].concat()).unwrap())
}

/// The path on the Mac for a path of the guest.
pub unsafe fn path<'a>(p: *const c_char) -> Cow<'a, CStr> {
    static NONE: &CStr = c"";
    if p.is_null() {
        return Cow::Borrowed(NONE);
    }
    let p = CStr::from_ptr(p);
    let b = p.to_bytes();
    if b.first() != Some(&b'/') {
        return Cow::Borrowed(p);
    }
    if let Some(rest) = b.strip_prefix(b"/proc/self/fd/") {
        return Cow::Owned(CString::new([b"/dev/fd/", rest].concat()).unwrap());
    }
    ROOTS.read().unwrap().iter().find_map(|(a, m)| moved(b, a, m)).map_or(Cow::Borrowed(p), Cow::Owned)
}

/// The guest's path for one of the Mac's.
unsafe fn guest_path(p: *const c_char) -> Option<CString> {
    let b = CStr::from_ptr(p).to_bytes();
    ROOTS.read().unwrap().iter().find_map(|(a, m)| moved(b, m, a))
}

/// Linux's directory descriptor of "here".
fn at(dir: c_int) -> c_int {
    if dir == -100 {
        -2
    } else {
        dir
    }
}

/// Linux's flags of `open` and macOS's
const OPEN: &[(c_int, c_int)] = &[
    (0o100, 0x200), (0o200, 0x800), (0o400, 0x20000), (0o1000, 0x400), (0o2000, 0x8), (0o4000, 0x4), (0o10000, 0x400000), (0o20000, 0x40),
    (0o40000, 0x100000), (0o100000, 0x100), (0o4000000, 0x80), (0o2000000, 0x1000000),
];

pub fn open_flags(linux: c_int) -> c_int {
    OPEN.iter().filter(|f| linux & f.0 != 0).fold(linux & 3, |m, f| m | f.1)
}

pub fn linux_open_flags(mac: c_int) -> c_int {
    OPEN.iter().filter(|f| mac & f.1 != 0).fold(mac & 3, |l, f| l | f.0)
}

pub unsafe extern "C" fn openat(dir: c_int, p: *const c_char, flags: c_int, mode: c_uint) -> c_int {
    if let Some(fd) = proc::open(p) {
        return fd;
    }
    sys(mac_openat(at(dir), path(p).as_ptr(), open_flags(flags), mode))
}

pub unsafe extern "C" fn open(p: *const c_char, flags: c_int, mode: c_uint) -> c_int {
    openat(-100, p, flags, mode)
}

unsafe extern "C" fn creat(p: *const c_char, mode: c_uint) -> c_int {
    open(p, 0o1101, mode)
}

// ---- what is known about a file

#[repr(C)]
#[derive(Default)]
pub struct MacStat {
    dev: i32,
    mode: u16,
    links: u16,
    inode: u64,
    user: u32,
    group: u32,
    device: i32,
    accessed: [i64; 2],
    modified: [i64; 2],
    changed: [i64; 2],
    born: [i64; 2],
    size: i64,
    blocks: i64,
    block: i32,
    flags: u32,
    generation: u32,
    spare: i32,
    more: [i64; 2],
}

/// Linux's `struct stat` on arm64.
#[repr(C)]
pub struct Stat {
    dev: u64,
    inode: u64,
    mode: u32,
    links: u32,
    user: u32,
    group: u32,
    device: u64,
    pad: u64,
    size: i64,
    block: i32,
    pad2: i32,
    blocks: i64,
    accessed: [i64; 2],
    modified: [i64; 2],
    changed: [i64; 2],
    unused: [u32; 2],
}

fn real_user() -> u32 {
    extern "C" {
        fn getuid() -> u32;
    }
    unsafe { getuid() }
}

fn giver(user: u32) -> u32 {
    if user == unsafe { super::getuid() } { real_user() } else { user }
}

/// The app's own group is none of the Mac's: the file keeps its group
fn taker(group: u32) -> u32 {
    if group == unsafe { super::getgid() } || group >= 50000 { u32::MAX } else { group }
}

/// What belongs to the Mac's user belongs to the app
fn owner(user: u32) -> u32 {
    if user == real_user() { unsafe { super::getuid() } } else { user }
}

unsafe fn give(result: c_int, m: &MacStat, to: *mut Stat) -> c_int {
    if result == 0 {
        to.write(Stat {
            dev: m.dev as u32 as u64, inode: m.inode, mode: m.mode as u32, links: m.links as u32, user: owner(m.user), group: if m.user == real_user() { super::getgid() } else { m.group },
            device: m.device as u32 as u64, pad: 0, size: m.size, block: m.block, pad2: 0, blocks: m.blocks, accessed: m.accessed,
            modified: m.modified, changed: m.changed, unused: [0; 2],
        });
    }
    sys(result)
}

pub unsafe extern "C" fn stat(p: *const c_char, to: *mut Stat) -> c_int {
    fstatat(-100, p, to, 0)
}

unsafe extern "C" fn lstat(p: *const c_char, to: *mut Stat) -> c_int {
    fstatat(-100, p, to, 0x100)
}

pub unsafe extern "C" fn fstat(fd: c_int, to: *mut Stat) -> c_int {
    let mut m = MacStat::default();
    let r = mac_fstat(fd, &mut m);
    let r = give(r, &m, to);
    if r == 0 {
        if let Some(held) = memfd_of(fd) {
            let held = held.lock().unwrap();
            if let Some(size) = held.size {
                (*to).size = size;
            }
        }
    }
    r
}

unsafe extern "C" fn fstatat(dir: c_int, p: *const c_char, to: *mut Stat, flags: c_int) -> c_int {
    if flags & 0x1000 != 0 && *p == 0 {
        return fstat(dir, to); // AT_EMPTY_PATH
    }
    let mut m = MacStat::default();
    if let Some(fd) = proc::open(p) {
        let r = mac_fstat(fd, &mut m);
        super::events::close(fd);
        return give(r, &m, to);
    }
    let link = flags & 0x100 != 0;
    let p = path(p);
    let r = match dir {
        -100 if link => mac_lstat(p.as_ptr(), &mut m),
        -100 => mac_stat(p.as_ptr(), &mut m),
        _ => mac_fstatat(dir, p.as_ptr(), &mut m, if link { 0x20 } else { 0 }),
    };
    give(r, &m, to)
}

/// Linux's `struct statfs`, the same as `statfs64`.
#[repr(C)]
struct Statfs {
    kind: i64,
    block: i64,
    blocks: u64,
    free: u64,
    available: u64,
    files: u64,
    files_free: u64,
    id: [i32; 2],
    name: i64,
    fragment: i64,
    flags: i64,
    spare: [i64; 4],
}

/// macOS's begins: u32 bsize, i32 iosize, u64 blocks, bfree, bavail, files, ffree, fsid, u32 owner, type, flags.
unsafe fn give_fs(result: c_int, m: &[u64; 271], to: *mut Statfs) -> c_int {
    if result == 0 {
        let block = m[0] as u32 as i64;
        let flags = (m[8] & 1) as i64; // read only
        to.write(Statfs {
            kind: 0xf2f5_2010, block, blocks: m[1], free: m[2], available: m[3], files: m[4], files_free: m[5],
            id: [m[6] as i32, (m[6] >> 32) as i32], name: 255, fragment: block, flags, spare: [0; 4],
        });
    }
    sys(result)
}

unsafe extern "C" fn statfs(p: *const c_char, to: *mut Statfs) -> c_int {
    let mut m = [0u64; 271];
    let r = mac_statfs(path(p).as_ptr(), m.as_mut_ptr().cast());
    give_fs(r, &m, to)
}

unsafe extern "C" fn fstatfs(fd: c_int, to: *mut Statfs) -> c_int {
    let mut m = [0u64; 271];
    let r = mac_fstatfs(fd, m.as_mut_ptr().cast());
    give_fs(r, &m, to)
}

#[repr(C)]
#[derive(Default)]
struct MacStatvfs {
    block: u64,
    fragment: u64,
    blocks: u32,
    free: u32,
    available: u32,
    files: u32,
    files_free: u32,
    files_available: u32,
    id: u64,
    flags: u64,
    name: u64,
}

#[repr(C)]
struct Statvfs {
    words: [u64; 11],
    reserved: [u32; 6],
}

unsafe fn give_vfs(result: c_int, m: &MacStatvfs, to: *mut Statvfs) -> c_int {
    if result == 0 {
        let words = [m.block, m.fragment, m.blocks as u64, m.free as u64, m.available as u64, m.files as u64, m.files_free as u64,
            m.files_available as u64, m.id, m.flags & 3, m.name];
        to.write(Statvfs { words, reserved: [0; 6] });
    }
    sys(result)
}

unsafe extern "C" fn statvfs(p: *const c_char, to: *mut Statvfs) -> c_int {
    let mut m = MacStatvfs::default();
    let r = mac_statvfs(path(p).as_ptr(), &mut m);
    give_vfs(r, &m, to)
}

unsafe extern "C" fn fstatvfs(fd: c_int, to: *mut Statvfs) -> c_int {
    let mut m = MacStatvfs::default();
    let r = mac_fstatvfs(fd, &mut m);
    give_vfs(r, &m, to)
}

// ---- directories

#[repr(C)]
struct MacDirent {
    inode: u64,
    seek: u64,
    length: u16,
    name_length: u16,
    kind: u8,
    name: [u8; 1024],
}

#[repr(C)]
#[derive(Clone, Copy)]
pub struct Dirent {
    inode: u64,
    offset: i64,
    length: u16,
    kind: u8,
    name: [u8; 256],
}

enum Source {
    Mac(*mut c_void),
    /// A folder of `/proc`: names and kinds
    Made(Vec<(String, u8)>, usize),
}

/// The guest's `DIR`.
pub struct Dir {
    from: Source,
    entry: Dirent,
}

fn made(from: Source) -> *mut Dir {
    Box::into_raw(Box::new(Dir { from, entry: Dirent { inode: 0, offset: 0, length: 0, kind: 0, name: [0; 256] } }))
}

unsafe extern "C" fn opendir(p: *const c_char) -> *mut Dir {
    if let Some(list) = proc::list(p) {
        return made(Source::Made(list, 0));
    }
    let d = sys(mac_opendir(path(p).as_ptr()));
    if d.is_null() {
        std::ptr::null_mut()
    } else {
        made(Source::Mac(d))
    }
}

unsafe extern "C" fn fdopendir(fd: c_int) -> *mut Dir {
    let d = sys(mac_fdopendir(fd));
    if d.is_null() {
        std::ptr::null_mut()
    } else {
        made(Source::Mac(d))
    }
}

/// The next entry into `to`, or false at the end.
unsafe fn next(d: &mut Dir, to: *mut Dirent) -> bool {
    let (inode, offset, kind, name) = match &mut d.from {
        Source::Mac(m) => {
            let e = mac_readdir(*m);
            if e.is_null() {
                return false;
            }
            let e = &*e;
            (e.inode, mac_telldir(*m), e.kind, &e.name[..(e.name_length as usize).min(255)])
        }
        Source::Made(list, at) => {
            let Some((name, kind)) = list.get(*at) else { return false };
            *at += 1;
            (*at as u64, *at as c_long, *kind, name.as_bytes())
        }
    };
    let out = &mut *to;
    *out = Dirent { inode, offset, length: ((19 + name.len() + 1).next_multiple_of(8)) as u16, kind, name: [0; 256] };
    out.name[..name.len()].copy_from_slice(name);
    true
}

pub unsafe extern "C" fn readdir(d: *mut Dir) -> *const Dirent {
    let d = &mut *d;
    let entry = &mut d.entry as *mut Dirent;
    let before = errno::get();
    errno::set(0);
    let more = next(d, entry);
    errno::set(if errno::get() == 0 { before } else { errno::to_linux(errno::get()) });
    if more {
        entry
    } else {
        std::ptr::null()
    }
}

unsafe extern "C" fn readdir_r(d: *mut Dir, entry: *mut Dirent, result: *mut *mut Dirent) -> c_int {
    *result = if next(&mut *d, entry) { entry } else { std::ptr::null_mut() };
    0
}

unsafe extern "C" fn closedir(d: *mut Dir) -> c_int {
    if d.is_null() {
        return fail(errno::EINVAL);
    }
    match Box::from_raw(d).from {
        Source::Mac(m) => sys(mac_closedir(m)),
        Source::Made(..) => 0,
    }
}

unsafe extern "C" fn rewinddir(d: *mut Dir) {
    match &mut (*d).from {
        Source::Mac(m) => mac_rewinddir(*m),
        Source::Made(_, at) => *at = 0,
    }
}

unsafe extern "C" fn seekdir(d: *mut Dir, to: c_long) {
    match &mut (*d).from {
        Source::Mac(m) => mac_seekdir(*m, to),
        Source::Made(_, at) => *at = to as usize,
    }
}

unsafe extern "C" fn telldir(d: *mut Dir) -> c_long {
    match &(*d).from {
        Source::Mac(m) => mac_telldir(*m),
        Source::Made(_, at) => *at as c_long,
    }
}

unsafe extern "C" fn dirfd(d: *mut Dir) -> c_int {
    match &(*d).from {
        Source::Mac(m) => mac_dirfd(*m),
        Source::Made(..) => fail(errno::EINVAL),
    }
}

type Filter = Option<unsafe extern "C" fn(*const Dirent) -> c_int>;
type Order = Option<unsafe extern "C" fn(*const *const Dirent, *const *const Dirent) -> c_int>;

unsafe fn scan(d: *mut Dir, names: *mut *mut *mut Dirent, filter: Filter, order: Order) -> c_int {
    if d.is_null() {
        return -1;
    }
    let mut all: Vec<*mut Dirent> = vec![];
    loop {
        let e = readdir(d);
        if e.is_null() {
            break;
        }
        if filter.is_none_or(|f| f(e) != 0) {
            let copy = malloc(size_of::<Dirent>()) as *mut Dirent;
            copy.write(*e);
            all.push(copy);
        }
    }
    closedir(d);
    if let Some(order) = order {
        extern "C" {
            fn qsort(at: *mut c_void, n: usize, size: usize, order: *const c_void);
        }
        qsort(all.as_mut_ptr().cast(), all.len(), 8, order as *const c_void);
    }
    let list = malloc(all.len().max(1) * 8) as *mut *mut Dirent;
    std::ptr::copy_nonoverlapping(all.as_ptr(), list, all.len());
    *names = list;
    all.len() as c_int
}

unsafe extern "C" fn scandir(p: *const c_char, names: *mut *mut *mut Dirent, filter: Filter, order: Order) -> c_int {
    scan(opendir(p), names, filter, order)
}

unsafe extern "C" fn scandirat(dir: c_int, p: *const c_char, names: *mut *mut *mut Dirent, filter: Filter, order: Order) -> c_int {
    let fd = openat(dir, p, 0o40000, 0);
    let d = if fd < 0 { std::ptr::null_mut() } else { fdopendir(fd) };
    scan(d, names, filter, order)
}

unsafe extern "C" fn alphasort(a: *const *const Dirent, b: *const *const Dirent) -> c_int {
    extern "C" {
        fn strcoll(a: *const u8, b: *const u8) -> c_int;
    }
    strcoll((**a).name.as_ptr(), (**b).name.as_ptr())
}

// ---- walking a tree (`ftw.h`)

type Visit = unsafe extern "C" fn(*const c_char, *const Stat, c_int, *mut [c_int; 2]) -> c_int;

/// One entry and, for a folder, what is below it. `old` is `ftw`'s form, which passes no position.
unsafe fn walk(p: &CStr, f: Visit, flags: c_int, level: c_int, old: bool) -> c_int {
    const PHYS: c_int = 1;
    const DEPTH: c_int = 8;
    let mut about: Stat = std::mem::zeroed();
    let slash = p.to_bytes().iter().rposition(|&c| c == b'/').map_or(0, |i| i + 1);
    let mut place = [slash as c_int, level];
    let got = fstatat(-100, p.as_ptr(), &mut about, if flags & PHYS != 0 { 0x100 } else { 0 });
    let is = about.mode & 0o170000;
    // FTW_F 0, FTW_D 1, FTW_DNR 2, FTW_DP 3, FTW_NS 4, FTW_SL 5
    let mut kind = match got {
        0 if is == 0o040000 => 1,
        0 if is == 0o120000 => 5,
        0 => 0,
        _ => 4,
    };
    let mut names = vec![];
    if kind == 1 {
        let d = opendir(p.as_ptr());
        if d.is_null() {
            kind = 2;
        } else {
            loop {
                let e = readdir(d);
                if e.is_null() {
                    break;
                }
                let name = CStr::from_ptr((*e).name.as_ptr().cast()).to_bytes();
                if name != b"." && name != b".." {
                    names.push(name.to_vec());
                }
            }
            closedir(d);
        }
    }
    if !(kind == 1 && flags & DEPTH != 0) {
        let r = f(p.as_ptr(), &about, kind, if old { std::ptr::null_mut() } else { &mut place });
        if r != 0 {
            return r;
        }
    }
    for name in names {
        let below = CString::new([p.to_bytes(), b"/", &name].concat()).unwrap();
        let r = walk(&below, f, flags, level + 1, old);
        if r != 0 {
            return r;
        }
    }
    if kind == 1 && flags & DEPTH != 0 {
        return f(p.as_ptr(), &about, 3, &mut place);
    }
    0
}

unsafe extern "C" fn nftw(p: *const c_char, f: Visit, _open: c_int, flags: c_int) -> c_int {
    walk(CStr::from_ptr(p), f, flags, 0, false)
}

unsafe extern "C" fn ftw(p: *const c_char, f: Visit, _open: c_int) -> c_int {
    walk(CStr::from_ptr(p), f, 0, 0, true)
}

// ---- names

macro_rules! on_paths {
    ($($name:ident($($a:ident: $t:ty),*) = $done:expr;)*) => {$(
        unsafe extern "C" fn $name($($a: $t),*) -> c_int {
            sys($done)
        }
    )*};
}

on_paths! {
    do_mkdir(p: *const c_char, mode: u32) = mkdirat(-2, path(p).as_ptr(), mode);
    do_mkdirat(dir: c_int, p: *const c_char, mode: u32) = mkdirat(at(dir), path(p).as_ptr(), mode);
    do_mkfifo(p: *const c_char, mode: u32) = mkfifo(path(p).as_ptr(), mode);
    do_mknod(p: *const c_char, mode: u32, device: u64) = mknod(path(p).as_ptr(), mode, device as i32);
    do_mkfifoat(dir: c_int, p: *const c_char, mode: u32) = if at(dir) == -2 { mkfifo(path(p).as_ptr(), mode) } else { fail(errno::ENOSYS) };
    do_rmdir(p: *const c_char) = rmdir(path(p).as_ptr());
    do_unlink(p: *const c_char) = unlink(path(p).as_ptr());
    do_unlinkat(dir: c_int, p: *const c_char, flags: c_int) = unlinkat(at(dir), path(p).as_ptr(), if flags & 0x200 != 0 { 0x80 } else { 0 });
    do_remove(p: *const c_char) = remove(path(p).as_ptr());
    do_rename(a: *const c_char, b: *const c_char) = rename(path(a).as_ptr(), path(b).as_ptr());
    do_renameat(da: c_int, a: *const c_char, db: c_int, b: *const c_char) = renameat(at(da), path(a).as_ptr(), at(db), path(b).as_ptr());
    // RENAME_NOREPLACE and RENAME_EXCHANGE are macOS's RENAME_EXCL and RENAME_SWAP
    do_renameat2(da: c_int, a: *const c_char, db: c_int, b: *const c_char, flags: u32) =
        renameatx_np(at(da), path(a).as_ptr(), at(db), path(b).as_ptr(), (flags & 1) << 2 | flags & 2);
    do_link(a: *const c_char, b: *const c_char) = link(path(a).as_ptr(), path(b).as_ptr());
    do_linkat(da: c_int, a: *const c_char, db: c_int, b: *const c_char, flags: c_int) =
        linkat(at(da), path(a).as_ptr(), at(db), path(b).as_ptr(), if flags & 0x400 != 0 { 0x40 } else { 0 });
    do_symlink(a: *const c_char, b: *const c_char) = symlink(path(a).as_ptr(), path(b).as_ptr());
    do_symlinkat(a: *const c_char, dir: c_int, b: *const c_char) = symlinkat(path(a).as_ptr(), at(dir), path(b).as_ptr());
    do_chdir(p: *const c_char) = chdir(path(p).as_ptr());
    do_fchdir(fd: c_int) = fchdir(fd);
    do_chmod(p: *const c_char, mode: u32) = chmod(path(p).as_ptr(), mode);
    do_fchmod(fd: c_int, mode: u32) = fchmod(fd, mode);
    do_fchmodat(dir: c_int, p: *const c_char, mode: u32, flags: c_int) = fchmodat(at(dir), path(p).as_ptr(), mode, if flags & 0x100 != 0 { 0x20 } else { 0 });
    do_chown(p: *const c_char, u: u32, g: u32) = chown(path(p).as_ptr(), giver(u), taker(g));
    do_lchown(p: *const c_char, u: u32, g: u32) = lchown(path(p).as_ptr(), giver(u), taker(g));
    do_fchown(fd: c_int, u: u32, g: u32) = fchown(fd, giver(u), taker(g));
    do_fchownat(dir: c_int, p: *const c_char, u: u32, g: u32, flags: c_int) = fchownat(at(dir), path(p).as_ptr(), giver(u), taker(g), if flags & 0x100 != 0 { 0x20 } else { 0 });
    do_truncate(p: *const c_char, length: i64) = truncate(path(p).as_ptr(), length);
    do_ftruncate(fd: c_int, length: i64) = {
        match memfd_resize(fd, length) {
            Err(e) => fail(e),
            Ok(()) => {
                let r = ftruncate(fd, length);
                if r == 0 {
                    memfd_sized(fd, length);
                }
                r
            }
        }
    };
    do_fsync(fd: c_int) = fsync(fd);
    do_utime(p: *const c_char, times: *const c_void) = utime(path(p).as_ptr(), times);
    do_utimes(p: *const c_char, times: *const c_void) = utimes(path(p).as_ptr(), times);
    do_lutimes(p: *const c_char, times: *const c_void) = lutimes(path(p).as_ptr(), times);
    do_futimes(fd: c_int, times: *const c_void) = futimes(fd, times);
    do_utimensat(dir: c_int, p: *const c_char, times: *const [i64; 2], flags: c_int) = {
        let t = mac_times(times);
        let t = t.as_ref().map_or(std::ptr::null(), |t| t.as_ptr());
        if p.is_null() { futimens(dir, t) } else { utimensat(at(dir), path(p).as_ptr(), t, if flags & 0x100 != 0 { 0x20 } else { 0 }) }
    };
    do_futimens(fd: c_int, times: *const [i64; 2]) = futimens(fd, mac_times(times).as_ref().map_or(std::ptr::null(), |t| t.as_ptr()));
    do_futimesat(dir: c_int, p: *const c_char, times: *const c_void) = if at(dir) == -2 { utimes(path(p).as_ptr(), times) } else { fail(errno::ENOSYS) };
    do_dup(fd: c_int) = {
        let to = dup(fd);
        if to >= 0 {
            super::sockets::fd_copied(fd, to);
            fd_copied(fd, to);
        }
        to
    };
    do_dup2(from: c_int, to: c_int) = {
        let got = dup2(from, to);
        if got >= 0 {
            super::sockets::fd_copied(from, got);
            fd_copied(from, got);
        }
        got
    };
    do_dup3(from: c_int, to: c_int, flags: c_int) = {
        let got = capdroid_linux::sockets::dup3(from, to, flags);
        if got >= 0 {
            super::sockets::fd_copied(from, got);
            fd_copied(from, got);
        }
        got
    };
    do_pipe(fds: *mut c_int) = pipe(fds);
    do_pipe2(fds: *mut c_int, flags: c_int) = capdroid_linux::sockets::pipe2(fds, flags);
    do_flock(fd: c_int, how: c_int) = flock(fd, how);
    do_lockf(fd: c_int, what: c_int, length: i64) = lockf(fd, what, length);
    do_memfd_create(name: *const c_char, flags: c_uint) = memfd(name, flags);
}

/// `UTIME_NOW` and `UTIME_OMIT` have other numbers.
unsafe fn mac_times(times: *const [i64; 2]) -> Option<[[i64; 2]; 2]> {
    (!times.is_null()).then(|| {
        [*times, *times.add(1)].map(|[s, n]| match n {
            0x3fff_ffff => [s, -1],
            0x3fff_fffe => [s, -2],
            _ => [s, n],
        })
    })
}

pub unsafe extern "C" fn readlinkat(dir: c_int, p: *const c_char, to: *mut c_char, n: usize) -> isize {
    if let Some(target) = proc::link(p) {
        let got = target.len().min(n);
        std::ptr::copy_nonoverlapping(target.as_ptr(), to as *mut u8, got);
        return got as isize;
    }
    sys(mac_readlinkat(at(dir), path(p).as_ptr(), to, n))
}

pub unsafe extern "C" fn readlink(p: *const c_char, to: *mut c_char, n: usize) -> isize {
    readlinkat(-100, p, to, n)
}

unsafe extern "C" fn access(p: *const c_char, mode: c_int) -> c_int {
    if proc::has(p) {
        return if mode & 2 != 0 { fail(errno::EACCES) } else { 0 };
    }
    sys(mac_access(path(p).as_ptr(), mode))
}

unsafe extern "C" fn faccessat(dir: c_int, p: *const c_char, mode: c_int, flags: c_int) -> c_int {
    if proc::has(p) {
        return access(p, mode);
    }
    let flags = if flags & 0x200 != 0 { 0x10 } else { 0 } | if flags & 0x100 != 0 { 0x20 } else { 0 };
    sys(mac_faccessat(at(dir), path(p).as_ptr(), mode, flags))
}

pub unsafe extern "C" fn getcwd(to: *mut c_char, n: usize) -> *mut c_char {
    let mut whole = [0 as c_char; 1024];
    if mac_getcwd(whole.as_mut_ptr(), 1024).is_null() {
        return sys(std::ptr::null_mut());
    }
    let ours = guest_path(whole.as_ptr());
    let text = ours.as_deref().unwrap_or_else(|| CStr::from_ptr(whole.as_ptr())).to_bytes_with_nul();
    let room = if to.is_null() && n == 0 { text.len() } else { n };
    if room < text.len() {
        return fail_null(if n == 0 { errno::EINVAL } else { errno::ERANGE });
    }
    let to = if to.is_null() { malloc(room) as *mut c_char } else { to };
    std::ptr::copy_nonoverlapping(text.as_ptr(), to as *mut u8, text.len());
    to
}

fn fail_null<T>(e: c_int) -> *mut T {
    errno::set(e);
    std::ptr::null_mut()
}

unsafe extern "C" fn get_current_dir_name() -> *mut c_char {
    getcwd(std::ptr::null_mut(), 0)
}

unsafe extern "C" fn realpath(p: *const c_char, to: *mut c_char) -> *mut c_char {
    if p.is_null() {
        return fail_null(errno::EINVAL);
    }
    let mut whole = [0 as c_char; 1024];
    if mac_realpath(path(p).as_ptr(), whole.as_mut_ptr()).is_null() {
        return sys(std::ptr::null_mut());
    }
    let ours = guest_path(whole.as_ptr());
    let text = ours.as_deref().unwrap_or_else(|| CStr::from_ptr(whole.as_ptr())).to_bytes_with_nul();
    let to = if to.is_null() { malloc(text.len()) as *mut c_char } else { to };
    std::ptr::copy_nonoverlapping(text.as_ptr(), to as *mut u8, text.len());
    to
}

/// Fills in a template for a temporary name, which the guest wrote with its own paths.
unsafe fn temporary<T: errno::Returned>(template: *mut c_char, suffix: usize, make: impl FnOnce(*mut c_char) -> T) -> T {
    let length = CStr::from_ptr(template).to_bytes().len();
    let mut real = path(template).into_owned().into_bytes_with_nul();
    let result = sys(make(real.as_mut_ptr().cast()));
    if !result.failed() && length >= suffix + 6 {
        // only the six letters that were `XXXXXX` are new
        let end = real.len() - 1 - suffix;
        std::ptr::copy_nonoverlapping(real.as_ptr().add(end - 6), (template as *mut u8).add(length - suffix - 6), 6);
    }
    result
}

unsafe extern "C" fn do_mkstemps(template: *mut c_char, suffix: c_int) -> c_int {
    temporary(template, suffix as usize, |t| mkstemps(t, suffix))
}
unsafe extern "C" fn do_mkstemp(template: *mut c_char) -> c_int {
    do_mkstemps(template, 0)
}
unsafe extern "C" fn do_mkostemps(template: *mut c_char, suffix: c_int, flags: c_int) -> c_int {
    temporary(template, suffix as usize, |t| mkostemps(t, suffix, open_flags(flags) & !3))
}
unsafe extern "C" fn do_mkostemp(template: *mut c_char, flags: c_int) -> c_int {
    do_mkostemps(template, 0, flags)
}
unsafe extern "C" fn do_mkdtemp(template: *mut c_char) -> *mut c_char {
    if temporary(template, 0, |t| mkdtemp(t)).is_null() {
        std::ptr::null_mut()
    } else {
        template
    }
}
unsafe extern "C" fn do_mktemp(template: *mut c_char) -> *mut c_char {
    temporary(template, 0, |t| mktemp(t));
    template
}

// ---- descriptors

/// A memory file. Seals belong to the file, so every descriptor of it shares them.
pub struct Memfd {
    seals: c_int,
    /// The size that was asked for. macOS rounds a memory file up to its page.
    size: Option<i64>,
}

fn memfds() -> &'static Mutex<std::collections::HashMap<c_int, Arc<Mutex<Memfd>>>> {
    static ALL: OnceLock<Mutex<std::collections::HashMap<c_int, Arc<Mutex<Memfd>>>>> = OnceLock::new();
    ALL.get_or_init(|| Mutex::new(std::collections::HashMap::new()))
}

unsafe fn memfd(name: *const c_char, flags: c_uint) -> c_int {
    // Linux refuses flags it does not know. Chromium probes memfd_create with every bit set and expects EINVAL.
    if flags & !(1 | 2 | 4 | 8 | 0x10) != 0 {
        return fail(errno::EINVAL);
    }
    let fd = capdroid_linux::files::memfd_create(name, flags);
    if fd >= 0 {
        // Without MFD_ALLOW_SEALING the file is sealed against further seals from the start.
        let seals = if flags & 2 != 0 { 0 } else { 1 };
        memfds().lock().unwrap().insert(fd, Arc::new(Mutex::new(Memfd { seals, size: None })));
    }
    fd
}

fn memfd_of(fd: c_int) -> Option<Arc<Mutex<Memfd>>> {
    memfds().lock().unwrap().get(&fd).cloned()
}

/// The memory file behind a descriptor, so a socket can hand the same file to another descriptor.
pub fn memfd_share(fd: c_int) -> Option<Arc<Mutex<Memfd>>> {
    memfd_of(fd)
}

/// A descriptor that arrived over a socket names the memory file that was sent.
pub fn memfd_adopt(fd: c_int, held: Arc<Mutex<Memfd>>) {
    memfds().lock().unwrap().insert(fd, held);
}

/// A descriptor was copied onto another. The one that was there is closed first.
pub fn fd_copied(from: c_int, to: c_int) {
    if from == to || to < 0 {
        return;
    }
    let mut all = memfds().lock().unwrap();
    match all.get(&from).cloned() {
        Some(m) => {
            all.insert(to, m);
        }
        None => {
            all.remove(&to);
        }
    }
}

pub fn fd_closed(fd: c_int) {
    memfds().lock().unwrap().remove(&fd);
}

fn memfd_seals(fd: c_int) -> c_int {
    match memfd_of(fd) {
        Some(m) => m.lock().unwrap().seals,
        None => fail(errno::EINVAL),
    }
}

fn memfd_add_seals(fd: c_int, add: c_int) -> c_int {
    const KNOWN: c_int = 0x1 | 0x2 | 0x4 | 0x8 | 0x10 | 0x20;
    let Some(m) = memfd_of(fd) else { return fail(errno::EINVAL) };
    if add & !KNOWN != 0 {
        return fail(errno::EINVAL);
    }
    let mut m = m.lock().unwrap();
    if m.seals & 1 != 0 {
        return fail(errno::EPERM);
    }
    m.seals |= add;
    0
}

/// A write, or a new mapping that can be written, is refused once the file is sealed against writing.
pub fn memfd_write_sealed(fd: c_int) -> bool {
    memfd_of(fd).is_some_and(|m| m.lock().unwrap().seals & (0x8 | 0x10) != 0)
}

fn memfd_sized(fd: c_int, length: i64) {
    if let Some(m) = memfd_of(fd) {
        m.lock().unwrap().size = Some(length);
    }
}

fn memfd_resize(fd: c_int, length: i64) -> Result<(), c_int> {
    let Some(m) = memfd_of(fd) else { return Ok(()) };
    let held = m.lock().unwrap();
    let now = held.size.unwrap_or(0);
    let seals = held.seals;
    drop(held);
    if length > now && seals & 0x4 != 0 || length < now && seals & 0x2 != 0 {
        return Err(errno::EPERM);
    }
    Ok(())
}

/// Linux's `struct flock`.
#[repr(C)]
struct Lock {
    kind: i16,
    from: i16,
    start: i64,
    length: i64,
    process: i32,
}

#[repr(C)]
struct MacLock {
    start: i64,
    length: i64,
    process: i32,
    kind: i16,
    from: i16,
}

pub unsafe extern "C" fn fcntl(fd: c_int, what: c_int, argument: usize) -> c_int {
    if let Some(r) = events::control(fd, what, argument) {
        return r;
    }
    // F_GETLK, F_SETLK, F_SETLKW; the locks of an open file (36 to 38) are taken as the process's
    let lock = |mac: c_int| {
        let to = argument as *mut Lock;
        let kinds = [1i16, 3, 2]; // macOS's numbers for Linux's read, write, unlock
        let l = &mut *to;
        let mut m = MacLock { start: l.start, length: l.length, process: l.process, kind: kinds[(l.kind as usize).min(2)], from: l.from };
        let r = sys(mac_fcntl(fd, mac, &mut m as *mut MacLock));
        if r == 0 && mac == 7 {
            *l = Lock { kind: kinds.iter().position(|&k| k == m.kind).unwrap_or(2) as i16, from: m.from, start: m.start, length: m.length, process: m.process };
        }
        r
    };
    match what {
        0 | 1030 => {
            let to = sys(mac_fcntl(fd, if what == 0 { 0 } else { 67 }, argument));
            if to >= 0 {
                super::sockets::fd_copied(fd, to);
                fd_copied(fd, to);
            }
            to
        }
        1033 => memfd_add_seals(fd, argument as c_int),
        1034 => memfd_seals(fd),
        1 | 2 => sys(mac_fcntl(fd, what, argument)),
        3 => {
            let flags = sys(mac_fcntl(fd, 3));
            if flags < 0 {
                flags
            } else {
                linux_open_flags(flags)
            }
        }
        4 => sys(mac_fcntl(fd, 4, open_flags(argument as c_int))),
        5 | 36 => lock(7),
        6 | 37 => lock(8),
        7 | 38 => lock(9),
        8 => sys(mac_fcntl(fd, 6, argument)),
        9 => sys(mac_fcntl(fd, 5)),
        _ => fail(errno::EINVAL),
    }
}

unsafe extern "C" fn ioctl(fd: c_int, what: u32, argument: usize) -> c_int {
    let mac: u64 = match what {
        0x541b => 0x4004_667f, // FIONREAD
        0x5421 => 0x8004_667e, // FIONBIO
        0x5413 => 0x4008_7468, // TIOCGWINSZ
        0x5414 => 0x8008_7467, // TIOCSWINSZ
        0x5451 => 0x2000_6601, // FIOCLEX
        0x5450 => 0x2000_6602, // FIONCLEX
        _ => return fail(errno::ENOTTY),
    };
    sys(mac_ioctl(fd, mac, argument))
}

unsafe extern "C" fn lseek(fd: c_int, to: i64, from: c_int) -> i64 {
    // SEEK_DATA and SEEK_HOLE are the other way round
    let from = match from {
        3 => 4,
        4 => 3,
        f => f,
    };
    sys(mac_lseek(fd, to, from))
}

pub unsafe extern "C" fn pread(fd: c_int, to: *mut c_void, n: usize, from: i64) -> isize {
    sys(mac_pread(fd, to, n, from))
}
pub unsafe extern "C" fn pwrite(fd: c_int, from: *const c_void, n: usize, to: i64) -> isize {
    if memfd_write_sealed(fd) {
        return fail(errno::EPERM);
    }
    sys(mac_pwrite(fd, from, n, to))
}
unsafe extern "C" fn do_preadv(fd: c_int, parts: *const c_void, n: c_int, from: i64) -> isize {
    sys(preadv(fd, parts, n, from))
}
unsafe extern "C" fn do_pwritev(fd: c_int, parts: *const c_void, n: c_int, to: i64) -> isize {
    if memfd_write_sealed(fd) {
        return fail(errno::EPERM);
    }
    sys(pwritev(fd, parts, n, to))
}
unsafe extern "C" fn do_readv(fd: c_int, parts: *const [usize; 2], n: c_int) -> isize {
    if events::is_special(fd) && n > 0 {
        return events::read(fd, (*parts)[0] as _, (*parts)[1]);
    }
    sys(readv(fd, parts.cast(), n))
}
unsafe extern "C" fn do_writev(fd: c_int, parts: *const [usize; 2], n: c_int) -> isize {
    if events::is_special(fd) && n > 0 {
        return events::write(fd, (*parts)[0] as _, (*parts)[1]);
    }
    if memfd_write_sealed(fd) {
        return fail(errno::EPERM);
    }
    sys(writev(fd, parts.cast(), n))
}
unsafe extern "C" fn sendfile(to: c_int, from: c_int, offset: *mut i64, count: usize) -> isize {
    sys(capdroid_linux::files::capdroid_sendfile(to, from, offset, count))
}
unsafe extern "C" fn posix_fadvise(_fd: c_int, _offset: i64, _length: i64, _advice: c_int) -> c_int {
    0 // only a wish
}
unsafe extern "C" fn posix_fallocate(fd: c_int, offset: i64, length: i64) -> c_int {
    errno::kept(|| errno::to_linux(capdroid_linux::files::posix_fallocate64(fd, offset, length)))
}
unsafe extern "C" fn fallocate(fd: c_int, mode: c_int, offset: i64, length: i64) -> c_int {
    if mode != 0 {
        return fail(errno::EOPNOTSUPP);
    }
    match posix_fallocate(fd, offset, length) {
        0 => 0,
        e => fail(e),
    }
}
unsafe extern "C" fn do_fpathconf(fd: c_int, what: c_int) -> c_long {
    path_limit(what).map_or_else(|| fail(errno::EINVAL), |w| sys(fpathconf(fd, w)))
}
unsafe extern "C" fn pathconf(p: *const c_char, what: c_int) -> c_long {
    extern "C" {
        #[link_name = "pathconf"]
        fn mac_pathconf(path: *const c_char, what: c_int) -> c_long;
    }
    path_limit(what).map_or_else(|| fail(errno::EINVAL), |w| sys(mac_pathconf(path(p).as_ptr(), w)))
}
/// macOS's `_PC_` number for Linux's.
fn path_limit(linux: c_int) -> Option<c_int> {
    [(1, 1), (2, 2), (3, 3), (4, 4), (5, 5), (6, 6), (14, 7), (15, 8), (16, 9), (0, 18)].iter().find(|p| p.0 == linux).map(|p| p.1)
}

/// The system calls about descriptors whose arguments are those of the C function.
pub unsafe fn fcntl_free(number: u64, a: [u64; 6]) -> i64 {
    let fd = a[0] as c_int;
    let text = |i: usize| a[i] as *const c_char;
    let two = a[1] as c_int;
    match number {
        19 => return super::events::find(c"eventfd", a),
        20..=22 => return super::events::find([c"epoll_create1", c"epoll_ctl", c"epoll_pwait"][number as usize - 20], a),
        23 => do_dup(fd) as i64,
        24 => do_dup3(fd, two, a[2] as c_int) as i64,
        25 => fcntl(fd, two, a[2] as usize) as i64,
        29 => ioctl(fd, a[1] as u32, a[2] as usize) as i64,
        34 => do_mkdirat(fd, text(1), a[2] as u32) as i64,
        35 => do_unlinkat(fd, text(1), a[2] as c_int) as i64,
        46 => do_ftruncate(fd, a[1] as i64) as i64,
        48 => faccessat(fd, text(1), a[2] as c_int, 0) as i64,
        57 => super::events::close(fd) as i64,
        59 => do_pipe2(a[0] as _, two) as i64,
        62 => lseek(fd, a[1] as i64, a[2] as c_int),
        65 => do_readv(fd, a[1] as _, a[2] as c_int) as i64,
        66 => do_writev(fd, a[1] as _, a[2] as c_int) as i64,
        67 => pread(fd, a[1] as _, a[2] as usize, a[3] as i64) as i64,
        68 => pwrite(fd, a[1] as _, a[2] as usize, a[3] as i64) as i64,
        73 => return super::events::find(c"ppoll", a),
        78 => readlinkat(fd, text(1), a[2] as _, a[3] as usize) as i64,
        79 => fstatat(fd, text(1), a[2] as _, a[3] as c_int) as i64,
        80 => fstat(fd, a[1] as _) as i64,
        82 => do_fsync(fd) as i64,
        _ => do_memfd_create(text(0), a[1] as c_uint) as i64,
    }
}

// Not there, as on a Linux without them: the errors are the `linux` crate's.
unsafe extern "C" fn inotify_init() -> c_int {
    sys(capdroid_linux::files::inotify_init())
}
unsafe extern "C" fn inotify_add(fd: c_int, path: *const c_char, mask: c_uint) -> c_int {
    sys(capdroid_linux::files::inotify_add_watch(fd, path, mask))
}
unsafe extern "C" fn inotify_remove(fd: c_int, watch: c_int) -> c_int {
    sys(capdroid_linux::files::inotify_rm_watch(fd, watch))
}
unsafe extern "C" fn splice(a: c_int, b: *mut i64, c: c_int, d: *mut i64, n: usize, flags: c_uint) -> isize {
    sys(capdroid_linux::files::splice(a, b, c, d, n, flags))
}

unsafe extern "C" fn mntent() -> *mut c_void {
    errno::set(errno::ENOSYS);
    std::ptr::null_mut()
}

pub fn table() -> Table {
    let mut all = table! {
        "open" => open, "openat" => openat, "creat" => creat, "stat" => stat, "lstat" => lstat, "fstat" => fstat, "fstatat" => fstatat,
        "statfs" => statfs, "fstatfs" => fstatfs, "statvfs" => statvfs, "fstatvfs" => fstatvfs,
        "opendir" => opendir, "fdopendir" => fdopendir, "readdir" => readdir, "readdir_r" => readdir_r, "readdir64_r" => readdir_r, "closedir" => closedir,
        "rewinddir" => rewinddir, "seekdir" => seekdir, "telldir" => telldir, "dirfd" => dirfd, "scandir" => scandir, "scandirat" => scandirat,
        "alphasort" => alphasort, "nftw" => nftw, "ftw" => ftw,
        "mkdir" => do_mkdir, "mkdirat" => do_mkdirat, "mkfifo" => do_mkfifo, "mkfifoat" => do_mkfifoat, "mknod" => do_mknod, "rmdir" => do_rmdir,
        "unlink" => do_unlink, "unlinkat" => do_unlinkat, "remove" => do_remove, "rename" => do_rename, "renameat" => do_renameat,
        "renameat2" => do_renameat2, "link" => do_link, "linkat" => do_linkat, "symlink" => do_symlink, "symlinkat" => do_symlinkat,
        "chdir" => do_chdir, "fchdir" => do_fchdir, "chmod" => do_chmod, "fchmod" => do_fchmod, "fchmodat" => do_fchmodat, "chown" => do_chown,
        "lchown" => do_lchown, "fchown" => do_fchown, "fchownat" => do_fchownat, "truncate" => do_truncate, "ftruncate" => do_ftruncate,
        "fsync" => do_fsync, "fdatasync" => do_fsync, "sync" => sync, "syncfs" => sync, "utime" => do_utime, "utimes" => do_utimes,
        "lutimes" => do_lutimes, "futimes" => do_futimes, "futimesat" => do_futimesat, "utimensat" => do_utimensat, "futimens" => do_futimens,
        "dup" => do_dup, "dup2" => do_dup2, "dup3" => do_dup3, "pipe" => do_pipe, "pipe2" => do_pipe2, "flock" => do_flock, "lockf" => do_lockf,
        "isatty" => isatty, "memfd_create" => do_memfd_create,
        "readlink" => readlink, "readlinkat" => readlinkat, "access" => access, "faccessat" => faccessat, "getcwd" => getcwd,
        "get_current_dir_name" => get_current_dir_name, "realpath" => realpath, "mkstemp" => do_mkstemp, "mkstemps" => do_mkstemps,
        "mkostemp" => do_mkostemp, "mkostemps" => do_mkostemps, "mkdtemp" => do_mkdtemp, "mktemp" => do_mktemp,
        "fcntl" => fcntl, "ioctl" => ioctl, "lseek" => lseek, "pread" => pread, "pwrite" => pwrite, "preadv" => do_preadv,
        "pwritev" => do_pwritev, "readv" => do_readv, "writev" => do_writev, "sendfile" => sendfile, "posix_fadvise" => posix_fadvise,
        "posix_fallocate" => posix_fallocate, "fallocate" => fallocate, "fpathconf" => do_fpathconf, "pathconf" => pathconf,
        "setmntent" => mntent, "inotify_init" => inotify_init, "inotify_init1" => inotify_init, "inotify_add_watch" => inotify_add,
        "inotify_rm_watch" => inotify_remove, "splice" => splice,
    };
    // Android's files are large all along: the names with 64 are the same functions.
    let same: Vec<_> = all
        .iter()
        .filter_map(|&(name, f)| {
            let twin = [
                "open", "openat", "creat", "stat", "lstat", "fstat", "fstatat", "statfs", "fstatfs", "statvfs", "fstatvfs", "readdir",
                "readdir_r", "scandir", "scandirat", "alphasort", "nftw", "ftw", "truncate", "ftruncate", "mkstemp", "mkstemps", "mkostemp",
                "mkostemps", "lseek", "pread", "pwrite", "preadv", "pwritev", "sendfile", "posix_fadvise", "posix_fallocate", "fallocate", "lockf",
            ]
            .contains(&name);
            twin.then(|| (&*Box::leak(format!("{name}64").into_boxed_str()), f))
        })
        .collect();
    all.extend(same);
    all
}
