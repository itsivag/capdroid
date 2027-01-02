//! Reads the files in an APK. Only what an APK may hold: stored or deflated, no encryption, no ZIP64.

use std::{collections::BTreeMap, fs::File, io, os::unix::fs::FileExt, path::Path};

pub struct Entry {
    method: u16,
    packed: u64,
    pub size: u64,
    header: u64,
}

pub struct Zip {
    file: File,
    pub entries: BTreeMap<String, Entry>,
    /// Where the list of files begins. The signature of an APK lies before it.
    pub directory: u64,
}

fn bad(what: &str) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, what)
}

pub fn u16_at(b: &[u8], at: usize) -> Option<u16> {
    Some(u16::from_le_bytes(b.get(at..at + 2)?.try_into().ok()?))
}

pub fn u32_at(b: &[u8], at: usize) -> Option<u32> {
    Some(u32::from_le_bytes(b.get(at..at + 4)?.try_into().ok()?))
}

impl Zip {
    pub fn open(path: &Path) -> io::Result<Zip> {
        let file = File::open(path)?;
        let len = file.metadata()?.len();
        let mut tail = vec![0; len.min(22 + 65_535) as usize];
        let start = len - tail.len() as u64;
        file.read_exact_at(&mut tail, start)?;
        let end = (0..tail.len().saturating_sub(21))
            .rev()
            .find(|&i| tail[i..].starts_with(b"PK\x05\x06"))
            .ok_or_else(|| bad("not a ZIP file"))?;
        let (size, directory) = (u32_at(&tail, end + 12).unwrap_or(0), u32_at(&tail, end + 16).unwrap_or(0));
        if u64::from(size) + u64::from(directory) > len {
            return Err(bad("damaged ZIP file"));
        }
        let mut list = vec![0; size as usize];
        file.read_exact_at(&mut list, directory.into())?;
        let mut entries = BTreeMap::new();
        let mut at = 0;
        while list[at..].starts_with(b"PK\x01\x02") {
            let read = || {
                let [name, extra, comment] = [28, 30, 32].map(|o| u16_at(&list, at + o).map(usize::from));
                let name_end = at + 46 + name?;
                let entry = Entry {
                    method: u16_at(&list, at + 10)?,
                    packed: u32_at(&list, at + 20)?.into(),
                    size: u32_at(&list, at + 24)?.into(),
                    header: u32_at(&list, at + 42)?.into(),
                };
                Some((String::from_utf8_lossy(list.get(at + 46..name_end)?).into_owned(), entry, name_end + extra? + comment?))
            };
            let (name, entry, next) = read().ok_or_else(|| bad("damaged ZIP file"))?;
            // Two files of one name could show one to the check and another to the app
            if entries.insert(name, entry).is_some() {
                return Err(bad("a file is in the APK twice"));
            }
            at = next.min(list.len());
        }
        Ok(Zip { file, entries, directory: directory.into() })
    }

    pub fn read(&self, name: &str) -> io::Result<Vec<u8>> {
        let e = self.entries.get(name).ok_or_else(|| io::Error::new(io::ErrorKind::NotFound, format!("no {name} in the APK")))?;
        let mut head = [0; 30];
        self.file.read_exact_at(&mut head, e.header)?;
        let skip = 30 + u64::from(u16_at(&head, 26).unwrap_or(0)) + u64::from(u16_at(&head, 28).unwrap_or(0));
        if e.packed > self.file.metadata()?.len() || e.size > 1 << 31 {
            return Err(bad("damaged ZIP file"));
        }
        let mut packed = vec![0; e.packed as usize];
        self.file.read_exact_at(&mut packed, e.header + skip)?;
        match e.method {
            0 => Ok(packed),
            8 => inflate_all(&packed, e.size as usize),
            _ => Err(bad("unknown compression")),
        }
    }

    pub fn bytes(&self, from: u64, len: usize) -> io::Result<Vec<u8>> {
        let mut to = vec![0; len];
        self.file.read_exact_at(&mut to, from)?;
        Ok(to)
    }
}

/// zlib's z_stream
#[repr(C)]
struct Stream {
    next_in: *const u8,
    avail_in: u32,
    total_in: usize,
    next_out: *mut u8,
    avail_out: u32,
    total_out: usize,
    msg: *const u8,
    state: *mut u8,
    zalloc: usize,
    zfree: usize,
    opaque: usize,
    data_type: i32,
    adler: usize,
    reserved: usize,
}

#[link(name = "z")]
unsafe extern "C" {
    fn inflateInit2_(s: *mut Stream, bits: i32, version: *const std::ffi::c_char, size: i32) -> i32;
    fn inflate(s: *mut Stream, flush: i32) -> i32;
    fn inflateEnd(s: *mut Stream) -> i32;
}

const Z_STREAM_END: i32 = 1;
const Z_FINISH: i32 = 4;

fn inflate_into(packed: &[u8], to: &mut [u8]) -> bool {
    // SAFETY: all zeros is how zlib wants its stream before inflateInit2_; both buffers outlive the calls, with their sizes given
    unsafe {
        let mut s: Stream = std::mem::zeroed();
        if inflateInit2_(&mut s, -15, c"1.2.11".as_ptr(), size_of::<Stream>() as i32) != 0 {
            return false;
        }
        (s.next_in, s.avail_in) = (packed.as_ptr(), packed.len() as u32);
        (s.next_out, s.avail_out) = (to.as_mut_ptr(), to.len() as u32);
        let how = inflate(&mut s, Z_FINISH);
        inflateEnd(&mut s);
        how == Z_STREAM_END && s.total_out == to.len()
    }
}

fn inflate_all(packed: &[u8], size: usize) -> io::Result<Vec<u8>> {
    let mut to = vec![0; size];
    if inflate_into(packed, &mut to) { Ok(to) } else { Err(bad("damaged file in the APK")) }
}
