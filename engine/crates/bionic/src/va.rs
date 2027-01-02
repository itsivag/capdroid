//! Functions with a variable number of arguments. Android passes those in registers as for any other function, macOS passes them on the stack,
//! and a `va_list` is not the same thing either. So `printf` and what is like it are done here.
use crate::mac::*;
use std::ffi::CStr;

/// Android's `va_list` on arm64.
#[repr(C)]
pub struct VaList {
    stack: usize,
    registers: usize,
    vectors: usize,
    registers_left: i32,
    vectors_left: i32,
}

impl VaList {
    pub unsafe fn word(&mut self) -> u64 {
        if self.registers_left < 0 {
            let at = (self.registers as isize + self.registers_left as isize) as *const u64;
            self.registers_left += 8;
            return *at;
        }
        let v = *(self.stack as *const u64);
        self.stack += 8;
        v
    }

    pub unsafe fn pointer<T>(&mut self) -> *mut T {
        self.word() as *mut T
    }

    pub unsafe fn double(&mut self) -> f64 {
        if self.vectors_left < 0 {
            let at = (self.vectors as isize + self.vectors_left as isize) as *const f64;
            self.vectors_left += 16;
            return *at;
        }
        let v = *(self.stack as *const f64);
        self.stack += 8;
        v
    }

    /// A `long double`, which has 128 bits on Android and 64 on macOS.
    pub unsafe fn long_double(&mut self) -> f64 {
        let at = if self.vectors_left < 0 {
            self.vectors_left += 16;
            (self.vectors as isize + self.vectors_left as isize - 16) as *const u128
        } else {
            let at = self.stack.next_multiple_of(16);
            self.stack = at + 16;
            at as *const u128
        };
        narrow(at.read_unaligned())
    }

    pub fn copy(&self) -> VaList {
        VaList { ..*self }
    }
}

/// From 128 bits to 64, rounded to the nearest.
pub fn narrow(q: u128) -> f64 {
    let sign = ((q >> 127) as u64) << 63;
    let exponent = (q >> 112) as i32 & 0x7fff;
    let part = q & ((1 << 112) - 1);
    if exponent == 0x7fff {
        return f64::from_bits(sign | 0x7ff << 52 | ((part != 0) as u64) << 51);
    }
    let e = exponent - 16383 + 1023;
    if exponent == 0 || e < -52 {
        return f64::from_bits(sign);
    }
    let (whole, shift) = if e > 0 { (part, 60) } else { (part | 1 << 112, 61 - e) };
    let (mut bits, rest, half) = ((whole >> shift) as u64, whole & ((1 << shift) - 1), 1u128 << (shift - 1));
    if e > 0 {
        if e >= 0x7ff {
            return f64::from_bits(sign | 0x7ff << 52);
        }
        bits |= (e as u64) << 52;
    }
    if rest > half || rest == half && bits & 1 != 0 {
        bits += 1;
    }
    f64::from_bits(sign | bits)
}

/// From 64 bits to 128, for what returns a `long double`.
pub fn widen(d: f64) -> u128 {
    let b = d.to_bits();
    let (sign, mut e, mut part) = (((b >> 63) as u128) << 127, (b >> 52 & 0x7ff) as i32, (b & ((1 << 52) - 1)) as u128);
    if e == 0x7ff {
        return sign | 0x7fff << 112 | part << 60;
    }
    if e == 0 {
        if part == 0 {
            return sign;
        }
        while part >> 52 == 0 {
            part <<= 1;
            e -= 1;
        }
        part &= (1 << 52) - 1;
        e += 1;
    }
    sign | ((e - 1023 + 16383) as u128) << 112 | part << 60
}

/// Makes `$name` from `$to`, a function that gets the eight registers for whole numbers and a list of what follows the first `$named`.
#[macro_export]
macro_rules! variadic {
    ($name:ident, $named:literal, $to:path) => {
        #[unsafe(naked)]
        pub unsafe extern "C" fn $name() {
            unsafe extern "C" fn call(registers: *const u64, list: *mut $crate::va::VaList) -> u64 {
                $to(&*(registers as *const [u64; 8]), &mut *list) as u64
            }
            std::arch::naked_asm!(
                "sub sp, sp, #240",
                "stp x29, x30, [sp, #224]",
                "add x29, sp, #224",
                "stp x0, x1, [sp]", "stp x2, x3, [sp, #16]", "stp x4, x5, [sp, #32]", "stp x6, x7, [sp, #48]",
                "stp q0, q1, [sp, #64]", "stp q2, q3, [sp, #96]", "stp q4, q5, [sp, #128]", "stp q6, q7, [sp, #160]",
                "add x9, sp, #240", "add x10, sp, #64", "stp x9, x10, [sp, #192]",
                "add x9, sp, #192", "str x9, [sp, #208]",
                "mov w9, #-{left}", "mov w10, #-128", "stp w9, w10, [sp, #216]",
                "mov x0, sp",
                "add x1, sp, #192",
                "bl {call}",
                "ldp x29, x30, [sp, #224]",
                "add sp, sp, #240",
                "ret",
                left = const (8 - $named) * 8,
                call = sym call,
            )
        }
    };
}

extern "C" {
    fn snprintf(to: *mut c_char, size: usize, format: *const c_char, ...) -> c_int;
}

/// Wide characters as UTF-8, which is what Android's multibyte text always is: as many as `most` bytes hold, none cut apart.
pub unsafe fn utf8(mut from: *const u32, most: usize) -> Vec<u8> {
    let mut out = vec![];
    while *from != 0 {
        let c = char::from_u32(*from).unwrap_or(char::REPLACEMENT_CHARACTER);
        if out.len() + c.len_utf8() > most {
            break;
        }
        out.extend_from_slice(c.encode_utf8(&mut [0; 4]).as_bytes());
        from = from.add(1);
    }
    out.push(0);
    out
}

/// What Android's `printf` makes of this.
pub unsafe fn format(format: *const c_char, list: &mut VaList) -> Vec<u8> {
    let f = CStr::from_ptr(format).to_bytes();
    let (mut out, mut i) = (Vec::with_capacity(f.len() + 64), 0);
    let first = list.copy();
    let e = *__error();
    while i < f.len() {
        if f[i] != b'%' {
            let n = f[i..].iter().position(|&c| c == b'%').unwrap_or(f.len() - i);
            out.extend_from_slice(&f[i..i + n]);
            i += n;
            continue;
        }
        i += 1;
        let digits = |i: &mut usize| {
            let from = *i;
            while f.get(*i).is_some_and(u8::is_ascii_digit) {
                *i += 1;
            }
            std::str::from_utf8(&f[from..*i]).unwrap().parse::<usize>().ok()
        };
        // `%2$s` names the argument; those before it are taken to be as wide as a register, as all but floating point is
        let (mut spec, back) = (vec![b'%'], i);
        if let Some(n) = digits(&mut i).filter(|_| f.get(i) == Some(&b'$')) {
            i += 1;
            *list = nth(f, &first, n);
        } else {
            i = back;
        }
        while f.get(i).is_some_and(|c| b"-+ #0'".contains(c)) {
            spec.push(f[i]);
            i += 1;
        }
        let mut precision = None;
        for point in [false, true] {
            if point {
                if f.get(i) != Some(&b'.') {
                    break;
                }
                i += 1;
                precision = Some(0);
            }
            let n = if f.get(i) == Some(&b'*') {
                i += 1;
                Some(list.word() as i32 as isize)
            } else {
                digits(&mut i).map(|n| n as isize)
            };
            match n {
                Some(n) if point && n < 0 => precision = None,
                Some(n) if point => precision = Some(n as usize),
                Some(n) => spec.extend_from_slice(n.to_string().as_bytes()), // a width below 0 brings the sign it needs
                None => {}
            }
        }
        if let Some(p) = precision {
            spec.extend_from_slice(format!(".{p}").as_bytes());
        }
        let from = i;
        while f.get(i).is_some_and(|c| b"hlLqjzt".contains(c)) {
            i += 1;
        }
        let size = &f[from..i];
        let Some(&kind) = f.get(i) else { break };
        i += 1;
        let mut put = |spec: &[u8], print: &dyn Fn(*mut c_char, usize, *const c_char) -> c_int| {
            let mut spec = spec.to_vec();
            spec.push(0);
            let mut small = [0u8; 128];
            let n = print(small.as_mut_ptr() as *mut c_char, small.len(), spec.as_ptr() as *const c_char).max(0) as usize;
            if n < small.len() {
                out.extend_from_slice(&small[..n]);
            } else {
                let mut large = vec![0u8; n + 1];
                print(large.as_mut_ptr() as *mut c_char, n + 1, spec.as_ptr() as *const c_char);
                out.extend_from_slice(&large[..n]);
            }
        };
        match kind {
            b'%' => out.push(b'%'),
            b'd' | b'i' | b'u' | b'x' | b'X' | b'o' | b'b' | b'B' => {
                let v = list.word();
                let signed = matches!(kind, b'd' | b'i');
                let v = match size {
                    b"" if signed => v as i32 as u64,
                    b"" => v as u32 as u64,
                    b"h" if signed => v as i16 as u64,
                    b"h" => v as u16 as u64,
                    b"hh" if signed => v as i8 as u64,
                    b"hh" => v as u8 as u64,
                    _ => v,
                };
                spec.extend_from_slice(b"ll");
                spec.push(kind);
                put(&spec, &|to, n, f| snprintf(to, n, f, v));
            }
            b'f' | b'F' | b'e' | b'E' | b'g' | b'G' | b'a' | b'A' => {
                let v = if size == b"L" { list.long_double() } else { list.double() };
                spec.push(kind);
                put(&spec, &|to, n, f| snprintf(to, n, f, v));
            }
            b'c' | b'C' if kind == b'C' || size == b"l" => {
                let text = utf8([list.word() as u32, 0].as_ptr(), 4);
                spec.push(b's');
                put(&spec, &|to, n, f| snprintf(to, n, f, text.as_ptr()));
            }
            b'c' => {
                let v = list.word() as c_int;
                spec.push(b'c');
                put(&spec, &|to, n, f| snprintf(to, n, f, v));
            }
            b's' | b'S' | b'm' => {
                let mut v: *const c_char = if kind == b'm' { crate::libc::errno::strerror(e) } else { list.pointer() };
                let narrow;
                if v.is_null() {
                    v = c"(null)".as_ptr();
                } else if kind == b'S' || size == b"l" && kind == b's' {
                    narrow = utf8(v as *const u32, precision.unwrap_or(usize::MAX));
                    v = narrow.as_ptr() as *const c_char;
                }
                if spec.len() == 1 {
                    out.extend_from_slice(CStr::from_ptr(v).to_bytes());
                } else {
                    spec.push(b's');
                    put(&spec, &|to, n, f| snprintf(to, n, f, v));
                }
            }
            b'p' => {
                let v: *const c_void = list.pointer();
                spec.push(b'p');
                put(&spec, &|to, n, f| snprintf(to, n, f, v));
            }
            b'n' => panic!("%n is not allowed on Android"),
            other => out.extend_from_slice(&[b'%', other]),
        }
    }
    out
}

/// The list as it is when argument `n` (from 1) is next. What kind the earlier ones are is in the format.
unsafe fn nth(f: &[u8], first: &VaList, n: usize) -> VaList {
    let mut list = first.copy();
    for k in 1..n {
        let wanted = format!("%{k}$").into_bytes();
        let kind = f.windows(wanted.len()).position(|w| w == wanted).and_then(|at| f[at + wanted.len()..].iter().find(|c| c.is_ascii_alphabetic() && !b"hlqjzt".contains(c)));
        if kind.is_some_and(|c| b"fFeEgGaA".contains(c)) {
            list.double();
        } else {
            list.word();
        }
    }
    list
}

/// Puts text where `snprintf` was told to, and says how long it is.
pub unsafe fn put(text: &[u8], to: *mut c_char, size: usize) -> c_int {
    if size > 0 {
        let n = text.len().min(size - 1);
        std::ptr::copy_nonoverlapping(text.as_ptr(), to as *mut u8, n);
        *to.add(n) = 0;
    }
    text.len() as c_int
}

/// The places that `scanf` fills: all its arguments are addresses. The second says which of them take a `long double`.
pub unsafe fn places(format: &[u8], list: &mut VaList) -> ([*mut c_void; 24], u32) {
    let (f, mut all, mut long, mut n, mut i) = (format, [std::ptr::null_mut(); 24], 0, 0, 0);
    while i < f.len() {
        if f[i] != b'%' {
            i += 1;
            continue;
        }
        i += 1;
        let skipped = f.get(i) == Some(&b'*');
        while f.get(i).is_some_and(|&c| c == b'*' || c.is_ascii_digit()) {
            i += 1;
        }
        let mut wide = false;
        while f.get(i).is_some_and(|c| b"hlLqjztm".contains(c)) {
            wide |= f[i] == b'L';
            i += 1;
        }
        let Some(&kind) = f.get(i) else { break };
        i += 1;
        if kind == b'[' {
            // a set may begin with `]`, which does not end it
            i += (f.get(i) == Some(&b'^')) as usize;
            i += 1;
            while i < f.len() && f[i] != b']' {
                i += 1;
            }
            i += 1;
        }
        if kind != b'%' && !skipped && n < all.len() {
            all[n] = list.pointer();
            long |= ((wide && b"aAeEfFgG".contains(&kind)) as u32) << n;
            n += 1;
        }
    }
    (all, long)
}
