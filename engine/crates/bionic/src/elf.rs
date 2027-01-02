//! The parts of an ELF file that are used once it is in memory.
use std::ffi::{c_char, CStr};

#[repr(C)]
#[derive(Clone, Copy)]
pub struct Header {
    pub ident: [u8; 16],
    pub kind: u16,
    pub machine: u16,
    pub version: u32,
    pub entry: u64,
    pub phoff: u64,
    pub shoff: u64,
    pub flags: u32,
    pub ehsize: u16,
    pub phentsize: u16,
    pub phnum: u16,
    pub shentsize: u16,
    pub shnum: u16,
    pub shstrndx: u16,
}

#[repr(C)]
#[derive(Clone, Copy, Debug)]
pub struct Segment {
    pub kind: u32,
    pub flags: u32,
    pub offset: u64,
    pub vaddr: u64,
    pub paddr: u64,
    pub filesz: u64,
    pub memsz: u64,
    pub align: u64,
}

#[repr(C)]
pub struct Symbol {
    pub name: u32,
    pub info: u8,
    pub other: u8,
    pub section: u16,
    pub value: u64,
    pub size: u64,
}

#[repr(C)]
#[derive(Clone, Copy)]
pub struct Rela {
    pub offset: u64,
    pub info: u64,
    pub addend: i64,
}

pub const PT_LOAD: u32 = 1;
pub const PT_DYNAMIC: u32 = 2;
pub const PT_TLS: u32 = 7;
pub const PT_GNU_RELRO: u32 = 0x6474_e552;
pub const PF_X: u32 = 1;
pub const PF_W: u32 = 2;

pub const STB_WEAK: u8 = 2;
pub const STT_TLS: u8 = 6;
pub const STT_GNU_IFUNC: u8 = 10;

/// What the dynamic section says, as addresses in memory.
#[derive(Default)]
pub struct Dynamic {
    pub symtab: usize,
    pub strtab: usize,
    pub gnu_hash: usize,
    pub hash: usize,
    pub rela: (usize, usize),
    pub plt: (usize, usize),
    pub relr: (usize, usize),
    pub packed: (usize, usize),
    pub init: usize,
    pub init_array: (usize, usize),
    pub fini: usize,
    pub fini_array: (usize, usize),
    pub versym: usize,
    pub soname: Option<u64>,
    pub needed: Vec<u64>,
    pub textrel: bool,
}

impl Dynamic {
    pub unsafe fn read(mut at: *const (i64, u64), base: usize) -> Self {
        let mut d = Self::default();
        loop {
            let (tag, value) = *at;
            let address = base.wrapping_add(value as usize);
            match tag {
                0 => return d,
                1 => d.needed.push(value),
                2 => d.plt.1 = value as usize,
                4 => d.hash = address,
                5 => d.strtab = address,
                6 => d.symtab = address,
                7 => d.rela.0 = address,
                8 => d.rela.1 = value as usize,
                12 => d.init = address,
                13 => d.fini = address,
                14 => d.soname = Some(value),
                22 => d.textrel = true,
                23 => d.plt.0 = address,
                25 => d.init_array.0 = address,
                26 => d.fini_array.0 = address,
                27 => d.init_array.1 = value as usize,
                28 => d.fini_array.1 = value as usize,
                30 => d.textrel |= value & 4 != 0,
                35 | 0x6fff_e001 => d.relr.1 = value as usize,
                36 | 0x6fff_e000 => d.relr.0 = address,
                0x6000_0011 => d.packed.0 = address,
                0x6000_0012 => d.packed.1 = value as usize,
                0x6fff_fef5 => d.gnu_hash = address,
                0x6fff_fff0 => d.versym = address,
                _ => {}
            }
            at = at.add(1);
        }
    }

    pub unsafe fn string(&self, at: u64) -> &'static CStr {
        CStr::from_ptr((self.strtab + at as usize) as *const c_char)
    }

    pub unsafe fn symbol(&self, index: usize) -> &'static Symbol {
        &*(self.symtab as *const Symbol).add(index)
    }

    /// The symbol of that name which this file itself defines.
    pub unsafe fn find(&self, name: &CStr) -> Option<&'static Symbol> {
        let is = |i: usize| {
            let s = self.symbol(i);
            // The upper bit of a version marks one that newer code is not to use; without a wish for a version it is skipped
            let hidden = self.versym != 0 && *(self.versym as *const u16).add(i) & 0x8000 != 0;
            (s.section != 0 && !hidden && self.string(s.name as u64) == name).then_some(s)
        };
        if self.gnu_hash != 0 {
            let t = self.gnu_hash as *const u32;
            let (buckets, first, words, shift) = (*t, *t.add(1), *t.add(2), *t.add(3));
            let h = name.to_bytes().iter().fold(5381u32, |h, &c| h.wrapping_mul(33).wrapping_add(c as u32));
            let bloom = t.add(4) as *const u64;
            let word = *bloom.add((h as usize / 64) & (words as usize - 1));
            if word >> (h % 64) & word >> ((h >> shift) % 64) & 1 == 0 || buckets == 0 {
                return None;
            }
            let bucket = bloom.add(words as usize) as *const u32;
            let chain = bucket.add(buckets as usize);
            let mut i = *bucket.add((h % buckets) as usize);
            if i < first {
                return None;
            }
            loop {
                let c = *chain.add((i - first) as usize);
                if c | 1 == h | 1 {
                    if let Some(s) = is(i as usize) {
                        return Some(s);
                    }
                }
                if c & 1 != 0 {
                    return None;
                }
                i += 1;
            }
        }
        if self.hash != 0 {
            let t = self.hash as *const u32;
            let h = name.to_bytes().iter().fold(0u32, |h, &c| {
                let h = (h << 4).wrapping_add(c as u32);
                let g = h & 0xf000_0000;
                (h ^ g >> 24) & !g
            });
            let mut i = *t.add(2 + (h % *t) as usize);
            while i != 0 {
                if let Some(s) = is(i as usize) {
                    return Some(s);
                }
                i = *t.add((2 + *t + i) as usize);
            }
        }
        None
    }

    /// How many symbols there are, which only the hash tables tell.
    pub unsafe fn symbols(&self) -> usize {
        if self.hash != 0 {
            return *(self.hash as *const u32).add(1) as usize;
        }
        if self.gnu_hash == 0 {
            return 0;
        }
        let t = self.gnu_hash as *const u32;
        let (buckets, first, words) = (*t as usize, *t.add(1), *t.add(2) as usize);
        let bucket = t.add(4 + 2 * words);
        let last = (0..buckets).map(|i| *bucket.add(i)).max().unwrap_or(0);
        if last < first {
            return first as usize;
        }
        let chain = bucket.add(buckets);
        let mut i = last;
        while *chain.add((i - first) as usize) & 1 == 0 {
            i += 1;
        }
        i as usize + 1
    }
}

/// The relocations of a file, in whichever of the four ways they are written down.
pub unsafe fn relocations(d: &Dynamic, base: usize, mut each: impl FnMut(Rela)) {
    const RELATIVE: u64 = 1027;
    let mut at = 0usize;
    for i in 0..d.relr.1 / 8 {
        let e = *(d.relr.0 as *const u64).add(i);
        let mut one = |offset: usize| each(Rela { offset: offset as u64, info: RELATIVE, addend: *((base + offset) as *const i64) });
        if e & 1 == 0 {
            one(e as usize);
            at = e as usize + 8;
        } else {
            (0..63).filter(|b| e >> (b + 1) & 1 != 0).for_each(|b| one(at + 8 * b));
            at += 63 * 8;
        }
    }
    if d.packed.1 > 4 {
        packed(std::slice::from_raw_parts((d.packed.0 + 4) as *const u8, d.packed.1 - 4), &mut each); // after "APS2"
    }
    for (table, size) in [d.rela, d.plt] {
        for i in 0..size / size_of::<Rela>() {
            each(*(table as *const Rela).add(i));
        }
    }
}

/// Android's own form: numbers of variable length, with what neighbours share written once.
fn packed(bytes: &[u8], each: &mut impl FnMut(Rela)) {
    let mut at = 0;
    let mut number = || {
        let (mut v, mut shift) = (0i64, 0);
        loop {
            let b = bytes[at];
            at += 1;
            v |= ((b & 127) as i64) << shift;
            shift += 7;
            if b & 128 == 0 {
                return if shift < 64 && b & 64 != 0 { v | -1 << shift } else { v };
            }
        }
    };
    const SAME_INFO: i64 = 1;
    const SAME_STEP: i64 = 2;
    const SAME_ADDEND: i64 = 4;
    const HAS_ADDEND: i64 = 8;
    let (mut left, mut r) = (number(), Rela { offset: number() as u64, info: 0, addend: 0 });
    while left > 0 {
        let (size, flags) = (number(), number());
        let step = if flags & SAME_STEP != 0 { number() } else { 0 };
        if flags & SAME_INFO != 0 {
            r.info = number() as u64;
        }
        if flags & HAS_ADDEND == 0 {
            r.addend = 0;
        } else if flags & SAME_ADDEND != 0 {
            r.addend += number();
        }
        for _ in 0..size {
            r.offset = r.offset.wrapping_add(if flags & SAME_STEP != 0 { step } else { number() } as u64);
            if flags & SAME_INFO == 0 {
                r.info = number() as u64;
            }
            if flags & HAS_ADDEND != 0 && flags & SAME_ADDEND == 0 {
                r.addend += number();
            }
            each(r);
        }
        left -= size;
    }
}
