//! The files of `/proc` and `/sys` that apps read, made up when they are opened: a file that has no name any more, with today's contents.
use super::{getgid, getuid};
use super::errno::sys;
use crate::loader;
use crate::mac::*;
use std::ffi::CStr;
use std::fmt::Write;
use std::sync::atomic::{AtomicU32, Ordering};

extern "C" {
    fn getpid() -> c_int;
    fn getppid() -> c_int;
    fn unlink(path: *const c_char) -> c_int;
    fn lseek(fd: c_int, at: i64, from: c_int) -> i64;
    fn mkstemp(template: *mut c_char) -> c_int;
    fn sysctlbyname(name: *const c_char, to: *mut c_void, size: *mut usize, new: *const c_void, n: usize) -> c_int;
    fn proc_pidinfo(pid: c_int, flavor: c_int, argument: u64, to: *mut c_void, size: c_int) -> c_int;
    fn fcntl(fd: c_int, what: c_int, ...) -> c_int;
    static mach_task_self_: c_uint;
    fn mach_vm_region(task: c_uint, address: *mut u64, size: *mut u64, flavor: c_int, info: *mut c_int, count: *mut u32, object: *mut c_uint) -> c_int;
}

pub fn processors() -> usize {
    std::thread::available_parallelism().map_or(1, |n| n.get())
}

fn number(name: &CStr) -> u64 {
    let (mut v, mut size) = (0u64, 8);
    unsafe { sysctlbyname(name.as_ptr(), (&mut v as *mut u64).cast(), &mut size, std::ptr::null(), 0) };
    v
}

/// The memory of the machine and what of it is free, in bytes.
pub fn memory() -> (u64, u64) {
    let free = number(c"vm.page_free_count") * 16384;
    (number(c"hw.memsize"), free)
}

/// Seconds since the machine started.
pub fn uptime() -> u64 {
    super::time::now(7) / 1_000_000_000
}

/// Memory that this process holds: virtual and resident, in bytes, and its threads.
fn task() -> (u64, u64, u64) {
    let mut info = [0u64; 12]; // struct proc_taskinfo: sizes and times, then int32s of which the 9th is the threads
    unsafe { proc_pidinfo(getpid(), 4, 0, info.as_mut_ptr().cast(), 96) };
    (info[0], info[1], info[10] >> 32)
}

/// The name of the app's process. The host may say it in a property.
fn process_name() -> String {
    super::properties::get("ro.capdroid.process_name").unwrap_or_else(|| {
        let argument = std::env::args().next().unwrap_or_default();
        argument.rsplit('/').next().unwrap_or_default().to_string()
    })
}

fn maps() -> String {
    let mut out = String::new();
    let mut at = 0u64;
    loop {
        let (mut size, mut info, mut count, mut object) = (0u64, [0i32; 9], 9u32, 0u32);
        if unsafe { mach_vm_region(mach_task_self_, &mut at, &mut size, 9, info.as_mut_ptr(), &mut count, &mut object) } != 0 {
            return out;
        }
        let bit = |b: i32, c: char| if info[0] & b != 0 { c } else { '-' };
        let library = loader::at(at as usize);
        let (offset, name) = library.as_ref().map_or((0, ""), |l| (at as usize - l.start, l.path.as_str()));
        let shared = if info[3] != 0 { 's' } else { 'p' };
        let _ = writeln!(out, "{:x}-{:x} {}{}{}{shared} {offset:08x} 00:00 0 {name:>width$}", at, at + size, bit(1, 'r'), bit(2, 'w'), bit(4, 'x'),
            width = if name.is_empty() { 0 } else { name.len() + 20 });
        at += size;
    }
}

fn status(tid: u32) -> String {
    let (virtual_size, resident, threads) = task();
    let (pid, parent, user, group) = unsafe { (getpid(), getppid(), getuid(), getgid()) };
    let name: String = super::threads::name(tid).unwrap_or_else(process_name).chars().take(15).collect();
    let all = (1u64 << processors().min(63)) - 1;
    format!(
        "Name:\t{name}\nState:\tR (running)\nTgid:\t{pid}\nPid:\t{tid}\nPPid:\t{parent}\nTracerPid:\t0\nUid:\t{user}\t{user}\t{user}\t{user}\n\
         Gid:\t{group}\t{group}\t{group}\t{group}\nVmPeak:\t{v} kB\nVmSize:\t{v} kB\nVmHWM:\t{r} kB\nVmRSS:\t{r} kB\nThreads:\t{threads}\n\
         Cpus_allowed:\t{all:x}\nCpus_allowed_list:\t0-{}\n",
        processors() - 1,
        v = virtual_size / 1024,
        r = resident / 1024,
    )
}

/// `stat` of a process or a thread: pid (name) state, then numbers. Only those that are known are not 0.
fn stat_line(tid: u32) -> String {
    let (virtual_size, resident, threads) = task();
    let name: String = super::threads::name(tid).unwrap_or_else(process_name).chars().take(15).collect();
    let parent = unsafe { getppid() };
    let mut fields = vec![0u64; 49];
    fields[0] = parent as u64;
    fields[16] = threads;
    fields[19] = virtual_size;
    fields[20] = resident / 16384;
    let rest: Vec<String> = fields.iter().map(u64::to_string).collect();
    format!("{tid} ({name}) R {}\n", rest.join(" "))
}

fn cpuinfo() -> String {
    let mut out = String::new();
    for i in 0..processors() {
        let _ = write!(
            out,
            "processor\t: {i}\nBogoMIPS\t: 48.00\nFeatures\t: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp cpuid asimdrdm jscvt \
             fcma lrcpc dcpop sha3 asimddp sha512 asimdfhm\nCPU implementer\t: 0x61\nCPU architecture: 8\nCPU variant\t: 0x0\nCPU part\t: 0x000\n\
             CPU revision\t: 0\n\n"
        );
    }
    out
}

fn meminfo() -> String {
    let (total, free) = memory();
    let (t, f) = (total / 1024, free / 1024);
    format!(
        "MemTotal:       {t} kB\nMemFree:        {f} kB\nMemAvailable:   {a} kB\nBuffers:        0 kB\nCached:         {c} kB\nSwapCached:     0 kB\n\
         SwapTotal:      0 kB\nSwapFree:       0 kB\n",
        a = t / 2,
        c = t / 2 - f.min(t / 2),
    )
}

/// The path as `/proc/self/…`, for what names this process by number.
fn normal(p: &str) -> String {
    let own = format!("/proc/{}", unsafe { getpid() });
    match p.strip_prefix(&own) {
        Some(rest) if rest.is_empty() || rest.starts_with('/') => format!("/proc/self{rest}"),
        _ => p.to_string(),
    }
}

fn contents(p: &str) -> Option<String> {
    let tid = super::threads::tid();
    let all = || format!("0-{}\n", processors() - 1);
    Some(match p {
        "/proc/self/maps" => maps(),
        "/proc/self/status" => status(tid),
        "/proc/self/stat" => stat_line(tid),
        "/proc/self/cmdline" => process_name() + "\0",
        "/proc/self/comm" => format!("{:.15}\n", process_name()),
        "/proc/cpuinfo" => cpuinfo(),
        "/proc/meminfo" => meminfo(),
        "/proc/uptime" => format!("{}.00 0.00\n", uptime()),
        "/proc/stat" => {
            let each: String = (0..processors()).map(|i| format!("cpu{i} 0 0 0 0 0 0 0 0 0 0\n")).collect();
            format!("cpu  0 0 0 0 0 0 0 0 0 0\n{each}btime 0\n")
        }
        "/sys/devices/system/cpu/present" | "/sys/devices/system/cpu/possible" | "/sys/devices/system/cpu/online" => all(),
        _ => {
            if let Some(rest) = p.strip_prefix("/sys/devices/system/cpu/cpu") {
                let (i, what) = rest.split_once('/')?;
                i.parse::<usize>().ok().filter(|&i| i < processors())?;
                // Apple's processors do not tell their clock rate
                return matches!(what, "cpufreq/cpuinfo_max_freq" | "cpufreq/scaling_max_freq").then(|| "3200000\n".to_string());
            }
            let rest = p.strip_prefix("/proc/self/task/")?;
            let (id, what) = rest.split_once('/')?;
            let id: u32 = id.parse().ok()?;
            match what {
                "status" => status(id),
                "stat" => stat_line(id),
                "comm" => format!("{:.15}\n", super::threads::name(id).unwrap_or_else(process_name)),
                _ => return None,
            }
        }
    })
}

unsafe fn known(p: *const c_char) -> Option<String> {
    if p.is_null() {
        return None;
    }
    let p = CStr::from_ptr(p).to_str().ok()?;
    (p.starts_with("/proc/") || p.starts_with("/sys/")).then(|| normal(p))
}

/// A descriptor to read a made-up file from.
pub unsafe fn open(p: *const c_char) -> Option<c_int> {
    let text = contents(&known(p)?)?;
    static NEXT: AtomicU32 = AtomicU32::new(0);
    let mut name = std::env::temp_dir().into_os_string().into_encoded_bytes();
    name.extend_from_slice(format!("/capdroid-proc{}-XXXXXX\0", NEXT.fetch_add(1, Ordering::Relaxed)).as_bytes());
    let fd = sys(mkstemp(name.as_mut_ptr().cast()));
    if fd >= 0 {
        unlink(name.as_ptr().cast());
        fcntl(fd, 2, 1);
        crate::mac::write(fd, text.as_ptr().cast(), text.len());
        lseek(fd, 0, 0);
    }
    Some(fd)
}

pub unsafe fn has(p: *const c_char) -> bool {
    known(p).is_some_and(|p| contents(&p).is_some())
}

/// The entries of a made-up folder: names and `DT_DIR` (4).
pub unsafe fn list(p: *const c_char) -> Option<Vec<(String, u8)>> {
    let p = known(p)?;
    let names: Vec<String> = match p.trim_end_matches('/') {
        "/proc/self/task" => super::threads::all().iter().map(u32::to_string).collect(),
        "/sys/devices/system/cpu" => (0..processors()).map(|i| format!("cpu{i}")).collect(),
        _ => return None,
    };
    Some([".", ".."].map(str::to_string).into_iter().chain(names).map(|n| (n, 4)).collect())
}

/// Where the links of `/proc/self` lead.
pub unsafe fn link(p: *const c_char) -> Option<Vec<u8>> {
    let p = known(p)?;
    if p == "/proc/self/exe" {
        return Some(b"/system/bin/app_process64".to_vec());
    }
    let fd: c_int = p.strip_prefix("/proc/self/fd/")?.parse().ok()?;
    let mut path = [0u8; 1024];
    (fcntl(fd, 50, path.as_mut_ptr()) == 0).then(|| CStr::from_ptr(path.as_ptr().cast()).to_bytes().to_vec())
}
