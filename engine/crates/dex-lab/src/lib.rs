//! Experimental, deliberately limited DEX execution. This is not ART or an APK loader.
//! Format reference: https://source.android.com/docs/core/runtime/dex-format
//! Bytecode reference: https://source.android.com/docs/core/runtime/dalvik-bytecode
#![forbid(unsafe_code)]

#[derive(Debug, PartialEq, Eq)]
pub enum Error {
    Invalid(&'static str),
    Unsupported(&'static str, u32),
    NotFound,
    DivisionByZero,
    BudgetExceeded,
}
type Result<T> = std::result::Result<T, Error>;

fn span(bytes: &[u8], off: usize, len: usize) -> Result<&[u8]> {
    off.checked_add(len)
        .and_then(|end| bytes.get(off..end))
        .ok_or(Error::Invalid("out of bounds"))
}
fn u16_at(bytes: &[u8], off: usize) -> Result<u16> {
    let b = span(bytes, off, 2)?;
    Ok(u16::from_le_bytes([b[0], b[1]]))
}
fn u32_at(bytes: &[u8], off: usize) -> Result<u32> {
    let b = span(bytes, off, 4)?;
    Ok(u32::from_le_bytes([b[0], b[1], b[2], b[3]]))
}
fn uleb(bytes: &[u8], cursor: &mut usize) -> Result<u32> {
    let mut result = 0;
    for shift in [0, 7, 14, 21, 28] {
        let byte = *bytes
            .get(*cursor)
            .ok_or(Error::Invalid("truncated LEB128"))?;
        *cursor += 1;
        if shift == 28 && byte > 15 {
            return Err(Error::Invalid("LEB128 overflow"));
        }
        result |= u32::from(byte & 0x7f) << shift;
        if byte & 0x80 == 0 {
            return Ok(result);
        }
    }
    Err(Error::Invalid("LEB128 overflow"))
}

#[derive(Clone, Copy)]
struct Table {
    count: usize,
    offset: usize,
    width: usize,
}
impl Table {
    fn new(bytes: &[u8], header: usize, width: usize) -> Result<Self> {
        let count = u32_at(bytes, header)? as usize;
        let offset = u32_at(bytes, header + 4)? as usize;
        if count == 0 {
            if offset != 0 {
                return Err(Error::Invalid("empty table offset"));
            }
        } else {
            if offset < 112 || !offset.is_multiple_of(4) {
                return Err(Error::Invalid("table alignment"));
            }
            let size = count
                .checked_mul(width)
                .ok_or(Error::Invalid("table size"))?;
            span(bytes, offset, size)?;
        }
        Ok(Self {
            count,
            offset,
            width,
        })
    }
    fn item(self, index: usize) -> Result<usize> {
        if index >= self.count {
            return Err(Error::Invalid("table index"));
        }
        Ok(self.offset + index * self.width)
    }
}

/// A bounded reader for conventional little-endian, single DEX files (035–040).
/// Validates header, Adler-32 and fixed table bounds; this is not the Android verifier.
pub struct Dex<'a> {
    bytes: &'a [u8],
    data_off: usize,
    strings: Table,
    types: Table,
    protos: Table,
    methods: Table,
    classes: Table,
}
impl<'a> Dex<'a> {
    pub fn parse(bytes: &'a [u8]) -> Result<Self> {
        let magic = span(bytes, 0, 8)?;
        if &magic[..4] != b"dex\n" || magic[7] != 0 {
            return Err(Error::Invalid("DEX magic"));
        }
        if !matches!(&magic[4..7], b"035" | b"037" | b"038" | b"039" | b"040") {
            return Err(Error::Unsupported("DEX version", 0));
        }
        if u32_at(bytes, 32)? as usize != bytes.len() || u32_at(bytes, 36)? != 112 {
            return Err(Error::Invalid("DEX size"));
        }
        if u32_at(bytes, 40)? != 0x12345678 {
            return Err(Error::Unsupported("DEX endian", 0));
        }
        let (mut a, mut b) = (1u32, 0u32);
        for &byte in span(bytes, 12, bytes.len() - 12)? {
            a = (a + u32::from(byte)) % 65521;
            b = (b + a) % 65521;
        }
        if u32_at(bytes, 8)? != (b << 16) | a {
            return Err(Error::Invalid("DEX checksum"));
        }
        let data_size = u32_at(bytes, 104)? as usize;
        let data_off = u32_at(bytes, 108)? as usize;
        if data_off < 112
            || !data_off.is_multiple_of(4)
            || data_off.checked_add(data_size) != Some(bytes.len())
        {
            return Err(Error::Invalid("data section"));
        }
        let map = u32_at(bytes, 52)? as usize;
        if map < data_off || !map.is_multiple_of(4) {
            return Err(Error::Invalid("map offset"));
        }
        let entries = u32_at(bytes, map)? as usize;
        span(
            bytes,
            map + 4,
            entries.checked_mul(12).ok_or(Error::Invalid("map size"))?,
        )?;
        let strings = Table::new(bytes, 56, 4)?;
        let types = Table::new(bytes, 64, 4)?;
        let protos = Table::new(bytes, 72, 12)?;
        let fields = Table::new(bytes, 80, 8)?;
        let methods = Table::new(bytes, 88, 8)?;
        let classes = Table::new(bytes, 96, 32)?;
        let mut end = 112usize;
        for table in [strings, types, protos, fields, methods, classes] {
            if table.count != 0 {
                if table.offset < end {
                    return Err(Error::Invalid("overlapping tables"));
                }
                end = table.offset + table.count * table.width;
                if end > data_off {
                    return Err(Error::Invalid("table in data"));
                }
            }
        }
        Ok(Self {
            bytes,
            data_off,
            strings,
            types,
            protos,
            methods,
            classes,
        })
    }
    fn data(&self, off: usize) -> Result<usize> {
        if off < self.data_off || off >= self.bytes.len() {
            Err(Error::Invalid("data offset"))
        } else {
            Ok(off)
        }
    }
    fn string(&self, index: usize) -> Result<&'a str> {
        let mut pos = self.data(u32_at(self.bytes, self.strings.item(index)?)? as usize)?;
        let utf16_length = uleb(self.bytes, &mut pos)? as usize;
        let tail = span(self.bytes, pos, self.bytes.len() - pos)?;
        let end = tail
            .iter()
            .position(|&v| v == 0)
            .ok_or(Error::Invalid("unterminated string"))?;
        let data = &tail[..end];
        // Only ASCII identifiers are needed by this prototype. Don't mistake MUTF-8 for UTF-8.
        if !data.is_ascii() {
            return Err(Error::Unsupported("non-ASCII descriptor/name", 0));
        }
        if data.len() != utf16_length {
            return Err(Error::Invalid("string length"));
        }
        std::str::from_utf8(data).map_err(|_| Error::Invalid("string"))
    }
    fn descriptor(&self, index: usize) -> Result<&'a str> {
        self.string(u32_at(self.bytes, self.types.item(index)?)? as usize)
    }
    fn matches_int_proto(&self, index: usize, arity: usize) -> Result<bool> {
        let p = self.protos.item(index)?;
        if self.descriptor(u32_at(self.bytes, p + 4)? as usize)? != "I" {
            return Ok(false);
        }
        let off = u32_at(self.bytes, p + 8)? as usize;
        if off == 0 {
            return Ok(arity == 0);
        }
        self.data(off)?;
        if !off.is_multiple_of(4) {
            return Err(Error::Invalid("parameters alignment"));
        }
        let count = u32_at(self.bytes, off)? as usize;
        span(
            self.bytes,
            off + 4,
            count
                .checked_mul(2)
                .ok_or(Error::Invalid("parameters size"))?,
        )?;
        if count != arity {
            return Ok(false);
        }
        for i in 0..count {
            if self.descriptor(u16_at(self.bytes, off + 4 + i * 2)? as usize)? != "I" {
                return Ok(false);
            }
        }
        Ok(true)
    }
    /// Run an explicitly named static method accepting only int parameters and returning int.
    /// No class initialization, object references, calls, native methods, or exceptions are supported.
    pub fn run_static_int(
        &self,
        class: &str,
        name: &str,
        args: &[i32],
        budget: usize,
    ) -> Result<i32> {
        for i in 0..self.classes.count {
            let def = self.classes.item(i)?;
            let class_idx = u32_at(self.bytes, def)? as usize;
            if self.descriptor(class_idx)? != class {
                continue;
            }
            let superclass = u32_at(self.bytes, def + 8)? as usize;
            if self.descriptor(superclass)? != "Ljava/lang/Object;" {
                return Err(Error::Unsupported("superclass", 0));
            }
            let mut cursor = self.data(u32_at(self.bytes, def + 24)? as usize)?;
            let sf = uleb(self.bytes, &mut cursor)?;
            let inf = uleb(self.bytes, &mut cursor)?;
            let direct = uleb(self.bytes, &mut cursor)?;
            let virtuals = uleb(self.bytes, &mut cursor)?;
            let fields = sf.checked_add(inf).ok_or(Error::Invalid("fields count"))?;
            if fields as usize > self.bytes.len() / 2
                || direct as usize > self.methods.count
                || virtuals as usize > self.methods.count
            {
                return Err(Error::Invalid("class data count"));
            }
            for _ in 0..fields {
                uleb(self.bytes, &mut cursor)?;
                uleb(self.bytes, &mut cursor)?;
            }
            let mut method_index = 0usize;
            let mut selected = None;
            for _ in 0..direct {
                method_index = method_index
                    .checked_add(uleb(self.bytes, &mut cursor)? as usize)
                    .ok_or(Error::Invalid("method index"))?;
                let flags = uleb(self.bytes, &mut cursor)?;
                let code = uleb(self.bytes, &mut cursor)? as usize;
                let m = self.methods.item(method_index)?;
                if u16_at(self.bytes, m)? as usize != class_idx {
                    return Err(Error::Invalid("method owner"));
                }
                let method_name = self.string(u32_at(self.bytes, m + 4)? as usize)?;
                if method_name == "<clinit>" {
                    return Err(Error::Unsupported("class initializer", 0));
                }
                if method_name != name || flags & 0x8 == 0 {
                    continue;
                }
                // Reject synchronized, native and abstract methods rather than silently ignoring their semantics.
                if flags & (0x20 | 0x100 | 0x400 | 0x20000) != 0 {
                    return Err(Error::Unsupported("method flags", flags));
                }
                if !self.matches_int_proto(u16_at(self.bytes, m + 2)? as usize, args.len())? {
                    continue;
                }
                if selected.replace(code).is_some() {
                    return Err(Error::Invalid("ambiguous method"));
                }
            }
            return match selected {
                Some(code) => self.run_code(code, args, budget),
                None => Err(Error::NotFound),
            };
        }
        Err(Error::NotFound)
    }
    fn run_code(&self, off: usize, args: &[i32], budget: usize) -> Result<i32> {
        self.data(off)?;
        if !off.is_multiple_of(4) {
            return Err(Error::Invalid("code alignment"));
        }
        let registers = u16_at(self.bytes, off)? as usize;
        let ins = u16_at(self.bytes, off + 2)? as usize;
        let tries = u16_at(self.bytes, off + 6)?;
        if tries != 0 {
            return Err(Error::Unsupported("exception handlers", u32::from(tries)));
        }
        if ins != args.len() || ins > registers {
            return Err(Error::Invalid("argument registers"));
        }
        let count = u32_at(self.bytes, off + 12)? as usize;
        if count > 1_000_000 {
            return Err(Error::Invalid("code limit"));
        }
        let instructions = span(
            self.bytes,
            off + 16,
            count.checked_mul(2).ok_or(Error::Invalid("code size"))?,
        )?;
        let code: Vec<u16> = instructions
            .chunks_exact(2)
            .map(|b| u16::from_le_bytes([b[0], b[1]]))
            .collect();
        interpret_int(&code, registers, args, budget)
    }
}

fn width(op: u8) -> Result<usize> {
    match op {
        0x00 | 0x01 | 0x0f | 0x12 | 0x28 | 0x7b | 0x7c | 0xb0..=0xba => Ok(1),
        0x02 | 0x13 | 0x15 | 0x29 | 0x32..=0x3d | 0x90..=0x9a | 0xd0..=0xe2 => Ok(2),
        0x03 | 0x14 | 0x2a => Ok(3),
        _ => Err(Error::Unsupported("opcode", u32::from(op))),
    }
}
fn get(regs: &[Option<i32>], i: usize) -> Result<i32> {
    regs.get(i)
        .ok_or(Error::Invalid("register index"))?
        .ok_or(Error::Invalid("uninitialized register"))
}
fn set(regs: &mut [Option<i32>], i: usize, v: i32) -> Result<()> {
    *regs.get_mut(i).ok_or(Error::Invalid("register index"))? = Some(v);
    Ok(())
}
fn binary(op: u8, a: i32, b: i32) -> Result<i32> {
    Ok(match op {
        0 => a.wrapping_add(b),
        1 => a.wrapping_sub(b),
        2 => a.wrapping_mul(b),
        3 => {
            if b == 0 {
                return Err(Error::DivisionByZero);
            } else {
                a.wrapping_div(b)
            }
        }
        4 => {
            if b == 0 {
                return Err(Error::DivisionByZero);
            } else {
                a.wrapping_rem(b)
            }
        }
        5 => a & b,
        6 => a | b,
        7 => a ^ b,
        8 => a.wrapping_shl(b as u32 & 31),
        9 => a.wrapping_shr(b as u32 & 31),
        10 => ((a as u32) >> (b as u32 & 31)) as i32,
        _ => return Err(Error::Unsupported("arithmetic", u32::from(op))),
    })
}
fn condition(op: u8, a: i32, b: i32) -> bool {
    match op {
        0 => a == b,
        1 => a != b,
        2 => a < b,
        3 => a >= b,
        4 => a > b,
        5 => a <= b,
        _ => false,
    }
}

/// Execute the supported integer-only register instructions with a finite fuel budget.
/// Branches must target decoded instruction boundaries. No host/native invocation or unsafe code.
pub fn interpret_int(code: &[u16], registers: usize, args: &[i32], budget: usize) -> Result<i32> {
    if args.len() > registers || registers > u16::MAX as usize || code.len() > 1_000_000 {
        return Err(Error::Invalid("register/code limit"));
    }
    let mut starts = vec![false; code.len()];
    let mut p = 0;
    while p < code.len() {
        starts[p] = true;
        let word = code[p];
        if word & 0xff == 0 && word != 0 {
            return Err(Error::Unsupported("payload", u32::from(word)));
        }
        p += width(word as u8)?;
        if p > code.len() {
            return Err(Error::Invalid("truncated instruction"));
        }
    }
    let jump = |pc: usize, offset: i32| -> Result<usize> {
        let target =
            i64::try_from(pc).map_err(|_| Error::Invalid("branch target"))? + i64::from(offset);
        let target = usize::try_from(target).map_err(|_| Error::Invalid("branch target"))?;
        if starts.get(target) != Some(&true) {
            Err(Error::Invalid("branch target"))
        } else {
            Ok(target)
        }
    };
    let mut regs = vec![None; registers];
    for (i, arg) in args.iter().enumerate() {
        regs[registers - args.len() + i] = Some(*arg);
    }
    let mut pc = 0;
    for _ in 0..budget {
        let w = *code.get(pc).ok_or(Error::Invalid("no return"))?;
        let op = w as u8;
        let aa = usize::from((w >> 8) as u8);
        let a = aa & 15;
        let b = aa >> 4;
        let n = width(op)?;
        let mut next = pc + n;
        match op {
            0x00 => {}
            0x01 => {
                let v = get(&regs, b)?;
                set(&mut regs, a, v)?;
            }
            0x02 => {
                let v = get(&regs, usize::from(code[pc + 1]))?;
                set(&mut regs, aa, v)?;
            }
            0x03 => {
                let v = get(&regs, usize::from(code[pc + 2]))?;
                set(&mut regs, usize::from(code[pc + 1]), v)?;
            }
            0x0f => return get(&regs, aa),
            0x12 => set(&mut regs, a, i32::from(((b as u8) << 4) as i8 >> 4))?,
            0x13 => set(&mut regs, aa, i32::from(code[pc + 1] as i16))?,
            0x14 => set(
                &mut regs,
                aa,
                (u32::from(code[pc + 1]) | u32::from(code[pc + 2]) << 16) as i32,
            )?,
            0x15 => set(&mut regs, aa, (u32::from(code[pc + 1]) << 16) as i32)?,
            0x28 => next = jump(pc, i32::from(aa as u8 as i8))?,
            0x29 => next = jump(pc, i32::from(code[pc + 1] as i16))?,
            0x2a => {
                next = jump(
                    pc,
                    (u32::from(code[pc + 1]) | u32::from(code[pc + 2]) << 16) as i32,
                )?
            }
            0x32..=0x37 => {
                let dst = jump(pc, i32::from(code[pc + 1] as i16))?;
                if condition(op - 0x32, get(&regs, a)?, get(&regs, b)?) {
                    next = dst;
                }
            }
            0x38..=0x3d => {
                let dst = jump(pc, i32::from(code[pc + 1] as i16))?;
                if condition(op - 0x38, get(&regs, aa)?, 0) {
                    next = dst;
                }
            }
            0x7b | 0x7c => {
                let v = get(&regs, b)?;
                set(&mut regs, a, if op == 0x7b { v.wrapping_neg() } else { !v })?;
            }
            0x90..=0x9a => {
                let word = code[pc + 1];
                let v = binary(
                    op - 0x90,
                    get(&regs, usize::from(word as u8))?,
                    get(&regs, usize::from((word >> 8) as u8))?,
                )?;
                set(&mut regs, aa, v)?;
            }
            0xb0..=0xba => {
                let v = binary(op - 0xb0, get(&regs, a)?, get(&regs, b)?)?;
                set(&mut regs, a, v)?;
            }
            0xd0..=0xd7 => {
                let v = get(&regs, b)?;
                let lit = i32::from(code[pc + 1] as i16);
                let res = if op == 0xd1 {
                    lit.wrapping_sub(v)
                } else {
                    binary(op - 0xd0, v, lit)?
                };
                set(&mut regs, a, res)?;
            }
            0xd8..=0xe2 => {
                let word = code[pc + 1];
                let v = get(&regs, usize::from(word as u8))?;
                let lit = i32::from((word >> 8) as u8 as i8);
                let res = if op == 0xd9 {
                    lit.wrapping_sub(v)
                } else {
                    binary(op - 0xd8, v, lit)?
                };
                set(&mut regs, aa, res)?;
            }
            _ => return Err(Error::Unsupported("opcode", u32::from(op))),
        }
        pc = next;
    }
    Err(Error::BudgetExceeded)
}
