//! What an installer has to know about an APK: its manifest and who signed it.

use crate::zip::{Zip, u16_at, u32_at};
use std::path::Path;

#[derive(Debug, Default, Clone, PartialEq)]
pub struct Apk {
    pub package: String,
    pub version: i64,
    pub split: Option<String>,
    pub min_sdk: i32,
    pub required_splits: bool,
    pub test_only: bool,
    pub debuggable: bool,
    /// The certificates of those who signed it
    pub signers: Vec<Vec<u8>>,
}

/// Why something cannot be installed: Android's code for it, and words.
pub type Problem = (&'static str, String);

#[derive(Debug, Clone, PartialEq)]
enum Value {
    Text(String),
    Number(i32),
    Other,
}

const NOT_APK: &str = "INSTALL_PARSE_FAILED_NOT_APK";

pub fn read(path: &Path) -> Result<(Apk, Zip), Problem> {
    let zip = Zip::open(path).map_err(|e| (NOT_APK, format!("{}: {e}", path.display())))?;
    let xml = zip.read("AndroidManifest.xml").map_err(|e| (NOT_APK, e.to_string()))?;
    let mut apk = Apk { min_sdk: 1, ..Apk::default() };
    elements(&xml, |depth, name, attributes| {
        let number = |id: u32| attributes.iter().find(|a| a.0 == id).and_then(|a| if let Value::Number(n) = a.2 { Some(n) } else { None });
        let text = |name: &str| attributes.iter().find(|a| a.1 == name).and_then(|a| if let Value::Text(t) = &a.2 { Some(t.clone()) } else { None });
        match (depth, name) {
            (0, "manifest") => {
                apk.package = text("package").unwrap_or_default();
                apk.split = text("split");
                let (low, high) = (number(0x0101_021b).unwrap_or(0), number(0x0101_0576).unwrap_or(0));
                apk.version = i64::from(high) << 32 | i64::from(low as u32);
                // android:requiredSplitTypes or android:isSplitRequired
                apk.required_splits = attributes.iter().any(|a| a.0 == 0x0101_064e) || number(0x0101_0591).unwrap_or(0) != 0;
            }
            (1, "uses-sdk") => apk.min_sdk = number(0x0101_020c).unwrap_or(1),
            (1, "application") => {
                apk.test_only = number(0x0101_0272).unwrap_or(0) != 0;
                apk.debuggable = number(0x0101_000f).unwrap_or(0) != 0;
                apk.required_splits |= number(0x0101_0591).unwrap_or(0) != 0;
            }
            _ => {}
        }
    })
    .ok_or((NOT_APK, "damaged AndroidManifest.xml".to_string()))?;
    if !valid_name(&apk.package) {
        return Err(("INSTALL_PARSE_FAILED_BAD_PACKAGE_NAME", format!("{:?} is no name for an app", apk.package)));
    }
    apk.signers = signers(&zip).unwrap_or_default();
    if apk.signers.is_empty() {
        return Err(("INSTALL_PARSE_FAILED_NO_CERTIFICATES", "the APK is not signed".into()));
    }
    Ok((apk, zip))
}

/// The name becomes part of paths, so nothing else may be in it.
pub fn valid_name(name: &str) -> bool {
    let good = |part: &str| part.starts_with(|c: char| c.is_ascii_alphabetic()) && part.chars().all(|c| c.is_ascii_alphanumeric() || c == '_');
    name.len() < 224 && name.contains('.') && name.split('.').all(good)
}

/// Goes through a binary XML file and calls `each` with the depth, the name and the attributes (id, name, value) of every element.
fn elements(xml: &[u8], mut each: impl FnMut(usize, &str, &[(u32, String, Value)])) -> Option<()> {
    let (mut strings, mut ids) = (Vec::new(), Vec::new());
    let (mut at, mut depth) = (usize::from(u16_at(xml, 2)?), 0usize);
    if u16_at(xml, 0)? != 3 {
        return None;
    }
    while at + 8 <= xml.len() {
        let (kind, head, size) = (u16_at(xml, at)?, usize::from(u16_at(xml, at + 2)?), u32_at(xml, at + 4)? as usize);
        let chunk = xml.get(at..at.checked_add(size)?)?;
        if size < 8 || head > size {
            return None;
        }
        match kind {
            0x0001 => strings = pool(chunk)?,
            0x0180 => ids = chunk[head..].chunks_exact(4).map(|c| u32::from_le_bytes([c[0], c[1], c[2], c[3]])).collect(),
            0x0102 => {
                let name = strings.get(u32_at(chunk, head + 4)? as usize)?;
                let (start, step, count) = (u16_at(chunk, head + 8)?, u16_at(chunk, head + 10)?, u16_at(chunk, head + 12)?);
                let mut attributes = Vec::new();
                for i in 0..usize::from(count) {
                    let a = head + usize::from(start) + i * usize::from(step);
                    let index = u32_at(chunk, a + 4)? as usize;
                    let data = u32_at(chunk, a + 16)?;
                    let value = match *chunk.get(a + 15)? {
                        3 => Value::Text(strings.get(data as usize)?.clone()),
                        0x10..=0x1f => Value::Number(data as i32),
                        _ => Value::Other,
                    };
                    attributes.push((ids.get(index).copied().unwrap_or(0), strings.get(index)?.clone(), value));
                }
                each(depth, name, &attributes);
                depth += 1;
            }
            0x0103 => depth = depth.checked_sub(1)?,
            _ => {}
        }
        at += size;
    }
    Some(())
}

fn pool(chunk: &[u8]) -> Option<Vec<String>> {
    let head = usize::from(u16_at(chunk, 2)?);
    let (count, flags, start) = (u32_at(chunk, 8)? as usize, u32_at(chunk, 16)?, u32_at(chunk, 20)? as usize);
    let mut found = Vec::new();
    for i in 0..count {
        let mut at = start.checked_add(u32_at(chunk, head + i * 4)? as usize)?;
        if flags & 0x100 != 0 {
            let mut length = || {
                let first = usize::from(*chunk.get(at)?);
                at += 1;
                if first & 0x80 == 0 {
                    return Some(first);
                }
                at += 1;
                Some((first & 0x7f) << 8 | usize::from(*chunk.get(at - 1)?))
            };
            length()?; // in UTF-16
            let bytes = length()?;
            found.push(String::from_utf8_lossy(chunk.get(at..at + bytes)?).into_owned());
        } else {
            let mut length = usize::from(u16_at(chunk, at)?);
            at += 2;
            if length & 0x8000 != 0 {
                length = (length & 0x7fff) << 16 | usize::from(u16_at(chunk, at)?);
                at += 2;
            }
            let units: Vec<u16> = chunk.get(at..at + length * 2)?.chunks_exact(2).map(|c| u16::from_le_bytes([c[0], c[1]])).collect();
            found.push(String::from_utf16_lossy(&units));
        }
    }
    Some(found)
}

/// The first certificate of every signer. Android's own code checks the signatures themselves when the app starts.
fn signers(zip: &Zip) -> Option<Vec<Vec<u8>>> {
    let end = zip.directory.checked_sub(24)?;
    let foot = zip.bytes(end, 24).ok()?;
    if &foot[8..] == b"APK Sig Block 42" {
        let size = u64::from_le_bytes(foot[..8].try_into().ok()?);
        let block = zip.bytes((zip.directory).checked_sub(size)?, usize::try_from(size).ok()?.checked_sub(24)?).ok()?;
        let mut parts = std::collections::BTreeMap::new();
        let mut at = 0;
        while at + 12 <= block.len() {
            let len = u64::from_le_bytes(block[at..at + 8].try_into().ok()?) as usize;
            parts.insert(u32_at(&block, at + 8)?, block.get(at + 12..at.checked_add(8)?.checked_add(len)?)?);
            at += 8 + len;
        }
        // The newest scheme that this phone knows: 3.1, 3, 2
        if let Some(part) = [0x1b93_ad61, 0xf053_68c0, 0x7109_871a].iter().find_map(|id| parts.get(id)) {
            return pieces(piece(part, &mut 0)?)?.into_iter().map(|signer| {
                let data = piece(signer, &mut 0)?;
                let mut at = 0;
                piece(data, &mut at)?; // digests
                let certificates = piece(data, &mut at)?;
                Some(piece(certificates, &mut 0)?.to_vec())
            }).collect();
        }
    }
    let mut found = Vec::new();
    for name in zip.entries.keys().filter(|n| n.starts_with("META-INF/") && [".RSA", ".DSA", ".EC"].iter().any(|e| n.to_uppercase().ends_with(e))) {
        found.push(certificate(&zip.read(name).ok()?)?);
    }
    Some(found)
}

fn piece<'a>(b: &'a [u8], at: &mut usize) -> Option<&'a [u8]> {
    let len = u32_at(b, *at)? as usize;
    let found = b.get(*at + 4..(*at + 4).checked_add(len)?)?;
    *at += 4 + len;
    Some(found)
}

fn pieces(b: &[u8]) -> Option<Vec<&[u8]>> {
    let (mut at, mut found) = (0, Vec::new());
    while at < b.len() {
        found.push(piece(b, &mut at)?);
    }
    Some(found)
}

/// One DER value: its tag, all of it, and what is in it
fn der(b: &[u8]) -> Option<(u8, &[u8], &[u8])> {
    let first = usize::from(*b.get(1)?);
    let (len, head) = if first < 0x80 {
        (first, 2)
    } else {
        let n = first & 0x7f;
        if n == 0 || n > 4 {
            return None;
        }
        (b.get(2..2 + n)?.iter().fold(0, |v, x| v << 8 | usize::from(*x)), 2 + n)
    };
    Some((b[0], b.get(..head.checked_add(len)?)?, &b[head..head + len]))
}

/// The first certificate in a PKCS #7 file: ContentInfo { type, [0] SignedData { version, digests, content, [0] certificates, … } }
fn certificate(pkcs7: &[u8]) -> Option<Vec<u8>> {
    let (_, _, info) = der(pkcs7)?;
    let (_, kind, _) = der(info)?;
    let (_, _, explicit) = der(&info[kind.len()..])?;
    let (_, _, mut signed) = der(explicit)?;
    while let Some((tag, all, inside)) = der(signed) {
        if tag == 0xa0 {
            return Some(der(inside)?.1.to_vec());
        }
        signed = &signed[all.len()..];
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn names_that_are_safe_in_a_path() {
        for good in ["com.example.app", "a.b", "org.x_y.Z9"] {
            assert!(valid_name(good), "{good}");
        }
        for bad in ["", "app", "../x.y", "com..x", "com.1x", "com.x/y", ".com.x", "com.x\0"] {
            assert!(!valid_name(bad), "{bad:?}");
        }
    }

    #[test]
    fn damaged_files_are_refused() {
        assert!(elements(&[3, 0, 8, 0, 9, 0, 0, 0, 1, 0, 28, 0, 255, 255, 255, 255], |_, _, _| {}).is_none());
        assert!(certificate(&[0x30, 0x84, 255, 255, 255, 255]).is_none());
        assert!(certificate(&[]).is_none());
    }
}
