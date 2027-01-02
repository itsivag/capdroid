//! Streams (`FILE`), `printf` and `scanf`.
//!
//! A stream is macOS's own object, which the guest never looks into. Old libraries name the standard ones by their place in `__sF`, so every
//! function that takes a stream translates such an address.
use super::errno::{self, sys};
use super::{files, proc, Table};
use crate::mac::*;
use crate::{table, va, variadic};
use std::ffi::CStr;

type File = *mut c_void;

extern "C" {
    static __stdinp: File;
    static __stdoutp: File;
    static __stderrp: File;
    #[link_name = "fopen"]
    fn mac_fopen(path: *const c_char, mode: *const c_char) -> File;
    #[link_name = "freopen"]
    fn mac_freopen(path: *const c_char, mode: *const c_char, stream: File) -> File;
    #[link_name = "fwrite"]
    fn mac_fwrite(from: *const c_void, size: usize, count: usize, stream: File) -> usize;
    #[link_name = "fread"]
    fn mac_fread(to: *mut c_void, size: usize, count: usize, stream: File) -> usize;
    #[link_name = "fgets"]
    fn mac_fgets(to: *mut c_char, n: c_int, stream: File) -> *mut c_char;
    #[link_name = "fdopen"]
    fn mac_fdopen(fd: c_int, mode: *const c_char) -> File;
    #[link_name = "popen"]
    fn mac_popen(command: *const c_char, mode: *const c_char) -> File;
    fn getc(stream: File) -> c_int;
    fn ungetc(byte: c_int, stream: File) -> c_int;
    fn flockfile(stream: File);
    fn funlockfile(stream: File);
    fn fflush(stream: File) -> c_int;
    fn funopen();
    fn tmpfile();
    fn scanf(format: *const c_char, ...) -> c_int;
    fn fscanf(stream: File, format: *const c_char, ...) -> c_int;
    fn sscanf(from: *const c_char, format: *const c_char, ...) -> c_int;
    fn wscanf(format: *const u32, ...) -> c_int;
    fn fwscanf(stream: File, format: *const u32, ...) -> c_int;
    fn swscanf(from: *const u32, format: *const u32, ...) -> c_int;
}

/// What old libraries take for `stdin`, `stdout` and `stderr`: three of Android's `FILE`, 152 bytes each.
static SF: [[u64; 19]; 3] = [[0; 19]; 3];

#[inline]
unsafe fn stream(f: File) -> File {
    let at = (f as usize).wrapping_sub(SF.as_ptr() as usize);
    if at >= 456 {
        return f;
    }
    [__stdinp, __stdoutp, __stderrp][at / 152]
}

/// macOS's functions on streams, with the stream translated and `errno` made Linux's on failure.
macro_rules! streams {
    ($($ours:ident = $mac:ident($($a:ident: $t:ty),*) [$f:ident] -> $r:ty, $bad:expr;)*) => {$(
        pub unsafe extern "C" fn $ours($($a: $t),*) -> $r {
            extern "C" {
                fn $mac($($a: $t),*) -> $r;
            }
            let $f = stream($f);
            let r = $mac($($a),*);
            #[allow(clippy::redundant_closure_call)]
            if ($bad)(r) {
                errno::set(errno::to_linux(errno::get()));
            }
            r
        }
    )*};
}

fn minus(r: c_int) -> bool {
    r == -1
}

streams! {
    do_fclose = fclose(f: File)[f] -> c_int, minus;
    do_fflush = fflush(f: File)[f] -> c_int, minus;
    do_feof = feof(f: File)[f] -> c_int, |_| false;
    do_ferror = ferror(f: File)[f] -> c_int, |_| false;
    do_clearerr = clearerr(f: File)[f] -> (), |_| false;
    do_fileno = fileno(f: File)[f] -> c_int, minus;
    do_fgetc = fgetc(f: File)[f] -> c_int, minus;
    do_getc = getc(f: File)[f] -> c_int, minus;
    do_getc_unlocked = getc_unlocked(f: File)[f] -> c_int, minus;
    do_fputc = fputc(c: c_int, f: File)[f] -> c_int, minus;
    do_putc = putc(c: c_int, f: File)[f] -> c_int, minus;
    do_putc_unlocked = putc_unlocked(c: c_int, f: File)[f] -> c_int, minus;
    do_fputs = fputs(s: *const c_char, f: File)[f] -> c_int, minus;
    do_ungetc = ungetc(c: c_int, f: File)[f] -> c_int, minus;
    do_fseek = fseek(f: File, to: c_long, from: c_int)[f] -> c_int, minus;
    do_fseeko = fseeko(f: File, to: i64, from: c_int)[f] -> c_int, minus;
    do_ftell = ftell(f: File)[f] -> c_long, |r| r == -1;
    do_ftello = ftello(f: File)[f] -> i64, |r| r == -1;
    do_fgetpos = fgetpos(f: File, at: *mut i64)[f] -> c_int, |r| r != 0;
    do_fsetpos = fsetpos(f: File, at: *const i64)[f] -> c_int, |r| r != 0;
    do_rewind = rewind(f: File)[f] -> (), |_| false;
    do_setvbuf = setvbuf(f: File, room: *mut c_char, mode: c_int, n: usize)[f] -> c_int, |r| r != 0;
    do_setbuf = setbuf(f: File, room: *mut c_char)[f] -> (), |_| false;
    do_setbuffer = setbuffer(f: File, room: *mut c_char, n: c_int)[f] -> (), |_| false;
    do_setlinebuf = setlinebuf(f: File)[f] -> c_int, |_| false;
    do_flockfile = flockfile(f: File)[f] -> (), |_| false;
    do_funlockfile = funlockfile(f: File)[f] -> (), |_| false;
    do_ftrylockfile = ftrylockfile(f: File)[f] -> c_int, |_| false;
    do_getline = getline(line: *mut *mut c_char, room: *mut usize, f: File)[f] -> isize, |r| r == -1;
    do_getdelim = getdelim(line: *mut *mut c_char, room: *mut usize, end: c_int, f: File)[f] -> isize, |r| r == -1;
    do_fgetln = fgetln(f: File, n: *mut usize)[f] -> *mut c_char, |r: *mut c_char| r.is_null();
    do_fpurge = fpurge(f: File)[f] -> c_int, minus;
    do_pclose = pclose(f: File)[f] -> c_int, minus;
}

pub unsafe extern "C" fn fread(to: *mut c_void, size: usize, count: usize, f: File) -> usize {
    let n = mac_fread(to, size, count, stream(f));
    if n < count && do_ferror(f) != 0 {
        errno::set(errno::to_linux(errno::get()));
    }
    n
}

pub unsafe extern "C" fn fwrite(from: *const c_void, size: usize, count: usize, f: File) -> usize {
    let n = mac_fwrite(from, size, count, stream(f));
    if n < count {
        errno::set(errno::to_linux(errno::get()));
    }
    n
}

pub unsafe extern "C" fn fgets(to: *mut c_char, n: c_int, f: File) -> *mut c_char {
    let r = mac_fgets(to, n, stream(f));
    if r.is_null() && do_ferror(f) != 0 {
        errno::set(errno::to_linux(errno::get()));
    }
    r
}

unsafe extern "C" fn fopen(path: *const c_char, mode: *const c_char) -> File {
    if let Some(fd) = proc::open(path) {
        return mac_fdopen(fd, mode);
    }
    sys(mac_fopen(files::path(path).as_ptr(), mode))
}

unsafe extern "C" fn freopen(path: *const c_char, mode: *const c_char, f: File) -> File {
    let real = (!path.is_null()).then(|| files::path(path));
    sys(mac_freopen(real.as_ref().map_or(std::ptr::null(), |p| p.as_ptr()), mode, stream(f)))
}

unsafe extern "C" fn fdopen(fd: c_int, mode: *const c_char) -> File {
    sys(mac_fdopen(fd, mode))
}

unsafe extern "C" fn popen(command: *const c_char, mode: *const c_char) -> File {
    sys(mac_popen(command, mode))
}

unsafe extern "C" fn fsetlocking(_f: File, _kind: c_int) -> c_int {
    1 // FSETLOCKING_INTERNAL: the stream locks itself
}

unsafe extern "C" fn flushlbf() {
    fflush(std::ptr::null_mut());
}

// ---- printf

unsafe fn text_of(format: *const c_char, list: &mut va::VaList) -> Vec<u8> {
    errno::kept(|| va::format(format, list))
}

unsafe fn print_to(f: File, format: *const c_char, list: &mut va::VaList) -> c_int {
    let text = text_of(format, list);
    if fwrite(text.as_ptr().cast(), 1, text.len(), f) < text.len() {
        return -1;
    }
    text.len() as c_int
}

unsafe extern "C" fn vprintf(format: *const c_char, list: *mut va::VaList) -> c_int {
    print_to(__stdoutp, format, &mut *list)
}
unsafe extern "C" fn vfprintf(f: File, format: *const c_char, list: *mut va::VaList) -> c_int {
    print_to(f, format, &mut *list)
}
unsafe extern "C" fn vsprintf(to: *mut c_char, format: *const c_char, list: *mut va::VaList) -> c_int {
    va::put(&text_of(format, &mut *list), to, usize::MAX)
}
unsafe extern "C" fn vsnprintf(to: *mut c_char, n: usize, format: *const c_char, list: *mut va::VaList) -> c_int {
    va::put(&text_of(format, &mut *list), to, n)
}
unsafe extern "C" fn vdprintf(fd: c_int, format: *const c_char, list: *mut va::VaList) -> c_int {
    let text = text_of(format, &mut *list);
    super::events::write(fd, text.as_ptr().cast(), text.len()) as c_int
}
unsafe extern "C" fn vasprintf(to: *mut *mut c_char, format: *const c_char, list: *mut va::VaList) -> c_int {
    let text = text_of(format, &mut *list);
    *to = malloc(text.len() + 1) as *mut c_char;
    if (*to).is_null() {
        return -1;
    }
    va::put(&text, *to, text.len() + 1)
}

/// `name(arguments that are named)` from the form that takes the list.
macro_rules! with_dots {
    ($($name:ident = $list:ident, $named:literal, |$r:ident| ($($a:expr),*);)*) => {$(
        mod $name {
            use super::*;
            unsafe fn fixed($r: &[u64; 8], list: &mut va::VaList) -> c_int {
                super::$list($($a,)* list)
            }
            variadic!(entry, $named, fixed);
        }
    )*};
}

with_dots! {
    printf_ = vprintf, 1, |r| (r[0] as _);
    fprintf_ = vfprintf, 2, |r| (r[0] as _, r[1] as _);
    sprintf_ = vsprintf, 2, |r| (r[0] as _, r[1] as _);
    snprintf_ = vsnprintf, 3, |r| (r[0] as _, r[1] as _, r[2] as _);
    dprintf_ = vdprintf, 2, |r| (r[0] as _, r[1] as _);
    asprintf_ = vasprintf, 2, |r| (r[0] as _, r[1] as _);
    scanf_ = vscanf, 1, |r| (r[0] as _);
    fscanf_ = vfscanf, 2, |r| (r[0] as _, r[1] as _);
    sscanf_ = vsscanf, 2, |r| (r[0] as _, r[1] as _);
    wprintf_ = vwprintf, 1, |r| (r[0] as _);
    fwprintf_ = vfwprintf, 2, |r| (r[0] as _, r[1] as _);
    swprintf_ = vswprintf, 3, |r| (r[0] as _, r[1] as _, r[2] as _);
    wscanf_ = vwscanf, 1, |r| (r[0] as _);
    fwscanf_ = vfwscanf, 2, |r| (r[0] as _, r[1] as _);
    swscanf_ = vswscanf, 2, |r| (r[0] as _, r[1] as _);
}

// ---- scanf

/// Calls `f` with the guest's places. Where a `long double` goes, macOS writes 64 bits, which are then made 128.
unsafe fn scan(format: &[u8], list: &mut va::VaList, f: impl FnOnce(&[*mut c_void; 24]) -> c_int) -> c_int {
    let (mut all, long) = va::places(format, list);
    if long == 0 {
        return f(&all);
    }
    const UNTOUCHED: u64 = 0x7ff4_dead_beef_0001;
    let mut narrow = [UNTOUCHED; 24];
    let guest = all;
    for i in (0..24).filter(|i| long >> i & 1 != 0) {
        all[i] = (&mut narrow[i] as *mut u64).cast();
    }
    let n = f(&all);
    for i in (0..24).filter(|&i| long >> i & 1 != 0 && narrow[i] != UNTOUCHED) {
        (guest[i] as *mut u128).write_unaligned(va::widen(f64::from_bits(narrow[i])));
    }
    n
}

macro_rules! all {
    ($f:ident($($first:expr),*), $p:ident) => {
        $f($($first,)* $p[0], $p[1], $p[2], $p[3], $p[4], $p[5], $p[6], $p[7], $p[8], $p[9], $p[10], $p[11], $p[12], $p[13], $p[14], $p[15],
            $p[16], $p[17], $p[18], $p[19], $p[20], $p[21], $p[22], $p[23])
    };
}

unsafe fn bytes<'a>(s: *const c_char) -> &'a [u8] {
    CStr::from_ptr(s).to_bytes()
}

unsafe extern "C" fn vscanf(format: *const c_char, list: *mut va::VaList) -> c_int {
    scan(bytes(format), &mut *list, |p| all!(scanf(format), p))
}
unsafe extern "C" fn vfscanf(f: File, format: *const c_char, list: *mut va::VaList) -> c_int {
    scan(bytes(format), &mut *list, |p| all!(fscanf(stream(f), format), p))
}
unsafe extern "C" fn vsscanf(from: *const c_char, format: *const c_char, list: *mut va::VaList) -> c_int {
    scan(bytes(format), &mut *list, |p| all!(sscanf(from, format), p))
}

// ---- wide characters

unsafe fn narrow_of(format: *const u32) -> Vec<u8> {
    let mut f = va::utf8(format, usize::MAX);
    f.pop();
    f
}

unsafe fn wide_text(format: *const u32, list: &mut va::VaList) -> Vec<u32> {
    let mut f = narrow_of(format);
    f.push(0);
    String::from_utf8_lossy(&text_of(f.as_ptr().cast(), list)).chars().map(u32::from).collect()
}

unsafe fn print_wide(f: File, format: *const u32, list: &mut va::VaList) -> c_int {
    let wide = wide_text(format, list);
    let text: String = wide.iter().filter_map(|&c| char::from_u32(c)).collect();
    if fwrite(text.as_ptr().cast(), 1, text.len(), f) < text.len() {
        return -1;
    }
    wide.len() as c_int
}

unsafe extern "C" fn vwprintf(format: *const u32, list: *mut va::VaList) -> c_int {
    print_wide(__stdoutp, format, &mut *list)
}
unsafe extern "C" fn vfwprintf(f: File, format: *const u32, list: *mut va::VaList) -> c_int {
    print_wide(f, format, &mut *list)
}
unsafe extern "C" fn vswprintf(to: *mut u32, n: usize, format: *const u32, list: *mut va::VaList) -> c_int {
    let text = wide_text(format, &mut *list);
    if n > 0 {
        let k = text.len().min(n - 1);
        std::ptr::copy_nonoverlapping(text.as_ptr(), to, k);
        *to.add(k) = 0;
    }
    if text.len() < n {
        text.len() as c_int
    } else {
        errno::fail(errno::EOVERFLOW)
    }
}
unsafe extern "C" fn vwscanf(format: *const u32, list: *mut va::VaList) -> c_int {
    scan(&narrow_of(format), &mut *list, |p| all!(wscanf(format), p))
}
unsafe extern "C" fn vfwscanf(f: File, format: *const u32, list: *mut va::VaList) -> c_int {
    scan(&narrow_of(format), &mut *list, |p| all!(fwscanf(stream(f), format), p))
}
unsafe extern "C" fn vswscanf(from: *const u32, format: *const u32, list: *mut va::VaList) -> c_int {
    scan(&narrow_of(format), &mut *list, |p| all!(swscanf(from, format), p))
}

const WEOF: u32 = u32::MAX;

unsafe extern "C" fn fgetwc(f: File) -> u32 {
    let f = stream(f);
    let first = getc(f);
    if first < 0 {
        return WEOF;
    }
    let length = (first as u8).leading_ones().max(1) as usize;
    let mut bytes = [first as u8, 0, 0, 0];
    for b in bytes.iter_mut().take(length.min(4)).skip(1) {
        *b = getc(f) as u8;
    }
    match std::str::from_utf8(&bytes[..length.min(4)]).ok().and_then(|s| s.chars().next()) {
        Some(c) => c as u32,
        None => {
            errno::set(84); // EILSEQ
            WEOF
        }
    }
}

unsafe extern "C" fn fputwc(c: u32, f: File) -> u32 {
    let Some(ch) = char::from_u32(c) else {
        errno::set(84);
        return WEOF;
    };
    let mut bytes = [0; 4];
    let s = ch.encode_utf8(&mut bytes);
    if fwrite(s.as_ptr().cast(), 1, s.len(), f) < s.len() {
        WEOF
    } else {
        c
    }
}

unsafe extern "C" fn ungetwc(c: u32, f: File) -> u32 {
    let Some(ch) = char::from_u32(c) else { return WEOF };
    let mut bytes = [0; 4];
    let f = stream(f);
    for &b in ch.encode_utf8(&mut bytes).as_bytes().iter().rev() {
        if ungetc(b as c_int, f) < 0 {
            return WEOF;
        }
    }
    c
}

unsafe extern "C" fn getwchar() -> u32 {
    fgetwc(__stdinp)
}
unsafe extern "C" fn putwchar(c: u32) -> u32 {
    fputwc(c, __stdoutp)
}

unsafe extern "C" fn fgetws(to: *mut u32, n: c_int, f: File) -> *mut u32 {
    let real = stream(f);
    flockfile(real);
    let mut k = 0;
    while k + 1 < n as usize {
        let c = fgetwc(f);
        if c == WEOF {
            break;
        }
        *to.add(k) = c;
        k += 1;
        if c == '\n' as u32 {
            break;
        }
    }
    funlockfile(real);
    if k == 0 {
        return std::ptr::null_mut();
    }
    *to.add(k) = 0;
    to
}

unsafe extern "C" fn fputws(s: *const u32, f: File) -> c_int {
    let text = narrow_of(s);
    if fwrite(text.as_ptr().cast(), 1, text.len(), f) < text.len() {
        -1
    } else {
        0
    }
}

unsafe extern "C" fn fwide(_f: File, _mode: c_int) -> c_int {
    0 // neither: bytes and wide characters may be mixed here
}

pub fn table() -> Table {
    let mut all = table! {
        "fclose" => do_fclose, "fflush" => do_fflush, "fflush_unlocked" => do_fflush, "feof" => do_feof, "feof_unlocked" => do_feof,
        "ferror" => do_ferror, "ferror_unlocked" => do_ferror, "clearerr" => do_clearerr, "clearerr_unlocked" => do_clearerr,
        "fileno" => do_fileno, "fileno_unlocked" => do_fileno, "fgetc" => do_fgetc, "fgetc_unlocked" => do_fgetc, "getc" => do_getc,
        "getc_unlocked" => do_getc_unlocked, "fputc" => do_fputc, "fputc_unlocked" => do_fputc, "putc" => do_putc,
        "putc_unlocked" => do_putc_unlocked, "fputs" => do_fputs, "fputs_unlocked" => do_fputs, "ungetc" => do_ungetc, "fseek" => do_fseek,
        "fseeko" => do_fseeko, "fseeko64" => do_fseeko, "ftell" => do_ftell, "ftello" => do_ftello, "ftello64" => do_ftello,
        "fgetpos" => do_fgetpos, "fgetpos64" => do_fgetpos, "fsetpos" => do_fsetpos, "fsetpos64" => do_fsetpos, "rewind" => do_rewind,
        "setvbuf" => do_setvbuf, "setbuf" => do_setbuf, "setbuffer" => do_setbuffer, "setlinebuf" => do_setlinebuf,
        "flockfile" => do_flockfile, "funlockfile" => do_funlockfile, "ftrylockfile" => do_ftrylockfile, "getline" => do_getline,
        "getdelim" => do_getdelim, "fgetln" => do_fgetln, "fpurge" => do_fpurge, "__fpurge" => do_fpurge, "pclose" => do_pclose,
        "fread" => fread, "fread_unlocked" => fread, "fwrite" => fwrite, "fwrite_unlocked" => fwrite, "fgets" => fgets,
        "fgets_unlocked" => fgets, "fopen" => fopen, "fopen64" => fopen, "freopen" => freopen, "freopen64" => freopen, "fdopen" => fdopen,
        "popen" => popen, "__fsetlocking" => fsetlocking, "funopen64" => funopen, "tmpfile64" => tmpfile, "_flushlbf" => flushlbf,
        "vprintf" => vprintf, "vfprintf" => vfprintf, "vsprintf" => vsprintf, "vsnprintf" => vsnprintf, "vdprintf" => vdprintf,
        "vasprintf" => vasprintf, "printf" => printf_::entry, "fprintf" => fprintf_::entry, "sprintf" => sprintf_::entry,
        "snprintf" => snprintf_::entry, "dprintf" => dprintf_::entry, "asprintf" => asprintf_::entry,
        "vscanf" => vscanf, "vfscanf" => vfscanf, "vsscanf" => vsscanf, "scanf" => scanf_::entry, "fscanf" => fscanf_::entry,
        "sscanf" => sscanf_::entry,
        "vwprintf" => vwprintf, "vfwprintf" => vfwprintf, "vswprintf" => vswprintf, "wprintf" => wprintf_::entry,
        "fwprintf" => fwprintf_::entry, "swprintf" => swprintf_::entry, "vwscanf" => vwscanf, "vfwscanf" => vfwscanf,
        "vswscanf" => vswscanf, "wscanf" => wscanf_::entry, "fwscanf" => fwscanf_::entry, "swscanf" => swscanf_::entry,
        "fgetwc" => fgetwc, "getwc" => fgetwc, "fputwc" => fputwc, "putwc" => fputwc, "ungetwc" => ungetwc, "getwchar" => getwchar,
        "putwchar" => putwchar, "fgetws" => fgetws, "fputws" => fputws, "fwide" => fwide,
    };
    all.extend([
        ("__sF", SF.as_ptr() as usize),
        ("stdin", std::ptr::addr_of!(__stdinp) as usize),
        ("stdout", std::ptr::addr_of!(__stdoutp) as usize),
        ("stderr", std::ptr::addr_of!(__stderrp) as usize),
    ]);
    all
}
