//! The numbers of Linux, which are what Java's `OsConstants` hold, and macOS's. Java's core library turns one into the other with these,
//! wherever a number of Java's reaches macOS or one of macOS's reaches Java. Android's C code keeps to macOS's numbers among itself.
//!
//! The `capdroid_java_*` functions are system calls as Java means them: they take Linux's numbers and set macOS's `errno`, which is turned
//! into Linux's where it is handed to Java (`capdroid_errno_to_linux`).
use crate::sys::*;
use std::ffi::CStr;

/// macOS's and Linux's number of each error that both have.
const ERRNO: [(c_int, c_int); 86] = [
    (1, 1), (2, 2), (3, 3), (4, 4), (5, 5), (6, 6), (7, 7), (8, 8), (9, 9), (10, 10), (11, 35), (12, 12), (13, 13), (14, 14), (15, 15),
    (16, 16), (17, 17), (18, 18), (19, 19), (20, 20), (21, 21), (22, 22), (23, 23), (24, 24), (25, 25), (26, 26), (27, 27), (28, 28),
    (29, 29), (30, 30), (31, 31), (32, 32), (33, 33), (34, 34), (35, 11), (36, 115), (37, 114), (38, 88), (39, 89), (40, 90), (41, 91),
    (42, 92), (43, 93), (44, 94), (45, 95), (102, 95), (46, 96), (47, 97), (48, 98), (49, 99), (50, 100), (51, 101), (52, 102), (53, 103),
    (54, 104), (55, 105), (56, 106), (57, 107), (58, 108), (59, 109), (60, 110), (61, 111), (62, 40), (63, 36), (64, 112), (65, 113),
    (66, 39), (68, 87), (69, 122), (70, 116), (77, 37), (78, 38), (84, 75), (89, 125), (90, 43), (91, 42), (92, 84), (93, 61), (96, 61),
    (94, 74), (95, 72), (97, 67), (98, 63), (99, 60), (100, 71), (101, 62),
];

/// macOS's and Linux's number of each signal that both have.
const SIGNALS: [(c_int, c_int); 29] = [
    (1, 1), (2, 2), (3, 3), (4, 4), (5, 5), (6, 6), (10, 7), (8, 8), (9, 9), (30, 10), (11, 11), (31, 12), (13, 13), (14, 14), (15, 15),
    (20, 17), (19, 18), (17, 19), (18, 20), (21, 21), (22, 22), (16, 23), (24, 24), (25, 25), (26, 26), (27, 27), (28, 28), (23, 29),
    (12, 31),
];

fn find(table: &[(c_int, c_int)], value: c_int, from_linux: bool) -> Option<c_int> {
    table.iter().find(|&&(mac, linux)| value == if from_linux { linux } else { mac }).map(|&(mac, linux)| if from_linux { mac } else { linux })
}

#[no_mangle]
pub extern "C" fn capdroid_errno_to_linux(error: c_int) -> c_int {
    find(&ERRNO, error, false).unwrap_or(error)
}

#[no_mangle]
pub extern "C" fn capdroid_errno_from_linux(error: c_int) -> c_int {
    find(&ERRNO, error, true).unwrap_or(error)
}

/// A signal Linux has and macOS does not is -1, which every call refuses; 0 asks whether a process is there.
#[no_mangle]
pub extern "C" fn capdroid_signal_from_linux(signal: c_int) -> c_int {
    if signal == 0 { 0 } else { find(&SIGNALS, signal, true).unwrap_or(-1) }
}

#[no_mangle]
pub extern "C" fn capdroid_signal_to_linux(signal: c_int) -> c_int {
    find(&SIGNALS, signal, false).unwrap_or(signal)
}

/// The status `waitpid` gives: how the process ended in the low bits, or `0x7f` and above it the signal that stopped it.
#[no_mangle]
pub extern "C" fn capdroid_wait_status_to_linux(status: c_int) -> c_int {
    match status & 0x7f {
        0 => status,
        0x7f if status >> 8 == 0x13 => 0xffff, // goes on: macOS says so as "stopped by SIGCONT"
        0x7f => capdroid_signal_to_linux(status >> 8) << 8 | 0x7f,
        ended => status & !0x7f | capdroid_signal_to_linux(ended),
    }
}

/// `AF_UNSPEC`, `AF_UNIX`, `AF_INET` and `AF_INET6`. macOS has none of the others that Android knows.
#[no_mangle]
pub extern "C" fn capdroid_family_from_linux(family: c_int) -> c_int {
    match family {
        0..=2 => family,
        10 => AF_INET6,
        _ => -1,
    }
}

// ---- sockets

const SOL_SOCKET: c_int = 0xffff;

/// The level and name of a socket option; `None` where macOS has nothing like it.
fn option(level: c_int, name: c_int) -> Option<(c_int, c_int)> {
    let (level, table): (c_int, &[(c_int, c_int)]) = match level {
        // Linux's number first: DEBUG REUSEADDR ERROR DONTROUTE BROADCAST SNDBUF RCVBUF KEEPALIVE OOBINLINE LINGER (in seconds)
        // REUSEPORT RCVLOWAT SNDLOWAT RCVTIMEO SNDTIMEO TYPE
        1 => (SOL_SOCKET, &[(1, 1), (2, 4), (4, 0x1007), (5, 0x10), (6, 0x20), (7, 0x1001), (8, 0x1002), (9, 8), (10, 0x100), (13, 0x1080),
                            (15, 0x200), (18, 0x1004), (19, 0x1003), (20, 0x1006), (21, 0x1005), (3, 0x1008)]),
        // TOS TTL RECVTOS PKTINFO, then multicast IF TTL LOOP ADD DROP
        0 => (0, &[(1, 3), (2, 4), (13, 27), (8, 26), (32, 9), (33, 10), (34, 11), (35, 12), (36, 13), (42, 80), (45, 81)]),
        // CHECKSUM UNICAST_HOPS MULTICAST_IF HOPS LOOP JOIN LEAVE V6ONLY RECVPKTINFO PKTINFO RECVHOPLIMIT RECVTCLASS TCLASS
        41 => (41, &[(7, 26), (16, 4), (17, 9), (18, 10), (19, 11), (20, 12), (21, 13), (26, 27), (49, 61), (50, 46), (51, 37), (66, 35),
                     (67, 36), (42, 80), (45, 81)]),
        // NODELAY MAXSEG KEEPIDLE KEEPINTVL KEEPCNT
        6 => (6, &[(1, 1), (2, 2), (4, 0x10), (5, 0x101), (6, 0x102)]),
        _ => return None,
    };
    table.iter().find(|o| o.0 == name).map(|o| (level, o.1))
}

/// Turns `level` and `name` into macOS's. Returns -1 with `ENOPROTOOPT` where there is no such option.
#[no_mangle]
pub unsafe extern "C" fn capdroid_socket_option(level: *mut c_int, name: *mut c_int) -> c_int {
    match option(*level, *name) {
        Some(mac) => {
            (*level, *name) = mac;
            0
        }
        None => fail(ENOPROTOOPT),
    }
}

#[no_mangle]
pub unsafe extern "C" fn capdroid_java_socket(domain: c_int, kind: c_int, protocol: c_int) -> c_int {
    match capdroid_family_from_linux(domain) {
        -1 => fail(EAFNOSUPPORT),
        domain => crate::sockets::capdroid_socket(domain, kind, protocol),
    }
}

#[no_mangle]
pub unsafe extern "C" fn capdroid_java_socketpair(domain: c_int, kind: c_int, protocol: c_int, fds: *mut c_int) -> c_int {
    match capdroid_family_from_linux(domain) {
        -1 => fail(EAFNOSUPPORT),
        domain => crate::sockets::capdroid_socketpair(domain, kind, protocol, fds),
    }
}

#[no_mangle]
pub unsafe extern "C" fn capdroid_java_setsockopt(fd: c_int, level: c_int, name: c_int, value: *const c_void, length: c_uint) -> c_int {
    if (level, name) == (0, 49) || (level, name) == (41, 29) {
        // IP_MULTICAST_ALL: Java turns off Linux's handing a group's datagrams to sockets that did not join it. macOS has no such switch.
        return 0;
    }
    let Some((level, name)) = option(level, name) else { return fail(ENOPROTOOPT) };
    setsockopt(fd, level, name, value, length)
}

/// The number `getsockopt` gave, as Java knows it.
unsafe fn give(value: *mut c_void, length: *mut c_uint, number: c_int) -> c_int {
    if (*length as usize) < std::mem::size_of::<c_int>() {
        return fail(EINVAL);
    }
    value.cast::<c_int>().write_unaligned(number);
    *length = 4;
    0
}

#[no_mangle]
pub unsafe extern "C" fn capdroid_java_getsockopt(fd: c_int, level: c_int, name: c_int, value: *mut c_void, length: *mut c_uint) -> c_int {
    if level == 1 {
        match name {
            38 | 39 => {
                // SO_PROTOCOL and SO_DOMAIN, from what the socket is
                let mut address = [0u64; 16];
                let mut size = 128;
                if getsockname(fd, address.as_mut_ptr().cast(), &mut size) != 0 {
                    return -1;
                }
                let family = *address.as_ptr().cast::<u8>().add(1) as c_int;
                if name == 39 {
                    return give(value, length, if family == AF_INET6 { 10 } else { family });
                }
                let (mut kind, mut size): (c_int, c_uint) = (0, 4);
                if getsockopt(fd, SOL_SOCKET, 0x1008, (&mut kind as *mut c_int).cast(), &mut size) != 0 {
                    return -1;
                }
                let protocol = match (family, kind) {
                    (AF_INET | AF_INET6, 1) => 6,
                    (AF_INET | AF_INET6, 2) => 17,
                    _ => 0,
                };
                return give(value, length, protocol);
            }
            17 => {
                // SO_PEERCRED: {pid, uid, gid}
                if *length < 12 {
                    return fail(EINVAL);
                }
                let ids = value.cast::<c_uint>();
                let (mut pid, mut size): (c_int, c_uint) = (0, 4);
                if getsockopt(fd, 0, 2 /* LOCAL_PEERPID */, (&mut pid as *mut c_int).cast(), &mut size) != 0
                    || getpeereid(fd, ids.add(1), ids.add(2)) != 0
                {
                    return -1;
                }
                ids.cast::<c_int>().write(pid);
                *length = 12;
                return 0;
            }
            _ => {}
        }
    }
    let Some((mac_level, mac_name)) = option(level, name) else { return fail(ENOPROTOOPT) };
    let done = getsockopt(fd, mac_level, mac_name, value, length);
    if done == 0 && level == 1 && name == 4 {
        let error = value.cast::<c_int>();
        error.write_unaligned(capdroid_errno_to_linux(error.read_unaligned()));
    }
    done
}

/// Linux's `MSG_*` of a send or a receive as macOS's. `MSG_NOSIGNAL` is dropped: the runtime ignores `SIGPIPE`.
#[no_mangle]
pub extern "C" fn capdroid_message_flags_from_linux(flags: c_int) -> c_int {
    message_flags(flags, true)
}

#[no_mangle]
pub extern "C" fn capdroid_message_flags_to_linux(flags: c_int) -> c_int {
    message_flags(flags, false)
}

fn message_flags(flags: c_int, from_linux: bool) -> c_int {
    // OOB PEEK DONTROUTE CTRUNC TRUNC DONTWAIT EOR WAITALL, as (macOS, Linux)
    const BOTH: [(c_int, c_int); 8] = [(1, 1), (2, 2), (4, 4), (0x20, 8), (0x10, 0x20), (0x80, 0x40), (8, 0x80), (0x40, 0x100)];
    bits(&BOTH, flags, from_linux)
}

fn bits(table: &[(c_int, c_int)], value: c_int, from_linux: bool) -> c_int {
    table.iter().fold(0, |done, &(mac, linux)| {
        let (from, to) = if from_linux { (linux, mac) } else { (mac, linux) };
        if value & from != 0 { done | to } else { done }
    })
}

/// The `IFF_*` of an interface: the same but for `MULTICAST`.
#[no_mangle]
pub extern "C" fn capdroid_interface_flags_to_linux(flags: c_int) -> c_int {
    flags & 0x3ff | if flags & 0x8000 != 0 { 0x1000 } else { 0 }
}

// ---- names of the Unix domain

/// Where `sun_path` begins, and how long it is.
const PATH_AT: usize = 2;
const PATH_MAX: usize = 104;

/// The folder that stands for Linux's abstract namespace: one per user, so that the apps of one user find each other's names.
fn abstract_folder() -> String {
    format!("/tmp/.capdroid-{}", unsafe { getuid() })
}

fn abstract_file(name: &[u8]) -> String {
    let hash = name.iter().fold(0xcbf29ce484222325u64, |h, &b| (h ^ b as u64).wrapping_mul(0x100000001b3));
    format!("{}/{hash:016x}", abstract_folder())
}

/// Whether an IPv6 address is given to an IPv4 socket. Java does that with its IPv4 addresses, mapped, and takes the IPv4 one when told
/// `EAFNOSUPPORT`, as Linux tells it. macOS says other things of it, or reads the address as an IPv4 one.
unsafe fn wrong_family(fd: c_int, to: *const c_void, length: c_uint) -> bool {
    if to.is_null() || length < 24 || *to.cast::<u8>().add(1) as c_int != AF_INET6 {
        return false;
    }
    // Only `::`, `::1` and the mapped ones begin with ten zeros: the address of a `sockaddr_in6` is at 8.
    if std::slice::from_raw_parts(to.cast::<u8>().add(8), 10).iter().any(|&b| b != 0) {
        return false;
    }
    let mut own = [0u64; 16];
    let mut size = 128;
    getsockname(fd, own.as_mut_ptr().cast(), &mut size) == 0 && *own.as_ptr().cast::<u8>().add(1) as c_int == AF_INET
}

/// An address as given to `bind`, `connect` or `sendto`. An abstract name (a `sun_path` that begins with 0) becomes a socket file in
/// `abstract_folder`, beside which the name itself is written down for `capdroid_unix_name`.
struct Address {
    bytes: [u8; PATH_AT + PATH_MAX],
    length: c_uint,
    file: Option<String>,
}

unsafe fn address(from: *const c_void, length: c_uint) -> Option<Address> {
    if from.is_null() || (length as usize) <= PATH_AT {
        return None;
    }
    let from = std::slice::from_raw_parts(from.cast::<u8>(), length as usize);
    if from[1] as c_int != AF_UNIX || from[PATH_AT] != 0 {
        return None;
    }
    let name = &from[PATH_AT + 1..];
    let file = abstract_file(name);
    let mut bytes = [0; PATH_AT + PATH_MAX];
    bytes[1] = AF_UNIX as u8;
    bytes[PATH_AT..PATH_AT + file.len()].copy_from_slice(file.as_bytes());
    let _ = std::fs::create_dir(abstract_folder());
    Some(Address { bytes, length: (PATH_AT + file.len() + 1) as c_uint, file: Some(file) })
}

#[no_mangle]
pub unsafe extern "C" fn capdroid_java_bind(fd: c_int, to: *const c_void, length: c_uint) -> c_int {
    if wrong_family(fd, to, length) {
        return fail(EAFNOSUPPORT);
    }
    let Some(new) = address(to, length) else { return bind(fd, to, length) };
    let file = new.file.as_deref().unwrap_or_default();
    // Linux forgets the name when the socket is closed. Here the file stays: nobody answering there means it is free.
    let (mut kind, mut size): (c_int, c_uint) = (0, 4);
    getsockopt(fd, SOL_SOCKET, 0x1008, (&mut kind as *mut c_int).cast(), &mut size);
    // A probe of the other kind: a listener would count one of its own kind among those that wait for it.
    let probe = socket(AF_UNIX, if kind == 2 { 1 } else { 2 }, 0);
    if probe >= 0 {
        if connect(probe, new.bytes.as_ptr().cast(), new.length) != 0 && *__error() == ECONNREFUSED {
            let _ = std::fs::remove_file(file);
        }
        close(probe);
    }
    let name = std::slice::from_raw_parts(to.cast::<u8>().add(PATH_AT + 1), length as usize - PATH_AT - 1);
    if let Err(error) = std::fs::write(format!("{file}.name"), name) {
        return fail(error.raw_os_error().unwrap_or(EINVAL));
    }
    bind(fd, new.bytes.as_ptr().cast(), new.length)
}

/// No such name is "connection refused" for an abstract one, and no missing file.
unsafe fn refused(done: isize) -> isize {
    if done < 0 && *__error() == ENOENT {
        *__error() = ECONNREFUSED;
    }
    done
}

#[no_mangle]
pub unsafe extern "C" fn capdroid_java_connect(fd: c_int, to: *const c_void, length: c_uint) -> c_int {
    if *to.cast::<u8>().add(1) == 0 {
        // AF_UNSPEC ends a datagram socket's connection. macOS does that and then says the address is wrong.
        let none = [0u8; 16];
        let done = connect(fd, none.as_ptr().cast(), 16);
        return if done != 0 && (*__error() == EAFNOSUPPORT || *__error() == EINVAL) { 0 } else { done };
    }
    if wrong_family(fd, to, length) {
        return fail(EAFNOSUPPORT);
    }
    match address(to, length) {
        Some(new) => refused(connect(fd, new.bytes.as_ptr().cast(), new.length) as isize) as c_int,
        None => connect(fd, to, length),
    }
}

#[no_mangle]
pub unsafe extern "C" fn capdroid_java_sendto(fd: c_int, from: *const c_void, n: usize, flags: c_int, to: *const c_void, length: c_uint) -> isize {
    let flags = capdroid_message_flags_from_linux(flags);
    if wrong_family(fd, to, length) {
        return fail(EAFNOSUPPORT) as isize;
    }
    match address(to, length) {
        Some(new) => refused(sendto(fd, from, n, flags, new.bytes.as_ptr().cast(), new.length)),
        None => sendto(fd, from, n, flags, to, length),
    }
}

#[no_mangle]
pub unsafe extern "C" fn capdroid_java_recvfrom(fd: c_int, to: *mut c_void, n: usize, flags: c_int, from: *mut c_void, length: *mut c_uint) -> isize {
    recvfrom(fd, to, n, capdroid_message_flags_from_linux(flags), from, length)
}

/// What `sun_path` holds for Java, from what macOS says of a socket's address. `to` has room for `room` bytes; returns how many are used:
/// none for a socket without a name, a path and its 0, or a 0 and an abstract name.
#[no_mangle]
pub unsafe extern "C" fn capdroid_unix_name(path: *const u8, length: usize, to: *mut u8, room: usize) -> usize {
    let path = std::slice::from_raw_parts(path, length.min(PATH_MAX));
    let path = &path[..path.iter().position(|&b| b == 0).unwrap_or(path.len())];
    let mut name = path.to_vec();
    if !path.is_empty() {
        if path.starts_with(abstract_folder().as_bytes()) {
            if let Ok(written) = std::fs::read(format!("{}.name", String::from_utf8_lossy(path))) {
                name = [&[0], &written[..]].concat();
            }
        } else {
            name.push(0);
        }
    }
    let n = name.len().min(room);
    std::slice::from_raw_parts_mut(to, n).copy_from_slice(&name[..n]);
    n
}

// ---- poll, fcntl, mmap, ioctl, the rest

/// The events of `poll`: `IN PRI OUT ERR HUP NVAL RDNORM RDBAND` are the same; `WRNORM` and `WRBAND` are not.
fn poll_events(linux: i16) -> i16 {
    linux & 0xff | if linux & 0x100 != 0 { 4 } else { 0 } | if linux & 0x200 != 0 { 0x100 } else { 0 }
}

fn poll_results(mac: i16, asked: i16) -> i16 {
    mac & 0xff & !(4 & !asked) | if mac & 4 != 0 { asked & 0x100 } else { 0 } | if mac & 0x100 != 0 { 0x200 } else { 0 }
}

#[no_mangle]
pub unsafe extern "C" fn capdroid_java_poll(fds: *mut pollfd, n: c_uint, milliseconds: c_int) -> c_int {
    let fds = std::slice::from_raw_parts_mut(fds, n as usize);
    let asked: Vec<i16> = fds.iter().map(|f| f.events).collect();
    for f in fds.iter_mut() {
        f.events = poll_events(f.events);
    }
    let done = poll(fds.as_mut_ptr(), n, milliseconds);
    for (f, asked) in fds.iter_mut().zip(asked) {
        f.events = asked;
        f.revents = poll_results(f.revents, asked);
    }
    done
}

/// Flags of a file's status, as `open` takes them and `F_GETFL` gives them: `APPEND NONBLOCK DSYNC`, as (macOS, Linux).
const STATUS: [(c_int, c_int); 3] = [(0x8, 0o2000), (0x4, 0o4000), (0x400000, 0o10000)];

/// `fcntl` with the commands that take a number or nothing. Record locks take a structure, which Java has no way to give.
#[no_mangle]
pub unsafe extern "C" fn capdroid_java_fcntl(fd: c_int, command: c_int, argument: c_int) -> c_int {
    match command {
        0..=2 => fcntl(fd, command, argument), // DUPFD GETFD SETFD
        3 => {
            let flags = fcntl(fd, F_GETFL);
            if flags < 0 { flags } else { flags & 3 | bits(&STATUS, flags, false) }
        }
        4 => fcntl(fd, F_SETFL, bits(&STATUS, argument, true)),
        8 => fcntl(fd, 6, argument),          // SETOWN
        9 => fcntl(fd, 5),                    // GETOWN
        1030 => fcntl(fd, 67, argument),      // DUPFD_CLOEXEC
        _ => fail(EINVAL),
    }
}

/// `mmap`, whose flags differ: `SHARED PRIVATE FIXED` are the same, `ANONYMOUS` is not, and `POPULATE` and the like are only advice.
#[no_mangle]
pub unsafe extern "C" fn capdroid_java_mmap(at: *mut c_void, length: usize, protection: c_int, flags: c_int, fd: c_int, offset: i64) -> *mut c_void {
    let anonymous = if flags & 0x20 != 0 { MAP_ANON } else { 0 };
    mmap(at, length, protection, flags & (1 | MAP_PRIVATE | MAP_FIXED) | anonymous, if anonymous != 0 { -1 } else { fd }, offset)
}

/// Linux's `MS_ASYNC` 1, `MS_INVALIDATE` 2 and `MS_SYNC` 4; macOS's `MS_SYNC` is 0x10.
#[no_mangle]
pub unsafe extern "C" fn capdroid_java_msync(at: *mut c_void, length: usize, flags: c_int) -> c_int {
    if flags & !7 != 0 {
        return fail(EINVAL);
    }
    msync(at, length, flags & 3 | if flags & 4 != 0 { 0x10 } else { 0 })
}

/// `NORMAL RANDOM SEQUENTIAL WILLNEED` are the same, `DONTNEED` gives back zeros as on Linux, `FREE` is 5 here.
#[no_mangle]
pub unsafe extern "C" fn capdroid_java_madvise(at: *mut c_void, length: usize, advice: c_int) -> c_int {
    match advice {
        0..=4 => crate::memory::capdroid_madvise(at, length, advice),
        8 => madvise(at, length, 5),
        _ => fail(EINVAL),
    }
}

#[no_mangle]
pub unsafe extern "C" fn capdroid_java_ioctl(fd: c_int, command: c_int, argument: *mut c_void) -> c_int {
    let mac: u64 = match command {
        0x541b => 0x4004667f, // FIONREAD
        0x5411 => {
            // TIOCOUTQ
            let mut size: c_uint = 4;
            return getsockopt(fd, SOL_SOCKET, 0x1024 /* SO_NWRITE */, argument, &mut size);
        }
        0x8915 => 0xc0206921, // SIOCGIFADDR
        0x8917 => 0xc0206922, // SIOCGIFDSTADDR
        0x8919 => 0xc0206923, // SIOCGIFBRDADDR
        0x891b => 0xc0206925, // SIOCGIFNETMASK
        _ => return fail(ENOTTY),
    };
    ioctl(fd, mac, argument)
}

#[no_mangle]
pub extern "C" fn capdroid_wait_options_from_linux(options: c_int) -> c_int {
    options & 3 | if options & 8 != 0 { 0x10 } else { 0 } // NOHANG UNTRACED, CONTINUED
}

/// `XATTR_CREATE` and `XATTR_REPLACE`: 1 and 2 on Linux, 2 and 4 here.
#[no_mangle]
pub extern "C" fn capdroid_xattr_flags_from_linux(flags: c_int) -> c_int {
    (flags & 3) << 1
}

/// `RLIMIT_*`: the first five are the same, then each system has its own order.
#[no_mangle]
pub extern "C" fn capdroid_resource_from_linux(resource: c_int) -> c_int {
    match resource {
        0..=4 => resource,
        5 | 9 => 5, // RSS, AS
        6 => 7,     // NPROC
        7 => 8,     // NOFILE
        8 => 6,     // MEMLOCK
        _ => -1,
    }
}

/// The names of `sysconf` as Android's C library numbers them, and as macOS does.
const SYSCONF: [(&str, c_int, c_int); 89] = [
    ("_SC_2_CHAR_TERM", 16, 20), ("_SC_2_C_BIND", 13, 18), ("_SC_2_C_DEV", 14, 19),
    ("_SC_2_C_VERSION", 15, 18), ("_SC_2_FORT_DEV", 17, 21), ("_SC_2_FORT_RUN", 18, 22),
    ("_SC_2_LOCALEDEF", 19, 23), ("_SC_2_SW_DEV", 20, 24), ("_SC_2_UPE", 21, 25),
    ("_SC_2_VERSION", 22, 17), ("_SC_AIO_LISTIO_MAX", 46, 42), ("_SC_AIO_MAX", 47, 43),
    ("_SC_ARG_MAX", 0, 1), ("_SC_ASYNCHRONOUS_IO", 57, 28), ("_SC_ATEXIT_MAX", 37, 107),
    ("_SC_AVPHYS_PAGES", 99, 200), ("_SC_BC_BASE_MAX", 1, 9), ("_SC_BC_DIM_MAX", 2, 10),
    ("_SC_BC_SCALE_MAX", 3, 11), ("_SC_BC_STRING_MAX", 4, 12), ("_SC_CHILD_MAX", 5, 2),
    ("_SC_CLK_TCK", 6, 3), ("_SC_COLL_WEIGHTS_MAX", 7, 13), ("_SC_DELAYTIMER_MAX", 49, 45),
    ("_SC_EXPR_NEST_MAX", 8, 14), ("_SC_FSYNC", 58, 38), ("_SC_GETGR_R_SIZE_MAX", 71, 70),
    ("_SC_GETPW_R_SIZE_MAX", 72, 71), ("_SC_IOV_MAX", 38, 56), ("_SC_JOB_CONTROL", 23, 6),
    ("_SC_LINE_MAX", 9, 15), ("_SC_LOGIN_NAME_MAX", 73, 73), ("_SC_MAPPED_FILES", 59, 47),
    ("_SC_MEMLOCK", 60, 30), ("_SC_MEMLOCK_RANGE", 61, 31), ("_SC_MEMORY_PROTECTION", 62, 32),
    ("_SC_MESSAGE_PASSING", 63, 33), ("_SC_MQ_OPEN_MAX", 50, 46), ("_SC_MQ_PRIO_MAX", 51, 75),
    ("_SC_NGROUPS_MAX", 10, 4), ("_SC_NPROCESSORS_CONF", 96, 57), ("_SC_NPROCESSORS_ONLN", 97, 58),
    ("_SC_OPEN_MAX", 11, 5), ("_SC_PAGESIZE", 39, 29), ("_SC_PAGE_SIZE", 40, 29),
    ("_SC_PASS_MAX", 12, 131), ("_SC_PHYS_PAGES", 98, 200), ("_SC_PRIORITIZED_IO", 64, 34),
    ("_SC_PRIORITY_SCHEDULING", 65, 35), ("_SC_REALTIME_SIGNALS", 66, 36), ("_SC_RE_DUP_MAX", 26, 16),
    ("_SC_RTSIG_MAX", 52, 48), ("_SC_SAVED_IDS", 24, 7), ("_SC_SEMAPHORES", 67, 37),
    ("_SC_SEM_NSEMS_MAX", 53, 49), ("_SC_SEM_VALUE_MAX", 54, 50), ("_SC_SHARED_MEMORY_OBJECTS", 68, 39),
    ("_SC_SIGQUEUE_MAX", 55, 51), ("_SC_STREAM_MAX", 27, 26), ("_SC_SYNCHRONIZED_IO", 69, 40),
    ("_SC_THREADS", 79, 96), ("_SC_THREAD_ATTR_STACKADDR", 80, 82), ("_SC_THREAD_ATTR_STACKSIZE", 81, 83),
    ("_SC_THREAD_DESTRUCTOR_ITERATIONS", 74, 85), ("_SC_THREAD_KEYS_MAX", 75, 86), ("_SC_THREAD_PRIORITY_SCHEDULING", 82, 89),
    ("_SC_THREAD_PRIO_INHERIT", 83, 87), ("_SC_THREAD_PRIO_PROTECT", 84, 88), ("_SC_THREAD_SAFE_FUNCTIONS", 85, 91),
    ("_SC_THREAD_STACK_MIN", 76, 93), ("_SC_THREAD_THREADS_MAX", 77, 94), ("_SC_TIMERS", 70, 41),
    ("_SC_TIMER_MAX", 56, 52), ("_SC_TTY_NAME_MAX", 78, 101), ("_SC_TZNAME_MAX", 28, 27),
    ("_SC_VERSION", 25, 8), ("_SC_XBS5_ILP32_OFF32", 42, 122), ("_SC_XBS5_ILP32_OFFBIG", 43, 123),
    ("_SC_XBS5_LP64_OFF64", 44, 124), ("_SC_XBS5_LPBIG_OFFBIG", 45, 125), ("_SC_XOPEN_CRYPT", 29, 108),
    ("_SC_XOPEN_ENH_I18N", 30, 109), ("_SC_XOPEN_LEGACY", 36, 110), ("_SC_XOPEN_REALTIME", 34, 111),
    ("_SC_XOPEN_REALTIME_THREADS", 35, 112), ("_SC_XOPEN_SHM", 31, 113), ("_SC_XOPEN_UNIX", 41, 115),
    ("_SC_XOPEN_VERSION", 32, 116), ("_SC_XOPEN_XCU_VERSION", 33, 121),
];

/// The constants that Android's build takes from its C headers, which here are macOS's: what `OsConstants` should hold instead.
#[no_mangle]
pub unsafe extern "C" fn capdroid_linux_constant(name: *const c_char, mac: c_int) -> c_int {
    let name = CStr::from_ptr(name).to_bytes();
    match name {
        b"F_GETLK" | b"F_GETLK64" => 5,
        b"F_SETLK" | b"F_SETLK64" => 6,
        b"F_SETLKW" | b"F_SETLKW64" => 7,
        b"O_NOFOLLOW" => 0o100000,
        b"O_DIRECT" => 0o200000,
        _ => SYSCONF.iter().find(|s| s.0.as_bytes() == name).map_or(mac, |s| s.1),
    }
}

#[no_mangle]
pub unsafe extern "C" fn capdroid_java_sysconf(name: c_int) -> c_long {
    match SYSCONF.iter().find(|s| s.1 == name) {
        Some(&(_, _, mac)) if mac >= 0 => sysconf(mac),
        _ => {
            *__error() = EINVAL;
            -1
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn numbers_go_there_and_back() {
        for linux in [2, 11, 39, 40, 95, 98, 111, 115] {
            assert_eq!(capdroid_errno_to_linux(capdroid_errno_from_linux(linux)), linux);
        }
        assert_eq!((capdroid_errno_to_linux(35), capdroid_signal_to_linux(30), capdroid_wait_status_to_linux(9)), (11, 10, 9));
        assert_eq!(capdroid_wait_status_to_linux(30), 10);
        assert_eq!(option(1, 2), Some((SOL_SOCKET, 4)));
        assert_eq!(option(1, 99), None);
    }

    #[test]
    fn an_abstract_name_comes_back_as_it_went() {
        let mut given = vec![0, AF_UNIX as u8, 0];
        given.extend_from_slice(format!("capdroid test {}", std::process::id()).as_bytes());
        unsafe {
            let made = address(given.as_ptr().cast(), given.len() as c_uint).unwrap();
            let file = made.file.unwrap();
            std::fs::write(format!("{file}.name"), &given[3..]).unwrap();
            let mut back = [0; 108];
            let n = capdroid_unix_name(made.bytes.as_ptr().add(PATH_AT), PATH_MAX, back.as_mut_ptr(), back.len());
            assert_eq!(&back[..n], &given[2..]);
            std::fs::remove_file(format!("{file}.name")).unwrap();
        }
    }
}
