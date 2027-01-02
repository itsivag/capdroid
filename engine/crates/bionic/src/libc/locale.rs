//! Locales, characters and wide characters. Android knows only the "C" locale with UTF-8 or without; its multibyte text is always UTF-8.
//! Numbers and dates are the same in every locale, so the forms with `_l` are the plain functions.
use super::errno::{self, EINVAL};
use super::Table;
use crate::mac::*;
use crate::table;
use std::cell::Cell;
use std::ffi::CStr;
use std::sync::atomic::{AtomicBool, AtomicPtr, Ordering};
use std::sync::OnceLock;

extern "C" {
    fn newlocale(mask: c_int, name: *const c_char, base: usize) -> usize;
    fn iswalnum_l(c: u32, l: usize) -> c_int;
    fn iswalpha_l(c: u32, l: usize) -> c_int;
    fn iswcntrl_l(c: u32, l: usize) -> c_int;
    fn iswdigit_l(c: u32, l: usize) -> c_int;
    fn iswgraph_l(c: u32, l: usize) -> c_int;
    fn iswlower_l(c: u32, l: usize) -> c_int;
    fn iswprint_l(c: u32, l: usize) -> c_int;
    fn iswpunct_l(c: u32, l: usize) -> c_int;
    fn iswspace_l(c: u32, l: usize) -> c_int;
    fn iswupper_l(c: u32, l: usize) -> c_int;
    fn towlower_l(c: u32, l: usize) -> u32;
    fn towupper_l(c: u32, l: usize) -> u32;
    fn wcwidth_l(c: u32, l: usize) -> c_int;
    fn wcscasecmp_l(a: *const u32, b: *const u32, l: usize) -> c_int;
    fn wcsncasecmp_l(a: *const u32, b: *const u32, n: usize, l: usize) -> c_int;
}

/// macOS's locale that knows all of Unicode.
fn unicode() -> usize {
    static ALL: OnceLock<usize> = OnceLock::new();
    *ALL.get_or_init(|| unsafe { newlocale(0x3f, c"en_US.UTF-8".as_ptr(), 0) })
}

/// The process's locale: true for UTF-8, which Android's apps start with.
static UTF: AtomicBool = AtomicBool::new(true);

/// A thread's own locale, if it chose one: the guest's `locale_t` is 1 for "C" and 2 for "C.UTF-8", and -1 stands for the process's.
const GLOBAL: usize = usize::MAX;
thread_local!(static OWN: Cell<usize> = const { Cell::new(GLOBAL) });

fn utf() -> bool {
    match OWN.with(Cell::get) {
        GLOBAL => UTF.load(Ordering::Relaxed),
        l => l == 2,
    }
}

unsafe fn known(name: *const c_char) -> Option<bool> {
    match CStr::from_ptr(name).to_bytes() {
        b"C" | b"POSIX" => Some(false),
        b"" | b"C.UTF-8" | b"C.utf8" | b"en_US.UTF-8" | b"en_US.utf8" => Some(true),
        _ => None,
    }
}

unsafe extern "C" fn setlocale(category: c_int, name: *const c_char) -> *const c_char {
    if !(0..=12).contains(&category) {
        errno::set(EINVAL);
        return std::ptr::null();
    }
    if !name.is_null() {
        let Some(utf) = known(name) else {
            errno::set(errno::ENOENT);
            return std::ptr::null();
        };
        // only the kind of characters differs between the two
        if category == 0 || category == 6 {
            UTF.store(utf, Ordering::Relaxed);
        }
    }
    if UTF.load(Ordering::Relaxed) {
        c"C.UTF-8".as_ptr()
    } else {
        c"C".as_ptr()
    }
}

unsafe extern "C" fn do_newlocale(mask: c_int, name: *const c_char, _base: usize) -> usize {
    if mask & !0x1fff != 0 || name.is_null() {
        errno::set(EINVAL);
        return 0;
    }
    match known(name) {
        Some(utf) => 1 + utf as usize,
        None => {
            errno::set(errno::ENOENT);
            0
        }
    }
}
unsafe extern "C" fn duplocale(l: usize) -> usize {
    if l == GLOBAL {
        1 + utf() as usize
    } else {
        l
    }
}
unsafe extern "C" fn freelocale(_l: usize) {}
unsafe extern "C" fn uselocale(new: usize) -> usize {
    let before = OWN.with(Cell::get);
    if new != 0 {
        OWN.with(|o| o.set(new));
    }
    before
}

/// `struct lconv` as Android orders it: ten texts and fourteen numbers.
#[repr(C)]
struct Numbers {
    texts: [*const c_char; 10],
    numbers: [u8; 14],
}
unsafe impl Sync for Numbers {}

static NUMBERS: Numbers = Numbers {
    texts: {
        let e = c"".as_ptr();
        [c".".as_ptr(), e, e, e, e, e, e, e, e, e]
    },
    numbers: [255; 14], // CHAR_MAX, which is unsigned here
};

unsafe extern "C" fn localeconv() -> *const Numbers {
    &NUMBERS
}

/// What `nl_langinfo` answers, from `CODESET` (1) on.
const INFO: &[&CStr] = &[
    c"UTF-8", c"%a %b %e %T %Y", c"%m/%d/%y", c"%H:%M:%S", c"%I:%M:%S %p", c"AM", c"PM", c"Sunday", c"Monday", c"Tuesday", c"Wednesday",
    c"Thursday", c"Friday", c"Saturday", c"Sun", c"Mon", c"Tue", c"Wed", c"Thu", c"Fri", c"Sat", c"January", c"February", c"March", c"April",
    c"May", c"June", c"July", c"August", c"September", c"October", c"November", c"December", c"Jan", c"Feb", c"Mar", c"Apr", c"May", c"Jun",
    c"Jul", c"Aug", c"Sep", c"Oct", c"Nov", c"Dec", c"", c"", c"", c"", c"", c".", c"", c"^[yY]", c"^[nN]", c"",
];

unsafe extern "C" fn nl_langinfo(item: c_int) -> *const c_char {
    if item == 1 && !utf() {
        return c"ANSI_X3.4-1968".as_ptr();
    }
    INFO.get((item as usize).wrapping_sub(1)).map_or(c"".as_ptr(), |s| s.as_ptr())
}
unsafe extern "C" fn nl_langinfo_l(item: c_int, _l: usize) -> *const c_char {
    nl_langinfo(item)
}

unsafe extern "C" fn mb_cur_max() -> usize {
    if utf() {
        4
    } else {
        1
    }
}

// ---- characters of one byte: ASCII only

macro_rules! kinds {
    ($($name:ident $name_l:ident: |$c:ident| $holds:expr;)*) => {$(
        unsafe extern "C" fn $name(c: c_int) -> c_int {
            match u8::try_from(c) {
                Ok($c) => ($holds) as c_int,
                Err(_) => 0,
            }
        }
        unsafe extern "C" fn $name_l(c: c_int, _l: usize) -> c_int {
            $name(c)
        }
    )*};
}

kinds! {
    isalnum isalnum_l: |c| c.is_ascii_alphanumeric();
    isalpha isalpha_l: |c| c.is_ascii_alphabetic();
    isblank isblank_l: |c| c == b' ' || c == b'\t';
    iscntrl iscntrl_l: |c| c.is_ascii_control();
    isdigit isdigit_l: |c| c.is_ascii_digit();
    isgraph isgraph_l: |c| c.is_ascii_graphic();
    islower islower_l: |c| c.is_ascii_lowercase();
    isprint isprint_l: |c| c.is_ascii_graphic() || c == b' ';
    ispunct ispunct_l: |c| c.is_ascii_punctuation();
    isspace isspace_l: |c| c == b' ' || (9..=13).contains(&c);
    isupper isupper_l: |c| c.is_ascii_uppercase();
    isxdigit isxdigit_l: |c| c.is_ascii_hexdigit();
}

unsafe extern "C" fn isascii(c: c_int) -> c_int {
    (c as u32 <= 127) as c_int
}
unsafe extern "C" fn toascii(c: c_int) -> c_int {
    c & 127
}
unsafe extern "C" fn tolower(c: c_int) -> c_int {
    if (65..=90).contains(&c) {
        c + 32
    } else {
        c
    }
}
unsafe extern "C" fn toupper(c: c_int) -> c_int {
    if (97..=122).contains(&c) {
        c - 32
    } else {
        c
    }
}
unsafe extern "C" fn tolower_l(c: c_int, _l: usize) -> c_int {
    tolower(c)
}
unsafe extern "C" fn toupper_l(c: c_int, _l: usize) -> c_int {
    toupper(c)
}
unsafe extern "C" fn tolower_always(c: c_int) -> c_int {
    c | 32
}
unsafe extern "C" fn toupper_always(c: c_int) -> c_int {
    c & !32
}

/// The table that old libraries' `isalpha` and the like look into, one entry before the first character:
/// upper 1, lower 2, digit 4, space 8, punct 16, control 32, hex 64, blank 128.
static TABLE: [u8; 257] = {
    let mut t = [0u8; 257];
    let mut i = 0;
    while i < 128 {
        let c = i as u8;
        t[i + 1] = (c.is_ascii_uppercase() as u8)
            | (c.is_ascii_lowercase() as u8) << 1
            | (c.is_ascii_digit() as u8) << 2
            | ((c == b' ' || c >= 9 && c <= 13) as u8) << 3
            | (c.is_ascii_punctuation() as u8) << 4
            | (c.is_ascii_control() as u8) << 5
            | ((c.is_ascii_hexdigit() && !c.is_ascii_digit()) as u8) << 6
            | ((c == b' ') as u8) << 7;
        i += 1;
    }
    t
};
static CTYPE: AtomicPtr<u8> = AtomicPtr::new(TABLE.as_ptr() as *mut u8);

// ---- wide characters

const WEOF: u32 = u32::MAX;

/// Android's `wctype_t` is the place in this list, from 1.
const CLASSES: &[(&[u8], unsafe extern "C" fn(u32, usize) -> c_int)] = &[
    (b"alnum", iswalnum_l), (b"alpha", iswalpha_l), (b"blank", iswblank_l), (b"cntrl", iswcntrl_l), (b"digit", iswdigit_l),
    (b"graph", iswgraph_l), (b"lower", iswlower_l), (b"print", iswprint_l), (b"punct", iswpunct_l), (b"space", iswspace_l),
    (b"upper", iswupper_l), (b"xdigit", iswxdigit_l),
];

unsafe extern "C" fn iswblank_l(c: u32, _l: usize) -> c_int {
    (c == 32 || c == 9) as c_int
}
unsafe extern "C" fn iswxdigit_l(c: u32, _l: usize) -> c_int {
    (c < 128 && (c as u8).is_ascii_hexdigit()) as c_int
}

/// `iswalpha` and its `_l` form.
macro_rules! wide {
    ($($name:ident $name_l:ident $of:ident;)*) => {$(
        unsafe extern "C" fn $name(c: u32) -> c_int {
            ($of(c, unicode()) != 0) as c_int
        }
        unsafe extern "C" fn $name_l(c: u32, _l: usize) -> c_int {
            $name(c)
        }
    )*};
}

wide! {
    iswalnum iswalnum_2 iswalnum_l; iswalpha iswalpha_2 iswalpha_l; iswblank iswblank_2 iswblank_l; iswcntrl iswcntrl_2 iswcntrl_l;
    iswdigit iswdigit_2 iswdigit_l; iswgraph iswgraph_2 iswgraph_l; iswlower iswlower_2 iswlower_l; iswprint iswprint_2 iswprint_l;
    iswpunct iswpunct_2 iswpunct_l; iswspace iswspace_2 iswspace_l; iswupper iswupper_2 iswupper_l; iswxdigit iswxdigit_2 iswxdigit_l;
}

unsafe extern "C" fn wctype(name: *const c_char) -> c_long {
    let name = CStr::from_ptr(name).to_bytes();
    CLASSES.iter().position(|c| c.0 == name).map_or(0, |i| i as c_long + 1)
}
unsafe extern "C" fn wctype_l(name: *const c_char, _l: usize) -> c_long {
    wctype(name)
}
unsafe extern "C" fn iswctype(c: u32, kind: c_long) -> c_int {
    CLASSES.get((kind as usize).wrapping_sub(1)).map_or(0, |k| (k.1(c, unicode()) != 0) as c_int)
}
unsafe extern "C" fn iswctype_l(c: u32, kind: c_long, _l: usize) -> c_int {
    iswctype(c, kind)
}
unsafe extern "C" fn towlower(c: u32) -> u32 {
    towlower_l(c, unicode())
}
unsafe extern "C" fn towupper(c: u32) -> u32 {
    towupper_l(c, unicode())
}
unsafe extern "C" fn towlower_2(c: u32, _l: usize) -> u32 {
    towlower(c)
}
unsafe extern "C" fn towupper_2(c: u32, _l: usize) -> u32 {
    towupper(c)
}
/// `wctrans_t` is 1 for lower and 2 for upper.
unsafe extern "C" fn wctrans(name: *const c_char) -> c_long {
    match CStr::from_ptr(name).to_bytes() {
        b"tolower" => 1,
        b"toupper" => 2,
        _ => 0,
    }
}
unsafe extern "C" fn wctrans_l(name: *const c_char, _l: usize) -> c_long {
    wctrans(name)
}
unsafe extern "C" fn towctrans(c: u32, how: c_long) -> u32 {
    match how {
        1 => towlower(c),
        2 => towupper(c),
        _ => c,
    }
}
unsafe extern "C" fn towctrans_l(c: u32, how: c_long, _l: usize) -> u32 {
    towctrans(c, how)
}
unsafe extern "C" fn wcwidth(c: u32) -> c_int {
    wcwidth_l(c, unicode())
}
unsafe extern "C" fn wcswidth(s: *const u32, n: usize) -> c_int {
    let mut width = 0;
    for i in 0..n {
        let c = *s.add(i);
        if c == 0 {
            break;
        }
        match wcwidth(c) {
            w if w < 0 => return -1,
            w => width += w,
        }
    }
    width
}
unsafe extern "C" fn wcscasecmp(a: *const u32, b: *const u32) -> c_int {
    wcscasecmp_l(a, b, unicode())
}
unsafe extern "C" fn wcsncasecmp(a: *const u32, b: *const u32, n: usize) -> c_int {
    wcsncasecmp_l(a, b, n, unicode())
}
unsafe extern "C" fn wcscasecmp_2(a: *const u32, b: *const u32, _l: usize) -> c_int {
    wcscasecmp(a, b)
}
unsafe extern "C" fn wcsncasecmp_2(a: *const u32, b: *const u32, n: usize, _l: usize) -> c_int {
    wcsncasecmp(a, b, n)
}

// ---- between UTF-8 and wide characters

/// What a `mbstate_t` holds: the bytes of a character that are there so far, or a second half of UTF-16.
#[repr(C)]
#[derive(Default, Clone, Copy)]
pub struct State {
    bytes: [u8; 4],
    other: [u8; 4],
}

const FAILED: usize = usize::MAX;
const MORE: usize = usize::MAX - 1;

fn illegal() -> usize {
    errno::set(84); // EILSEQ
    FAILED
}

unsafe fn state<'a>(given: *mut State) -> &'a mut State {
    thread_local!(static OWN: std::cell::UnsafeCell<State> = const { std::cell::UnsafeCell::new(State { bytes: [0; 4], other: [0; 4] }) });
    match given.as_mut() {
        Some(s) => s,
        None => &mut *OWN.with(|o| o.get()),
    }
}

/// The next character of `n` bytes at `from`: how many of them it took, `MORE` or `FAILED`.
pub unsafe extern "C" fn mbrtowc(to: *mut u32, from: *const u8, n: usize, given: *mut State) -> usize {
    let s = state(given);
    if from.is_null() {
        *s = State::default();
        return 0;
    }
    let mut have = s.bytes.iter().take_while(|&&b| b != 0).count();
    for i in 0..n {
        let byte = *from.add(i);
        if byte == 0 {
            if have != 0 {
                return illegal();
            }
            if !to.is_null() {
                *to = 0;
            }
            return 0;
        }
        s.bytes[have] = byte;
        have += 1;
        match std::str::from_utf8(&s.bytes[..have]) {
            Ok(text) => {
                if !to.is_null() {
                    *to = text.chars().next().unwrap() as u32;
                }
                *s = State::default();
                return i + 1;
            }
            Err(e) if e.error_len().is_some() => {
                *s = State::default();
                return illegal();
            }
            Err(_) => {}
        }
    }
    MORE
}

unsafe extern "C" fn wcrtomb(to: *mut u8, c: u32, _state: *mut State) -> usize {
    if to.is_null() {
        return 1;
    }
    match char::from_u32(c) {
        Some(c) => c.encode_utf8(std::slice::from_raw_parts_mut(to, 4)).len(),
        None => illegal(),
    }
}

unsafe extern "C" fn mbrlen(from: *const u8, n: usize, s: *mut State) -> usize {
    mbrtowc(std::ptr::null_mut(), from, n, s)
}
unsafe extern "C" fn mbsinit(s: *const State) -> c_int {
    s.as_ref().is_none_or(|s| s.bytes == [0; 4] && s.other == [0; 4]) as c_int
}
unsafe extern "C" fn mblen(from: *const u8, n: usize) -> c_int {
    mbtowc(std::ptr::null_mut(), from, n)
}
unsafe extern "C" fn mbtowc(to: *mut u32, from: *const u8, n: usize) -> c_int {
    if from.is_null() {
        return 0;
    }
    let mut s = State::default();
    match mbrtowc(to, from, n, &mut s) {
        FAILED | MORE => {
            errno::set(84);
            -1
        }
        k => k as c_int,
    }
}
unsafe extern "C" fn wctomb(to: *mut u8, c: u32) -> c_int {
    if to.is_null() {
        return 0;
    }
    wcrtomb(to, c, std::ptr::null_mut()) as c_int
}
unsafe extern "C" fn btowc(c: c_int) -> u32 {
    if (0..128).contains(&c) {
        c as u32
    } else {
        WEOF
    }
}
unsafe extern "C" fn wctob(c: u32) -> c_int {
    if c < 128 {
        c as c_int
    } else {
        -1
    }
}

unsafe extern "C" fn mbsnrtowcs(to: *mut u32, from: *mut *const u8, mut bytes: usize, room: usize, given: *mut State) -> usize {
    let s = state(given);
    let (mut at, mut n) = (*from, 0);
    while to.is_null() || n < room {
        let mut c = 0;
        let k = mbrtowc(&mut c, at, bytes.min(4), s);
        match k {
            FAILED => {
                if !to.is_null() {
                    *from = at;
                }
                return FAILED;
            }
            MORE => {
                at = at.add(bytes.min(4));
                break;
            }
            _ => {}
        }
        if !to.is_null() {
            *to.add(n) = c;
        }
        if c == 0 {
            at = std::ptr::null();
            break;
        }
        at = at.add(k);
        bytes -= k;
        n += 1;
        if bytes == 0 {
            break;
        }
    }
    if !to.is_null() {
        *from = at;
    }
    n
}
unsafe extern "C" fn mbsrtowcs(to: *mut u32, from: *mut *const u8, room: usize, s: *mut State) -> usize {
    mbsnrtowcs(to, from, usize::MAX, room, s)
}
unsafe extern "C" fn mbsrtowcs_l(to: *mut u32, from: *mut *const u8, room: usize, s: *mut State, _l: usize) -> usize {
    mbsrtowcs(to, from, room, s)
}
unsafe extern "C" fn mbstowcs(to: *mut u32, mut from: *const u8, room: usize) -> usize {
    let mut s = State::default();
    mbsnrtowcs(to, &mut from, usize::MAX, room, &mut s)
}

unsafe extern "C" fn wcsnrtombs(to: *mut u8, from: *mut *const u32, characters: usize, room: usize, _state: *mut State) -> usize {
    let (mut at, mut n) = (*from, 0);
    for _ in 0..characters {
        let Some(c) = char::from_u32(*at) else { return illegal() };
        let mut bytes = [0; 4];
        let length = c.encode_utf8(&mut bytes).len();
        if !to.is_null() && n + length > room {
            break;
        }
        if !to.is_null() {
            std::ptr::copy_nonoverlapping(bytes.as_ptr(), to.add(n), length);
        }
        if c == '\0' {
            at = std::ptr::null();
            break;
        }
        n += length;
        at = at.add(1);
    }
    if !to.is_null() {
        *from = at;
    }
    n
}
unsafe extern "C" fn wcsrtombs(to: *mut u8, from: *mut *const u32, room: usize, s: *mut State) -> usize {
    wcsnrtombs(to, from, usize::MAX, room, s)
}
unsafe extern "C" fn wcsrtombs_l(to: *mut u8, from: *mut *const u32, room: usize, s: *mut State, _l: usize) -> usize {
    wcsrtombs(to, from, room, s)
}
unsafe extern "C" fn wcstombs(to: *mut u8, mut from: *const u32, room: usize) -> usize {
    wcsnrtombs(to, &mut from, usize::MAX, room, std::ptr::null_mut())
}

unsafe extern "C" fn mbrtoc32(to: *mut u32, from: *const u8, n: usize, s: *mut State) -> usize {
    mbrtowc(to, from, n, s)
}
unsafe extern "C" fn c32rtomb(to: *mut u8, c: u32, s: *mut State) -> usize {
    wcrtomb(to, c, s)
}
/// Characters above the 16 bits come as two, the second on the next call (-3).
unsafe extern "C" fn mbrtoc16(to: *mut u16, from: *const u8, n: usize, given: *mut State) -> usize {
    let s = state(given);
    let second = u16::from_le_bytes([s.other[0], s.other[1]]);
    if second != 0 {
        if !to.is_null() {
            *to = second;
        }
        s.other = [0; 4];
        return MORE - 1;
    }
    let mut c = 0;
    let k = mbrtowc(&mut c, from, n, s);
    if k == FAILED || k == MORE || from.is_null() {
        return k;
    }
    let mut units = [0u16; 2];
    if let Some(c) = char::from_u32(c) {
        if c.encode_utf16(&mut units).len() == 2 {
            s.other[..2].copy_from_slice(&units[1].to_le_bytes());
        }
    }
    if !to.is_null() {
        *to = units[0];
    }
    k
}
unsafe extern "C" fn c16rtomb(to: *mut u8, c: u16, given: *mut State) -> usize {
    let s = state(given);
    let first = u16::from_le_bytes([s.other[0], s.other[1]]);
    if (0xd800..0xdc00).contains(&c) {
        s.other[..2].copy_from_slice(&c.to_le_bytes());
        return 0;
    }
    s.other = [0; 4];
    let c = if (0xdc00..0xe000).contains(&c) {
        if first == 0 {
            return illegal();
        }
        0x10000 + ((first as u32 - 0xd800) << 10) + (c as u32 - 0xdc00)
    } else {
        c as u32
    };
    wcrtomb(to, c, std::ptr::null_mut())
}

// ---- conversion between character sets, which macOS has in a library of its own

unsafe fn libiconv(name: &CStr) -> usize {
    static OPEN: OnceLock<usize> = OnceLock::new();
    let handle = *OPEN.get_or_init(|| dlopen(c"/usr/lib/libiconv.2.dylib".as_ptr(), 2) as usize);
    dlsym(handle as *mut c_void, name.as_ptr()) as usize
}
unsafe extern "C" fn iconv_open(to: *const c_char, from: *const c_char) -> usize {
    let f: extern "C" fn(*const c_char, *const c_char) -> usize = std::mem::transmute(libiconv(c"iconv_open"));
    errno::sys(f(to, from) as *mut c_void) as usize
}
unsafe extern "C" fn iconv(how: usize, from: usize, from_left: usize, to: usize, to_left: usize) -> isize {
    let f: extern "C" fn(usize, usize, usize, usize, usize) -> isize = std::mem::transmute(libiconv(c"iconv"));
    errno::sys(f(how, from, from_left, to, to_left))
}
unsafe extern "C" fn iconv_close(how: usize) -> c_int {
    let f: extern "C" fn(usize) -> c_int = std::mem::transmute(libiconv(c"iconv_close"));
    errno::sys(f(how))
}

unsafe extern "C" fn wcsftime_l(to: *mut u32, n: usize, format: *const u32, tm: *const c_void, _locale: usize) -> usize {
    extern "C" {
        fn wcsftime(to: *mut u32, n: usize, format: *const u32, tm: *const c_void) -> usize;
    }
    wcsftime(to, n, format, tm)
}

// ---- conversions that take a locale

macro_rules! with_locale {
    ($($name:ident = $of:ident($($a:ident: $t:ty),*) -> $r:ty;)*) => {$(
        unsafe extern "C" fn $name($($a: $t,)* _locale: usize) -> $r {
            #[allow(clashing_extern_declarations)] // the same functions, with texts as texts
            extern "C" {
                fn $of($($a: $t),*) -> $r;
            }
            $of($($a),*)
        }
    )*};
}

type Text = *const c_char;
type End = *mut *const c_char;
type Wide = *const u32;
type WideEnd = *mut *const u32;

with_locale! {
    strtod_l = strtod(s: Text, end: End) -> f64;
    strtof_l = strtof(s: Text, end: End) -> f32;
    strtol_l = strtol(s: Text, end: End, base: c_int) -> i64;
    strtoul_l = strtoul(s: Text, end: End, base: c_int) -> u64;
    wcstod_l = wcstod(s: Wide, end: WideEnd) -> f64;
    wcstof_l = wcstof(s: Wide, end: WideEnd) -> f32;
    wcstol_l = wcstol(s: Wide, end: WideEnd, base: c_int) -> i64;
    wcstoul_l = wcstoul(s: Wide, end: WideEnd, base: c_int) -> u64;
    strcoll_l = strcoll(a: Text, b: Text) -> c_int;
    strxfrm_l = strxfrm(to: *mut c_char, from: Text, n: usize) -> usize;
    wcscoll_l = wcscoll(a: Wide, b: Wide) -> c_int;
    wcsxfrm_l = wcsxfrm(to: *mut u32, from: Wide, n: usize) -> usize;
    strcasecmp_l = strcasecmp(a: Text, b: Text) -> c_int;
    strncasecmp_l = strncasecmp(a: Text, b: Text, n: usize) -> c_int;
}

pub fn table() -> Table {
    let mut all = table! {
        "setlocale" => setlocale, "newlocale" => do_newlocale, "duplocale" => duplocale, "freelocale" => freelocale, "uselocale" => uselocale,
        "localeconv" => localeconv, "nl_langinfo" => nl_langinfo, "nl_langinfo_l" => nl_langinfo_l, "__ctype_get_mb_cur_max" => mb_cur_max,
        "isalnum" => isalnum, "isalpha" => isalpha, "isblank" => isblank, "iscntrl" => iscntrl, "isdigit" => isdigit, "isgraph" => isgraph,
        "islower" => islower, "isprint" => isprint, "ispunct" => ispunct, "isspace" => isspace, "isupper" => isupper, "isxdigit" => isxdigit,
        "isalnum_l" => isalnum_l, "isalpha_l" => isalpha_l, "isblank_l" => isblank_l, "iscntrl_l" => iscntrl_l, "isdigit_l" => isdigit_l,
        "isgraph_l" => isgraph_l, "islower_l" => islower_l, "isprint_l" => isprint_l, "ispunct_l" => ispunct_l, "isspace_l" => isspace_l,
        "isupper_l" => isupper_l, "isxdigit_l" => isxdigit_l, "isascii" => isascii, "toascii" => toascii, "tolower" => tolower,
        "toupper" => toupper, "tolower_l" => tolower_l, "toupper_l" => toupper_l, "_tolower" => tolower_always, "_toupper" => toupper_always,
        "iswalnum" => iswalnum, "iswalpha" => iswalpha, "iswblank" => iswblank, "iswcntrl" => iswcntrl, "iswdigit" => iswdigit,
        "iswgraph" => iswgraph, "iswlower" => iswlower, "iswprint" => iswprint, "iswpunct" => iswpunct, "iswspace" => iswspace,
        "iswupper" => iswupper, "iswxdigit" => iswxdigit, "iswalnum_l" => iswalnum_2, "iswalpha_l" => iswalpha_2,
        "iswblank_l" => iswblank_2, "iswcntrl_l" => iswcntrl_2, "iswdigit_l" => iswdigit_2, "iswgraph_l" => iswgraph_2,
        "iswlower_l" => iswlower_2, "iswprint_l" => iswprint_2, "iswpunct_l" => iswpunct_2, "iswspace_l" => iswspace_2,
        "iswupper_l" => iswupper_2, "iswxdigit_l" => iswxdigit_2, "wctype" => wctype, "wctype_l" => wctype_l, "iswctype" => iswctype,
        "iswctype_l" => iswctype_l, "towlower" => towlower, "towupper" => towupper, "towlower_l" => towlower_2,
        "towupper_l" => towupper_2, "wctrans" => wctrans, "wctrans_l" => wctrans_l, "towctrans" => towctrans, "towctrans_l" => towctrans_l,
        "wcwidth" => wcwidth, "wcswidth" => wcswidth, "wcscasecmp" => wcscasecmp, "wcsncasecmp" => wcsncasecmp,
        "wcscasecmp_l" => wcscasecmp_2, "wcsncasecmp_l" => wcsncasecmp_2,
        "iconv_open" => iconv_open, "iconv" => iconv, "iconv_close" => iconv_close, "wcsftime_l" => wcsftime_l, "mbrtowc" => mbrtowc, "wcrtomb" => wcrtomb, "mbrlen" => mbrlen, "mbsinit" => mbsinit, "mblen" => mblen, "mbtowc" => mbtowc,
        "wctomb" => wctomb, "btowc" => btowc, "wctob" => wctob, "mbsnrtowcs" => mbsnrtowcs, "mbsrtowcs" => mbsrtowcs,
        "mbsrtowcs_l" => mbsrtowcs_l, "mbstowcs" => mbstowcs, "wcsnrtombs" => wcsnrtombs, "wcsrtombs" => wcsrtombs,
        "wcsrtombs_l" => wcsrtombs_l, "wcstombs" => wcstombs, "mbrtoc32" => mbrtoc32, "c32rtomb" => c32rtomb, "mbrtoc16" => mbrtoc16,
        "c16rtomb" => c16rtomb,
        "strtod_l" => strtod_l, "strtof_l" => strtof_l, "strtol_l" => strtol_l, "strtoll_l" => strtol_l, "strtoul_l" => strtoul_l,
        "strtoull_l" => strtoul_l, "wcstod_l" => wcstod_l, "wcstof_l" => wcstof_l, "wcstol_l" => wcstol_l, "wcstoll_l" => wcstol_l,
        "wcstoul_l" => wcstoul_l, "wcstoull_l" => wcstoul_l, "strcoll_l" => strcoll_l, "strxfrm_l" => strxfrm_l, "wcscoll_l" => wcscoll_l,
        "wcsxfrm_l" => wcsxfrm_l, "strcasecmp_l" => strcasecmp_l, "strncasecmp_l" => strncasecmp_l,
    };
    all.push(("_ctype_", &CTYPE as *const AtomicPtr<u8> as usize));
    all
}
