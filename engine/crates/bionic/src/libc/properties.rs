//! Android's system properties. The host says what they are (`set_properties`); without one there are a few that libraries ask for.
use super::Table;
use crate::mac::*;
use crate::{table, va};
use std::collections::HashMap;
use std::ffi::{CStr, CString};
use std::sync::atomic::{AtomicU32, Ordering};
use std::sync::{Mutex, OnceLock};

#[derive(Clone, Copy)]
struct Source {
    get: fn(&str) -> Option<String>,
    names: fn() -> Vec<String>,
}

static HOST: OnceLock<Source> = OnceLock::new();

/// The host's properties: the value of one, and the names of all.
pub fn set_properties(get: fn(&str) -> Option<String>, names: fn() -> Vec<String>) {
    let _ = HOST.set(Source { get, names });
}

const DEFAULTS: &[(&str, &str)] = &[
    ("ro.build.version.sdk", "37"), ("ro.build.version.release", "17"), ("ro.build.version.codename", "REL"),
    ("ro.build.version.preview_sdk", "0"), ("ro.build.type", "user"), ("ro.build.tags", "release-keys"),
    ("ro.product.cpu.abi", "arm64-v8a"), ("ro.product.cpu.abilist", "arm64-v8a"), ("ro.product.cpu.abilist64", "arm64-v8a"),
    ("ro.product.brand", "CapDroid"), ("ro.product.manufacturer", "CapDroid"), ("ro.product.model", "CapDroid"),
    ("ro.product.device", "capdroid"), ("ro.product.name", "capdroid"), ("ro.hardware", "capdroid"), ("ro.board.platform", "capdroid"),
    ("ro.serialno", "CAPDROID0001"),
    ("ro.debuggable", "0"), ("ro.secure", "1"), ("persist.sys.locale", "en-US"),
    // Android 17's vendor API. Chromium's shared memory uses memfd seals from this level on.
    ("ro.vendor.api_level", "202604"),
];

pub fn get(name: &str) -> Option<String> {
    match HOST.get() {
        Some(h) => (h.get)(name),
        None => DEFAULTS.iter().find(|d| d.0 == name).map(|d| d.1.to_string()),
    }
}

/// A `prop_info`, which the guest only holds a pointer to. It lives as long as the process.
struct Info {
    name: CString,
    value: Mutex<Vec<u8>>,
    serial: AtomicU32,
}

/// Changes seen in any property.
static CHANGES: AtomicU32 = AtomicU32::new(1);

/// The record of a property, with its value as it is now.
fn info(name: &str) -> Option<&'static Info> {
    static ALL: Mutex<Option<HashMap<String, &'static Info>>> = Mutex::new(None);
    let mut value = get(name)?.into_bytes();
    let mut all = ALL.lock().unwrap();
    let i = *all.get_or_insert_with(HashMap::new).entry(name.to_string()).or_insert_with(|| {
        Box::leak(Box::new(Info { name: CString::new(name).unwrap_or_default(), value: Mutex::new(vec![]), serial: AtomicU32::new(0) }))
    });
    value.push(0);
    let mut old = i.value.lock().unwrap();
    if *old != value {
        *old = value;
        i.serial.fetch_add(2, Ordering::AcqRel);
        CHANGES.fetch_add(1, Ordering::AcqRel);
    }
    drop(old);
    Some(i)
}

unsafe fn now(i: *const Info) -> &'static Info {
    let i = &*i;
    info(&i.name.to_string_lossy()).unwrap_or(i)
}

/// `PROP_VALUE_MAX` is 92: longer values are only given to `read_callback`.
unsafe fn copy(value: &[u8], to: *mut c_char) -> c_int {
    va::put(&value[..value.len() - 1], to, 92).min(91)
}

unsafe extern "C" fn find(name: *const c_char) -> *const Info {
    info(&super::text(name)).map_or(std::ptr::null(), |i| i)
}

unsafe extern "C" fn property_get(name: *const c_char, value: *mut c_char) -> c_int {
    match info(&super::text(name)) {
        Some(i) => copy(&i.value.lock().unwrap(), value),
        None => {
            *value = 0;
            0
        }
    }
}

unsafe extern "C" fn read(i: *const Info, name: *mut c_char, value: *mut c_char) -> c_int {
    let i = now(i);
    if !name.is_null() {
        va::put(i.name.to_bytes(), name, 32);
    }
    copy(&i.value.lock().unwrap(), value)
}

unsafe extern "C" fn read_callback(i: *const Info, f: extern "C" fn(*mut c_void, *const c_char, *const c_char, u32), cookie: *mut c_void) {
    let i = now(i);
    let value = i.value.lock().unwrap().clone();
    f(cookie, i.name.as_ptr(), value.as_ptr().cast(), i.serial.load(Ordering::Acquire));
}

unsafe extern "C" fn foreach(f: extern "C" fn(*const Info, *mut c_void), cookie: *mut c_void) -> c_int {
    let names = match HOST.get() {
        Some(h) => (h.names)(),
        None => DEFAULTS.iter().map(|d| d.0.to_string()).collect(),
    };
    names.iter().filter_map(|n| info(n)).for_each(|i| f(i, cookie));
    0
}

unsafe extern "C" fn serial(i: *const Info) -> u32 {
    now(i).serial.load(Ordering::Acquire)
}

unsafe extern "C" fn area_serial() -> u32 {
    CHANGES.load(Ordering::Acquire)
}

/// Looks every tenth of a second: the host does not say when something changes.
unsafe extern "C" fn wait(i: *const Info, old: u32, new: *mut u32, limit: *const [i64; 2]) -> bool {
    let end = limit.as_ref().map(|l| super::time::now(1) + l[0] as u64 * 1_000_000_000 + l[1] as u64);
    loop {
        let serial = if i.is_null() { area_serial() } else { serial(i) };
        if serial != old {
            if !new.is_null() {
                *new = serial;
            }
            return true;
        }
        if end.is_some_and(|e| super::time::now(1) >= e) {
            return false;
        }
        std::thread::sleep(std::time::Duration::from_millis(100));
    }
}

/// Apps may not set properties.
unsafe extern "C" fn set(name: *const c_char, _value: *const c_char) -> c_int {
    super::log(5, "libc", &format!("an app may not set the property {}", CStr::from_ptr(name).to_string_lossy()));
    -1
}

unsafe extern "C" fn device_api_level() -> c_int {
    get("ro.build.version.sdk").and_then(|v| v.parse().ok()).unwrap_or(37)
}

pub fn table() -> Table {
    table! {
        "__system_property_find" => find, "__system_property_get" => property_get, "__system_property_read" => read,
        "__system_property_read_callback" => read_callback, "__system_property_foreach" => foreach, "__system_property_serial" => serial,
        "__system_property_area_serial" => area_serial, "__system_property_wait" => wait, "__system_property_set" => set,
        "android_get_device_api_level" => device_api_level,
    }
}
