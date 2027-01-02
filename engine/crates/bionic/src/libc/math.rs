//! Mathematics that differs: `long double` has 128 bits on Android and 64 on macOS, so those functions work with 64; a few numbers and the
//! state of the processor's arithmetic are passed differently; and some old functions are not on macOS.
// Rust passes a vector register as C passes a `long double`, and two as it passes `complex long double`; the lint only knows that the
// type is not one of C's.
#![allow(improper_ctypes_definitions)]
use super::Table;
use crate::mac::*;
use crate::{table, va};
use std::arch::aarch64::uint8x16_t;
use std::arch::asm;

/// A `long double`, which travels in a vector register.
type Long = uint8x16_t;

fn narrow(x: Long) -> f64 {
    va::narrow(unsafe { std::mem::transmute::<Long, u128>(x) })
}
fn widen(x: f64) -> Long {
    unsafe { std::mem::transmute::<u128, Long>(va::widen(x)) }
}

/// `complex long double`: two vector registers.
#[repr(C)]
#[derive(Clone, Copy)]
struct LongComplex(Long, Long);

#[repr(C)]
#[derive(Clone, Copy)]
struct Complex(f64, f64);

fn complex(z: LongComplex) -> Complex {
    Complex(narrow(z.0), narrow(z.1))
}
fn long_complex(z: Complex) -> LongComplex {
    LongComplex(widen(z.0), widen(z.1))
}

macro_rules! long {
    ($($name:ident = $of:ident($($a:ident),*);)*) => {$(
        unsafe extern "C" fn $name($($a: Long),*) -> Long {
            extern "C" {
                fn $of($($a: f64),*) -> f64;
            }
            widen($of($(narrow($a)),*))
        }
    )*};
}

long! {
    acosl = acos(x); acoshl = acosh(x); asinl = asin(x); asinhl = asinh(x); atanl = atan(x); atanhl = atanh(x); cbrtl = cbrt(x);
    ceill = ceil(x); cosl = cos(x); coshl = cosh(x); erfl = erf(x); erfcl = erfc(x); expl = exp(x); exp2l = exp2(x); expm1l = expm1(x);
    fabsl = fabs(x); floorl = floor(x); lgammal = lgamma(x); logl = log(x); log10l = log10(x); log1pl = log1p(x); log2l = log2(x);
    logbl = logb(x); rintl = rint(x); roundl = round(x); sinl = sin(x); sinhl = sinh(x); sqrtl = sqrt(x); tanl = tan(x); tanhl = tanh(x);
    tgammal = tgamma(x); truncl = trunc(x); nearbyintl = nearbyint(x);
    atan2l = atan2(x, y); copysignl = copysign(x, y); fdiml = fdim(x, y); fmaxl = fmax(x, y); fminl = fmin(x, y); fmodl = fmod(x, y);
    hypotl = hypot(x, y); nextafterl = nextafter(x, y); powl = pow(x, y); remainderl = remainder(x, y); fmal = fma(x, y, z);
}

macro_rules! long_to_complex {
    ($($name:ident = $of:ident;)*) => {$(
        unsafe extern "C" fn $name(z: LongComplex) -> LongComplex {
            extern "C" {
                fn $of(z: Complex) -> Complex;
            }
            long_complex($of(complex(z)))
        }
    )*};
}

long_to_complex! {
    cacosl = cacos; cacoshl = cacosh; casinl = casin; casinhl = casinh; catanl = catan; catanhl = catanh; ccosl = ccos; ccoshl = ccosh;
    cexpl = cexp; clogl = clog; conjl = conj; cprojl = cproj; csinl = csin; csinhl = csinh; csqrtl = csqrt; ctanl = ctan; ctanhl = ctanh;
}

extern "C" {
    fn cpow(a: Complex, b: Complex) -> Complex;
    fn cabs(z: Complex) -> f64;
    fn carg(z: Complex) -> f64;
    fn frexp(x: f64, e: *mut c_int) -> f64;
    fn ldexp(x: f64, e: c_int) -> f64;
    fn scalbn(x: f64, e: c_int) -> f64;
    fn scalbln(x: f64, e: c_long) -> f64;
    fn modf(x: f64, whole: *mut f64) -> f64;
    fn remquo(x: f64, y: f64, q: *mut c_int) -> f64;
    fn lgamma_r(x: f64, sign: *mut c_int) -> f64;
    fn lgammaf_r(x: f32, sign: *mut c_int) -> f32;
    fn lrint(x: f64) -> c_long;
    fn lround(x: f64) -> c_long;
    fn nan(tag: *const c_char) -> f64;
    fn nextafter(x: f64, y: f64) -> f64;
    fn nextafterf(x: f32, y: f32) -> f32;
    fn strtod(s: *const c_char, end: *mut *const c_char) -> f64;
    fn wcstod(s: *const u32, end: *mut *const u32) -> f64;
    fn __sincos(x: f64, s: *mut f64, c: *mut f64);
    fn __sincosf(x: f32, s: *mut f32, c: *mut f32);
    fn j0(x: f64) -> f64;
    fn j1(x: f64) -> f64;
    fn jn(n: c_int, x: f64) -> f64;
    fn y0(x: f64) -> f64;
    fn y1(x: f64) -> f64;
    fn yn(n: c_int, x: f64) -> f64;
    fn lgamma(x: f64) -> f64;
    fn lgammaf(x: f32) -> f32;
    fn remainder(x: f64, y: f64) -> f64;
    fn remainderf(x: f32, y: f32) -> f32;
    fn logb(x: f64) -> f64;
    fn logbf(x: f32) -> f32;
}

unsafe extern "C" fn cpowl(a: LongComplex, b: LongComplex) -> LongComplex {
    long_complex(cpow(complex(a), complex(b)))
}
unsafe extern "C" fn cabsl(z: LongComplex) -> Long {
    widen(cabs(complex(z)))
}
unsafe extern "C" fn cargl(z: LongComplex) -> Long {
    widen(carg(complex(z)))
}
unsafe extern "C" fn creall(z: LongComplex) -> Long {
    z.0
}
unsafe extern "C" fn cimagl(z: LongComplex) -> Long {
    z.1
}
unsafe extern "C" fn frexpl(x: Long, e: *mut c_int) -> Long {
    widen(frexp(narrow(x), e))
}
unsafe extern "C" fn ldexpl(x: Long, e: c_int) -> Long {
    widen(ldexp(narrow(x), e))
}
unsafe extern "C" fn scalbnl(x: Long, e: c_int) -> Long {
    widen(scalbn(narrow(x), e))
}
unsafe extern "C" fn scalblnl(x: Long, e: c_long) -> Long {
    widen(scalbln(narrow(x), e))
}
unsafe extern "C" fn modfl(x: Long, whole: *mut Long) -> Long {
    let mut w = 0.0;
    let part = modf(narrow(x), &mut w);
    *whole = widen(w);
    widen(part)
}
unsafe extern "C" fn remquol(x: Long, y: Long, q: *mut c_int) -> Long {
    widen(remquo(narrow(x), narrow(y), q))
}
unsafe extern "C" fn lgammal_r(x: Long, sign: *mut c_int) -> Long {
    widen(lgamma_r(narrow(x), sign))
}
unsafe extern "C" fn significandl(x: Long) -> Long {
    widen(significand(narrow(x)))
}
unsafe extern "C" fn sincosl(x: Long, s: *mut Long, c: *mut Long) {
    let (mut a, mut b) = (0.0, 0.0);
    __sincos(narrow(x), &mut a, &mut b);
    *s = widen(a);
    *c = widen(b);
}
unsafe extern "C" fn lrintl(x: Long) -> c_long {
    lrint(narrow(x))
}
unsafe extern "C" fn lroundl(x: Long) -> c_long {
    lround(narrow(x))
}
unsafe extern "C" fn nanl(tag: *const c_char) -> Long {
    widen(nan(tag))
}
unsafe extern "C" fn nexttoward(x: f64, y: Long) -> f64 {
    nextafter(x, narrow(y))
}
unsafe extern "C" fn nexttowardf(x: f32, y: Long) -> f32 {
    let y = narrow(y);
    if x as f64 == y {
        y as f32
    } else {
        nextafterf(x, if y > x as f64 { f32::INFINITY } else { f32::NEG_INFINITY })
    }
}
unsafe extern "C" fn nexttowardl(x: Long, y: Long) -> Long {
    widen(nextafter(narrow(x), narrow(y)))
}
unsafe extern "C" fn strtold(s: *const c_char, end: *mut *const c_char) -> Long {
    widen(strtod(s, end))
}
unsafe extern "C" fn strtold_l(s: *const c_char, end: *mut *const c_char, _locale: usize) -> Long {
    strtold(s, end)
}
unsafe extern "C" fn wcstold(s: *const u32, end: *mut *const u32) -> Long {
    widen(wcstod(s, end))
}
unsafe extern "C" fn wcstold_l(s: *const u32, end: *mut *const u32, _locale: usize) -> Long {
    wcstold(s, end)
}

// ---- kinds of numbers: Android's are infinite 1, not a number 2, normal 4, below normal 8, zero 16

fn class(x: f64) -> c_int {
    use std::num::FpCategory::*;
    match x.classify() {
        Infinite => 1,
        Nan => 2,
        Normal => 4,
        Subnormal => 8,
        Zero => 16,
    }
}
unsafe extern "C" fn fpclassify(x: f64) -> c_int {
    class(x)
}
unsafe extern "C" fn fpclassifyf(x: f32) -> c_int {
    use std::num::FpCategory::Subnormal;
    if x.classify() == Subnormal {
        8
    } else {
        class(x as f64)
    }
}
unsafe extern "C" fn fpclassifyl(x: Long) -> c_int {
    class(narrow(x))
}

/// `isinf`, `isinff` and `isinfl` and the like.
macro_rules! ask {
    ($d:ident $f:ident $l:ident |$x:ident| $holds:expr) => {
        unsafe extern "C" fn $d($x: f64) -> c_int {
            $holds as c_int
        }
        unsafe extern "C" fn $f($x: f32) -> c_int {
            $holds as c_int
        }
        unsafe extern "C" fn $l(x: Long) -> c_int {
            let $x = narrow(x);
            $holds as c_int
        }
    };
}
ask!(isinf isinff isinfl |x| x.is_infinite());
ask!(isnan isnanf isnanl |x| x.is_nan());
ask!(isfinite isfinitef isfinitel |x| x.is_finite());
ask!(isnormal isnormalf isnormall |x| x.is_normal());
ask!(signbit signbitf signbitl |x| x.is_sign_negative());

/// The exponent, with Android's answers for zero and for what is no number.
macro_rules! ilogb {
    ($name:ident, $t:ty, $logb:ident) => {
        unsafe extern "C" fn $name(x: $t) -> c_int {
            if x == 0.0 {
                -c_int::MAX
            } else if !x.is_finite() {
                c_int::MAX
            } else {
                $logb(x) as c_int
            }
        }
    };
}
ilogb!(ilogb, f64, logb);
ilogb!(ilogbf, f32, logbf);
unsafe extern "C" fn ilogbl(x: Long) -> c_int {
    ilogb(narrow(x))
}

// ---- old functions

unsafe extern "C" fn sincos(x: f64, s: *mut f64, c: *mut f64) {
    __sincos(x, s, c)
}
unsafe extern "C" fn sincosf(x: f32, s: *mut f32, c: *mut f32) {
    __sincosf(x, s, c)
}
unsafe extern "C" fn drem(x: f64, y: f64) -> f64 {
    remainder(x, y)
}
unsafe extern "C" fn dremf(x: f32, y: f32) -> f32 {
    remainderf(x, y)
}
unsafe extern "C" fn significand(x: f64) -> f64 {
    scalbn(x, -ilogb(x))
}
unsafe extern "C" fn significandf(x: f32) -> f32 {
    significand(x as f64) as f32
}
unsafe extern "C" fn scalb(x: f64, n: f64) -> f64 {
    scalbn(x, n as c_int)
}
unsafe extern "C" fn scalbf(x: f32, n: f32) -> f32 {
    scalbn(x as f64, n as c_int) as f32
}
unsafe extern "C" fn finite(x: f64) -> c_int {
    x.is_finite() as c_int
}
unsafe extern "C" fn finitef(x: f32) -> c_int {
    x.is_finite() as c_int
}
unsafe extern "C" fn gamma(x: f64) -> f64 {
    lgamma(x)
}
unsafe extern "C" fn gammaf(x: f32) -> f32 {
    lgammaf(x)
}
unsafe extern "C" fn gamma_r(x: f64, sign: *mut c_int) -> f64 {
    lgamma_r(x, sign)
}
unsafe extern "C" fn gammaf_r(x: f32, sign: *mut c_int) -> f32 {
    lgammaf_r(x, sign)
}
unsafe extern "C" fn j0f(x: f32) -> f32 {
    j0(x as f64) as f32
}
unsafe extern "C" fn j1f(x: f32) -> f32 {
    j1(x as f64) as f32
}
unsafe extern "C" fn jnf(n: c_int, x: f32) -> f32 {
    jn(n, x as f64) as f32
}
unsafe extern "C" fn y0f(x: f32) -> f32 {
    y0(x as f64) as f32
}
unsafe extern "C" fn y1f(x: f32) -> f32 {
    y1(x as f64) as f32
}
unsafe extern "C" fn ynf(n: c_int, x: f32) -> f32 {
    yn(n, x as f64) as f32
}

// ---- the state of the arithmetic: Android's `fenv_t` is the control and the status register in this order, 32 bits each

const ROUNDING: u64 = 0xc0_0000;

fn status() -> u64 {
    let v;
    unsafe { asm!("mrs {}, fpsr", out(reg) v) };
    v
}
fn set_status(v: u64) {
    unsafe { asm!("msr fpsr, {}", in(reg) v) };
}
fn control() -> u64 {
    let v;
    unsafe { asm!("mrs {}, fpcr", out(reg) v) };
    v
}
fn set_control(v: u64) {
    unsafe { asm!("msr fpcr, {}", in(reg) v) };
}

unsafe extern "C" fn feclearexcept(which: c_int) -> c_int {
    set_status(status() & !(which as u64 & 0x1f));
    0
}
unsafe extern "C" fn feraiseexcept(which: c_int) -> c_int {
    set_status(status() | which as u64 & 0x1f);
    0
}
unsafe extern "C" fn fetestexcept(which: c_int) -> c_int {
    (status() & which as u64 & 0x1f) as c_int
}
unsafe extern "C" fn fegetexceptflag(flags: *mut u32, which: c_int) -> c_int {
    *flags = fetestexcept(which) as u32;
    0
}
unsafe extern "C" fn fesetexceptflag(flags: *const u32, which: c_int) -> c_int {
    let which = which as u64 & 0x1f;
    set_status(status() & !which | *flags as u64 & which);
    0
}
unsafe extern "C" fn fegetround() -> c_int {
    (control() & ROUNDING) as c_int
}
unsafe extern "C" fn fesetround(how: c_int) -> c_int {
    if how as u64 & !ROUNDING != 0 {
        return -1;
    }
    set_control(control() & !ROUNDING | how as u64);
    0
}
unsafe extern "C" fn fegetenv(to: *mut [u32; 2]) -> c_int {
    *to = [control() as u32, status() as u32];
    0
}
unsafe extern "C" fn fesetenv(from: *const [u32; 2]) -> c_int {
    let [c, s] = *from;
    set_control(c as u64);
    set_status(s as u64);
    0
}
unsafe extern "C" fn feholdexcept(to: *mut [u32; 2]) -> c_int {
    fegetenv(to);
    set_status(0);
    0
}
unsafe extern "C" fn feupdateenv(from: *const [u32; 2]) -> c_int {
    let raised = status();
    fesetenv(from);
    feraiseexcept(raised as c_int);
    0
}
/// Arm processors do not trap on these.
unsafe extern "C" fn feenableexcept(_which: c_int) -> c_int {
    -1
}
unsafe extern "C" fn fedisableexcept(_which: c_int) -> c_int {
    0
}
unsafe extern "C" fn fegetexcept() -> c_int {
    0
}

static DEFAULT_ENVIRONMENT: [u32; 2] = [0; 2];

pub fn table() -> Table {
    let mut all = table! {
        "acosl" => acosl, "acoshl" => acoshl, "asinl" => asinl, "asinhl" => asinhl, "atanl" => atanl, "atanhl" => atanhl, "cbrtl" => cbrtl,
        "ceill" => ceill, "cosl" => cosl, "coshl" => coshl, "erfl" => erfl, "erfcl" => erfcl, "expl" => expl, "exp2l" => exp2l,
        "expm1l" => expm1l, "fabsl" => fabsl, "floorl" => floorl, "lgammal" => lgammal, "logl" => logl, "log10l" => log10l,
        "log1pl" => log1pl, "log2l" => log2l, "logbl" => logbl, "rintl" => rintl, "roundl" => roundl, "sinl" => sinl, "sinhl" => sinhl,
        "sqrtl" => sqrtl, "tanl" => tanl, "tanhl" => tanhl, "tgammal" => tgammal, "truncl" => truncl, "nearbyintl" => nearbyintl,
        "atan2l" => atan2l, "copysignl" => copysignl, "fdiml" => fdiml, "fmaxl" => fmaxl, "fminl" => fminl, "fmodl" => fmodl,
        "hypotl" => hypotl, "nextafterl" => nextafterl, "powl" => powl, "remainderl" => remainderl, "fmal" => fmal,
        "cacosl" => cacosl, "cacoshl" => cacoshl, "casinl" => casinl, "casinhl" => casinhl, "catanl" => catanl, "catanhl" => catanhl,
        "ccosl" => ccosl, "ccoshl" => ccoshl, "cexpl" => cexpl, "clogl" => clogl, "conjl" => conjl, "cprojl" => cprojl, "csinl" => csinl,
        "csinhl" => csinhl, "csqrtl" => csqrtl, "ctanl" => ctanl, "ctanhl" => ctanhl, "cpowl" => cpowl, "cabsl" => cabsl, "cargl" => cargl,
        "creall" => creall, "cimagl" => cimagl,
        "frexpl" => frexpl, "ldexpl" => ldexpl, "scalbnl" => scalbnl, "scalblnl" => scalblnl, "modfl" => modfl, "remquol" => remquol,
        "lgammal_r" => lgammal_r, "significandl" => significandl, "sincosl" => sincosl, "lrintl" => lrintl, "llrintl" => lrintl,
        "lroundl" => lroundl, "llroundl" => lroundl, "nanl" => nanl, "nexttoward" => nexttoward, "nexttowardf" => nexttowardf,
        "nexttowardl" => nexttowardl, "strtold" => strtold, "strtold_l" => strtold_l, "wcstold" => wcstold, "wcstold_l" => wcstold_l,
        "__fpclassify" => fpclassify, "__fpclassifyd" => fpclassify, "__fpclassifyf" => fpclassifyf, "__fpclassifyl" => fpclassifyl,
        "isinf" => isinf, "__isinf" => isinf, "isinff" => isinff, "__isinff" => isinff, "isinfl" => isinfl, "__isinfl" => isinfl,
        "isnan" => isnan, "__isnan" => isnan, "isnanf" => isnanf, "__isnanf" => isnanf, "isnanl" => isnanl, "__isnanl" => isnanl,
        "isfinite" => isfinite, "__isfinite" => isfinite, "isfinitef" => isfinitef, "__isfinitef" => isfinitef, "isfinitel" => isfinitel,
        "__isfinitel" => isfinitel, "isnormal" => isnormal, "__isnormal" => isnormal, "isnormalf" => isnormalf,
        "__isnormalf" => isnormalf, "isnormall" => isnormall, "__isnormall" => isnormall, "__signbit" => signbit,
        "__signbitf" => signbitf, "__signbitl" => signbitl, "ilogb" => ilogb, "ilogbf" => ilogbf, "ilogbl" => ilogbl,
        "sincos" => sincos, "sincosf" => sincosf, "drem" => drem, "dremf" => dremf, "significand" => significand,
        "significandf" => significandf, "scalb" => scalb, "scalbf" => scalbf, "finite" => finite, "finitef" => finitef, "gamma" => gamma,
        "gammaf" => gammaf, "gamma_r" => gamma_r, "gammaf_r" => gammaf_r, "j0f" => j0f, "j1f" => j1f, "jnf" => jnf, "y0f" => y0f,
        "y1f" => y1f, "ynf" => ynf,
        "feclearexcept" => feclearexcept, "feraiseexcept" => feraiseexcept, "fetestexcept" => fetestexcept,
        "fegetexceptflag" => fegetexceptflag, "fesetexceptflag" => fesetexceptflag, "fegetround" => fegetround,
        "fesetround" => fesetround, "fegetenv" => fegetenv, "fesetenv" => fesetenv, "feholdexcept" => feholdexcept,
        "feupdateenv" => feupdateenv, "feenableexcept" => feenableexcept, "fedisableexcept" => fedisableexcept,
        "fegetexcept" => fegetexcept,
    };
    all.push(("__fe_dfl_env", &DEFAULT_ENVIRONMENT as *const _ as usize));
    all
}
