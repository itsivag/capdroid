//! Android's code and apps name files by paths that are the same on every phone: `/system/framework/framework-res.apk`,
//! `/sdcard/Download`. This library, which the launcher has macOS load into every app, takes the place of the functions that get a
//! path, and hands them the one on this Mac. It is the only part that knows about this.
//!
//! macOS calls these instead of the ones they are named after because of the table in `__interpose`, except from here.
use std::env;
use std::ffi::{c_char, c_int, c_uint, c_void, CStr, OsString};
use std::os::unix::ffi::OsStringExt;
use std::ptr::null_mut;
use std::sync::OnceLock;

const LONGEST: usize = 1024; // PATH_MAX

/// Android's folders, and where the launcher says that they are.
const FOLDERS: [(&[u8], &str); 5] =
    [(b"/system", "ANDROID_ROOT"), (b"/data", "ANDROID_DATA"), (b"/sdcard", "EXTERNAL_STORAGE"), (b"/storage/emulated/0", "EXTERNAL_STORAGE"),
     (b"/storage/self/primary", "EXTERNAL_STORAGE")];

type Folders = Vec<(&'static [u8], Vec<u8>)>;

fn folders() -> &'static Folders {
    static FOUND: OnceLock<Folders> = OnceLock::new();
    FOUND.get_or_init(|| {
        let known = FOLDERS.iter().filter_map(|&(folder, variable)| Some((folder, env::var_os(variable).map(OsString::into_vec)?)));
        known.filter(|(folder, here)| here.starts_with(b"/") && !here.starts_with(folder)).collect()
    })
}

/// The path on this Mac, or `None` if it stays as it is.
fn place<'a>(path: &[u8], folders: &'a Folders) -> Option<(&'a [u8], usize)> {
    folders.iter().find(|(f, _)| path.starts_with(f) && matches!(path.get(f.len()), None | Some(b'/'))).map(|(f, here)| (&here[..], f.len()))
}

/// Calls `then` with the path to use. Nothing is allocated, as this runs in every process and also between fork and exec.
unsafe fn at<T>(path: *const c_char, then: impl FnOnce(*const c_char) -> T) -> T {
    // Nearly every path is one of the Mac's own, and none of those starts with these letters by chance
    if path.is_null() || *path != b'/' as c_char || !matches!(*path.add(1) as u8, b's' | b'd') {
        return then(path);
    }
    let bytes = CStr::from_ptr(path).to_bytes();
    if let Some((here, cut)) = place(bytes, folders()) {
        let rest = &bytes[cut..];
        let mut whole = [0u8; LONGEST];
        if here.len() + rest.len() < LONGEST {
            whole[..here.len()].copy_from_slice(here);
            whole[here.len()..here.len() + rest.len()].copy_from_slice(rest);
            return then(whole.as_ptr().cast());
        }
    }
    then(path)
}

#[repr(C)]
struct Instead(*const c_void, *const c_void);
unsafe impl Sync for Instead {}

/// `name(path, more...) -> result`: replaces the function by one that translates the path.
macro_rules! instead {
    ($($name:ident ($($before:ident: $b:ty,)* @path $(, $after:ident: $a:ty)*) -> $result:ty;)*) => {$(
        mod $name {
            use super::*;
            extern "C" { pub fn $name($($before: $b,)* path: *const c_char $(, $after: $a)*) -> $result; }
            pub unsafe extern "C" fn mine($($before: $b,)* path: *const c_char $(, $after: $a)*) -> $result {
                at(path, |path| $name($($before,)* path $(, $after)*))
            }
            #[used]
            #[link_section = "__DATA,__interpose"]
            static ENTRY: Instead = Instead(mine as *const c_void, $name as *const c_void);
        }
    )*};
}

/// The same for functions with two paths.
macro_rules! both {
    ($($name:ident;)*) => {$(
        mod $name {
            use super::*;
            extern "C" { pub fn $name(from: *const c_char, to: *const c_char) -> c_int; }
            pub unsafe extern "C" fn mine(from: *const c_char, to: *const c_char) -> c_int {
                at(from, |from| at(to, |to| $name(from, to)))
            }
            #[used]
            #[link_section = "__DATA,__interpose"]
            static ENTRY: Instead = Instead(mine as *const c_void, $name as *const c_void);
        }
    )*};
}

type Out = *mut c_void;
type Strings = *const *const c_char;

instead! {
    access(@path, mode: c_int) -> c_int;
    faccessat(folder: c_int, @path, mode: c_int, flags: c_int) -> c_int;
    stat(@path, to: Out) -> c_int;
    lstat(@path, to: Out) -> c_int;
    fstatat(folder: c_int, @path, to: Out, flags: c_int) -> c_int;
    statfs(@path, to: Out) -> c_int;
    statvfs(@path, to: Out) -> c_int;
    opendir(@path) -> Out;
    fopen(@path, mode: *const c_char) -> Out;
    realpath(@path, to: *mut c_char) -> *mut c_char;
    readlink(@path, to: *mut c_char, size: usize) -> isize;
    truncate(@path, size: i64) -> c_int;
    mkdir(@path, mode: c_uint) -> c_int;
    rmdir(@path) -> c_int;
    unlink(@path) -> c_int;
    unlinkat(folder: c_int, @path, flags: c_int) -> c_int;
    remove(@path) -> c_int;
    chmod(@path, mode: c_uint) -> c_int;
    chown(@path, user: c_uint, group: c_uint) -> c_int;
    lchown(@path, user: c_uint, group: c_uint) -> c_int;
    utimes(@path, times: Out) -> c_int;
    utimensat(folder: c_int, @path, times: Out, flags: c_int) -> c_int;
    chdir(@path) -> c_int;
    mkfifo(@path, mode: c_uint) -> c_int;
    execve(@path, arguments: Strings, environment: Strings) -> c_int;
}

both! {
    rename;
    link;
    symlink;
}

/// `open` and `openat` take the mode as `...`, which macOS passes on the stack. Rust cannot write such a function, but one whose first
/// eight arguments fill the registers finds the next one in the same place.
mod open {
    use super::*;
    extern "C" {
        pub fn open(path: *const c_char, flags: c_int, ...) -> c_int;
        pub fn openat(folder: c_int, path: *const c_char, flags: c_int, ...) -> c_int;
    }
    type R = usize;
    pub unsafe extern "C" fn mine(path: *const c_char, flags: c_int, _: R, _: R, _: R, _: R, _: R, _: R, mode: c_uint) -> c_int {
        at(path, |path| open(path, flags, mode))
    }
    pub unsafe extern "C" fn mine_at(folder: c_int, path: *const c_char, flags: c_int, _: R, _: R, _: R, _: R, _: R, mode: c_uint) -> c_int {
        at(path, |path| openat(folder, path, flags, mode))
    }
    #[used]
    #[link_section = "__DATA,__interpose"]
    static ENTRIES: [Instead; 2] = [Instead(mine as *const c_void, open as *const c_void), Instead(mine_at as *const c_void, openat as *const c_void)];
}

/// Where a path leads, for whoever shows it to the user: the length, or 0 if it does not change.
#[no_mangle]
pub unsafe extern "C" fn capdroid_path(path: *const c_char, to: *mut c_char, size: usize) -> usize {
    at(path, |here| {
        let bytes = CStr::from_ptr(here).to_bytes_with_nul();
        if here == path || to == null_mut() || bytes.len() > size {
            return 0;
        }
        std::ptr::copy_nonoverlapping(bytes.as_ptr().cast(), to, bytes.len());
        bytes.len() - 1
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn moved(path: &str) -> String {
        let folders: Folders = vec![(b"/system", b"/x/sys".to_vec()), (b"/sdcard", b"/x/media".to_vec())];
        let (here, cut) = match place(path.as_bytes(), &folders) {
            Some(found) => found,
            None => return path.into(),
        };
        String::from_utf8([here, &path.as_bytes()[cut..]].concat()).unwrap()
    }

    #[test]
    fn whole_names_only() {
        assert_eq!(moved("/system/fonts/a.ttf"), "/x/sys/fonts/a.ttf");
        assert_eq!(moved("/system"), "/x/sys");
        assert_eq!(moved("/sdcard/"), "/x/media/");
        assert_eq!(moved("/system_ext/a"), "/system_ext/a");
        assert_eq!(moved("system/a"), "system/a");
    }
}
