//! The little of Linux's `/proc` that Java code reads: who the process is, and what is mapped into its memory. Made from what macOS says
//! at the moment the file is opened. Only the process's own folder is there, and in it only `maps` and `smaps`.
use crate::sys::*;
use std::ffi::{CStr, CString};
use std::fmt::Write;

const PIDREGIONPATHINFO: c_int = 8;
const REGION: usize = 1272; // struct proc_regionwithpathinfo
const PATH_AT: usize = REGION - 1024;

/// What `path` names below the process's own folder: `Some("")` for the folder itself.
fn own(path: &[u8]) -> Option<&[u8]> {
    let rest = path.strip_prefix(b"/proc/")?;
    let end = rest.iter().position(|&c| c == b'/').unwrap_or(rest.len());
    let (who, rest) = rest.split_at(end);
    (who == b"self" || who == unsafe { getpid() }.to_string().as_bytes()).then_some(rest)
}

/// The lines of `maps`, or with `long` the blocks of `smaps`.
fn maps(long: bool) -> String {
    let (mut all, mut at) = (String::new(), 0u64);
    let mut region = [0u8; REGION];
    while unsafe { proc_pidinfo(getpid(), PIDREGIONPATHINFO, at, region.as_mut_ptr().cast(), REGION as c_int) } == REGION as c_int {
        let word = |i: usize| u32::from_ne_bytes(region[i..i + 4].try_into().unwrap());
        let long_word = |i: usize| u64::from_ne_bytes(region[i..i + 8].try_into().unwrap());
        let (protection, offset, share) = (word(0), long_word(16), word(60));
        let (resident, dirtied, start, size) = (word(36), word(48), long_word(80), long_word(88));
        let path = CStr::from_bytes_until_nul(&region[PATH_AT..]).map(|p| p.to_string_lossy()).unwrap_or_default();
        let (device, inode) = (word(96), long_word(104));
        let shared = share == 4 || share == 5; // SM_SHARED, SM_TRUESHARED
        let bit = |b: u32, c: char| if protection & b != 0 { c } else { '-' };
        let _ = writeln!(all, "{start:08x}-{:08x} {}{}{}{} {offset:08x} {:02x}:{:02x} {inode}{}{path}", start + size, bit(1, 'r'), bit(2, 'w'),
                         bit(4, 'x'), if shared { 's' } else { 'p' }, device >> 24, device & 0xffffff, if path.is_empty() { "" } else { "                    " });
        if long {
            let page = unsafe { getpagesize() } as u64 / 1024;
            let (resident, dirty) = (resident as u64 * page, dirtied as u64 * page);
            let clean = resident.saturating_sub(dirty);
            let of = |yes: bool, n: u64| if yes { n } else { 0 };
            for (name, kb) in [("Size", size / 1024), ("Rss", resident), ("Shared_Clean", of(shared, clean)), ("Shared_Dirty", of(shared, dirty)),
                               ("Private_Clean", of(!shared, clean)), ("Private_Dirty", of(!shared, dirty))] {
                let _ = writeln!(all, "{:<16}{kb:>8} kB", format!("{name}:"));
            }
            // The last line of a block: what may be done with the memory now, and what may be asked for.
            let max = word(4);
            let flags = [(protection & 1, "rd"), (protection & 2, "wr"), (protection & 4, "ex"), (shared as u32, "sh"), (max & 1, "mr"),
                         (max & 2, "mw"), (max & 4, "me")];
            let _ = writeln!(all, "VmFlags: {}", flags.iter().filter(|f| f.0 != 0).map(|f| f.1).collect::<Vec<_>>().join(" "));
        }
        at = start + size;
    }
    all
}

/// A file with this content that has no name any more, open for reading from the start.
fn file_of(content: &[u8]) -> c_int {
    let mut name = *b"/tmp/capdroid.proc.XXXXXX\0";
    unsafe {
        let fd = mkstemp(name.as_mut_ptr().cast());
        if fd >= 0 {
            unlink(name.as_ptr().cast());
            let written = write(fd, content.as_ptr().cast(), content.len());
            if written != content.len() as isize || lseek(fd, 0, 0) != 0 {
                close(fd);
                return -1;
            }
        }
        fd
    }
}

/// `open`, with the files above. `mode` matters only when a file is made.
#[no_mangle]
pub unsafe extern "C" fn capdroid_open(path: *const c_char, flags: c_int, mode: c_uint) -> c_int {
    match own(CStr::from_ptr(path).to_bytes()) {
        Some(b"/maps") => file_of(maps(false).as_bytes()),
        Some(b"/smaps") => file_of(maps(true).as_bytes()),
        _ => open(path, flags, mode),
    }
}

/// The flags of an `open` asked for by Java, whose `OsConstants` are Linux's numbers, as macOS's. `O_DIRECT` is only advice, and
/// `O_NOCTTY` has no effect on the files an app opens.
fn java_flags(linux: c_int) -> c_int {
    const BOTH: [(c_int, c_int); 8] = [(0o100, 0x200), (0o200, 0x800), (0o100000, 0x100), (0o1000, 0x400), (0o2000, 0x8), (0o4000, 0x4),
                                       (0o10000, 0x400000), (0o2000000, 0x1000000)]; // CREAT EXCL NOFOLLOW TRUNC APPEND NONBLOCK DSYNC CLOEXEC
    let mut mac = linux & 3;
    for (from, to) in BOTH {
        if linux & from != 0 {
            mac |= to;
        }
    }
    if linux & 0o4000000 != 0 {
        mac |= 0x80; // the other bit of O_SYNC
    }
    mac
}

/// `capdroid_open` for Java's flags.
#[no_mangle]
pub unsafe extern "C" fn capdroid_open_java(path: *const c_char, flags: c_int, mode: c_uint) -> c_int {
    capdroid_open(path, java_flags(flags), mode)
}

#[no_mangle]
pub unsafe extern "C" fn capdroid_openat_java(folder: c_int, path: *const c_char, flags: c_int, mode: c_uint) -> c_int {
    openat(folder, path, java_flags(flags), mode)
}

/// `realpath`, where `/proc/self` leads to the folder with the process's number, as its link does on Linux.
#[no_mangle]
pub unsafe extern "C" fn capdroid_realpath(path: *const c_char, resolved: *mut c_char) -> *mut c_char {
    if own(CStr::from_ptr(path).to_bytes()) != Some(b"") {
        return realpath(path, resolved);
    }
    let text = CString::new(format!("/proc/{}", getpid())).unwrap();
    if resolved.is_null() {
        return strdup(text.as_ptr());
    }
    std::ptr::copy_nonoverlapping(text.as_ptr(), resolved, text.as_bytes_with_nul().len());
    resolved
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn java_opens_as_on_linux() {
        assert_eq!(java_flags(0o1101), 1 | 0x200 | 0x400); // what FileOutputStream asks for
        assert_eq!(java_flags(0o2101), 1 | 0x200 | 0x8); // and to append
    }

    #[test]
    fn says_who_and_what_is_mapped() {
        unsafe {
            let real = capdroid_realpath(c"/proc/self".as_ptr(), std::ptr::null_mut());
            assert_eq!(CStr::from_ptr(real).to_str().unwrap(), format!("/proc/{}", getpid()));
        }
        let me = std::env::current_exe().unwrap().canonicalize().unwrap();
        let all = maps(true);
        assert!(all.lines().any(|l| l.contains(" r-xp ") && l.ends_with(me.to_str().unwrap())), "{all}");
        assert!(all.contains("Private_Dirty:"));
    }
}
