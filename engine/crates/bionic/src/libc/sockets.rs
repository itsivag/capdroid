//! Sockets and names on the network. macOS's addresses begin with their length and number the families and options differently.
use super::errno::{self, fail, sys, to_linux};
use super::{files, Table};
use crate::mac::*;
use crate::table;
use std::collections::{HashMap, VecDeque};
use std::hash::{Hash, Hasher};
use std::sync::{Arc, Mutex, OnceLock};

extern "C" {
    #[link_name = "bind"]
    fn mac_bind(fd: c_int, address: *const u8, length: u32) -> c_int;
    #[link_name = "connect"]
    fn mac_connect(fd: c_int, address: *const u8, length: u32) -> c_int;
    #[link_name = "accept"]
    fn mac_accept(fd: c_int, address: *mut u8, length: *mut u32) -> c_int;
    #[link_name = "getsockname"]
    fn mac_getsockname(fd: c_int, address: *mut u8, length: *mut u32) -> c_int;
    #[link_name = "getpeername"]
    fn mac_getpeername(fd: c_int, address: *mut u8, length: *mut u32) -> c_int;
    #[link_name = "sendto"]
    fn mac_sendto(fd: c_int, from: *const c_void, n: usize, flags: c_int, address: *const u8, length: u32) -> isize;
    #[link_name = "recvfrom"]
    fn mac_recvfrom(fd: c_int, to: *mut c_void, n: usize, flags: c_int, address: *mut u8, length: *mut u32) -> isize;
    #[link_name = "sendmsg"]
    fn mac_sendmsg(fd: c_int, message: *const MacMessage, flags: c_int) -> isize;
    #[link_name = "recvmsg"]
    fn mac_recvmsg(fd: c_int, message: *mut MacMessage, flags: c_int) -> isize;
    #[link_name = "setsockopt"]
    fn mac_setsockopt(fd: c_int, level: c_int, name: c_int, value: *const c_void, length: u32) -> c_int;
    #[link_name = "getsockopt"]
    fn mac_getsockopt(fd: c_int, level: c_int, name: c_int, value: *mut c_void, length: *mut u32) -> c_int;
    #[link_name = "poll"]
    fn mac_poll(all: *mut [u32; 2], n: u32, timeout: c_int) -> c_int;
    fn listen(fd: c_int, backlog: c_int) -> c_int;
    fn shutdown(fd: c_int, how: c_int) -> c_int;
    fn select(n: c_int, read: *mut c_void, write: *mut c_void, error: *mut c_void, limit: *mut [i64; 2]) -> c_int;
    fn getpeereid(fd: c_int, user: *mut u32, group: *mut u32) -> c_int;
    fn getpid() -> c_int;
    fn getuid() -> u32;
    fn getgid() -> u32;
    #[link_name = "getaddrinfo"]
    fn mac_getaddrinfo(node: *const c_char, service: *const c_char, hints: *const AddrInfo, result: *mut *mut AddrInfo) -> c_int;
    #[link_name = "freeaddrinfo"]
    fn mac_freeaddrinfo(list: *mut AddrInfo);
    fn gai_strerror(e: c_int) -> *const c_char;
    #[link_name = "getnameinfo"]
    fn mac_getnameinfo(a: *const u8, n: u32, host: *mut c_char, host_n: u32, service: *mut c_char, service_n: u32, flags: c_int) -> c_int;
    fn gethostbyname(name: *const c_char) -> *mut HostEntry;
    fn gethostbyname2(name: *const c_char, family: c_int) -> *mut HostEntry;
    fn gethostbyaddr(address: *const c_void, length: u32, family: c_int) -> *mut HostEntry;
    static mut h_errno: c_int;
    fn inet_ntop(family: c_int, from: *const c_void, to: *mut c_char, n: u32) -> *const c_char;
    fn inet_pton(family: c_int, from: *const c_char, to: *mut c_void) -> c_int;
    #[link_name = "getifaddrs"]
    fn mac_getifaddrs(list: *mut *mut Interface) -> c_int;
    #[link_name = "freeifaddrs"]
    fn mac_freeifaddrs(list: *mut Interface);
}

const UNIX: c_int = 1;
const INET: c_int = 2;
const INET6: c_int = 10;
const MAC_INET6: c_int = 30;
const DGRAM: c_int = 2;
const SEQPACKET: c_int = 5;
const TYPE_MASK: c_int = 0xf;
/// Linux `SO_PASSCRED` and `SCM_CREDENTIALS`.
const PASSCRED: c_int = 16;
const CREDENTIALS: c_int = 2;

/// What macOS does not keep for a socket the guest asked for.
#[derive(Clone, Copy, Default)]
struct Asked {
    /// macOS has no `AF_UNIX` `SOCK_SEQPACKET`. A connected datagram socket keeps the message boundary Chromium's crash socket needs.
    seqpacket: bool,
    passcred: bool,
}

fn asked() -> &'static Mutex<HashMap<c_int, Asked>> {
    static ASKED: OnceLock<Mutex<HashMap<c_int, Asked>>> = OnceLock::new();
    ASKED.get_or_init(|| Mutex::new(HashMap::new()))
}

fn unix_seqpacket(family: c_int, kind: c_int) -> bool {
    family == UNIX && kind & TYPE_MASK == SEQPACKET
}

fn host_kind(family: c_int, kind: c_int) -> c_int {
    if unix_seqpacket(family, kind) { kind & !TYPE_MASK | DGRAM } else { kind }
}

fn opened(fd: c_int, seqpacket: bool) {
    let mut all = asked().lock().unwrap();
    if seqpacket {
        all.insert(fd, Asked { seqpacket: true, passcred: false });
    } else {
        all.remove(&fd);
    }
}

fn state(fd: c_int) -> Asked {
    asked().lock().unwrap().get(&fd).copied().unwrap_or_default()
}

fn peers() -> &'static Mutex<HashMap<c_int, c_int>> {
    static ALL: OnceLock<Mutex<HashMap<c_int, c_int>>> = OnceLock::new();
    ALL.get_or_init(|| Mutex::new(HashMap::new()))
}

type Held = Arc<Mutex<super::files::Memfd>>;
fn incoming() -> &'static Mutex<HashMap<c_int, Arc<Mutex<VecDeque<Option<Held>>>>>> {
    static ALL: OnceLock<Mutex<HashMap<c_int, Arc<Mutex<VecDeque<Option<Held>>>>>>> = OnceLock::new();
    ALL.get_or_init(|| Mutex::new(HashMap::new()))
}

/// A descriptor the guest closed no longer carries what was asked of the socket.
pub fn fd_closed(fd: c_int) {
    asked().lock().unwrap().remove(&fd);
    let peer = peers().lock().unwrap().remove(&fd);
    if let Some(peer) = peer {
        peers().lock().unwrap().remove(&peer);
    }
    incoming().lock().unwrap().remove(&fd);
}

/// `dup` and `fcntl(F_DUPFD)` give the new descriptor the same socket.
pub fn fd_copied(from: c_int, to: c_int) {
    if from == to || to < 0 {
        return;
    }
    let mut all = asked().lock().unwrap();
    match all.get(&from).copied() {
        Some(s) => {
            all.insert(to, s);
        }
        None => {
            all.remove(&to);
        }
    }
    drop(all);
    let peer = peers().lock().unwrap().get(&from).copied();
    if let Some(peer) = peer {
        peers().lock().unwrap().insert(to, peer);
    } else {
        peers().lock().unwrap().remove(&to);
    }
    let queue = incoming().lock().unwrap().get(&from).cloned();
    if let Some(queue) = queue {
        incoming().lock().unwrap().insert(to, queue);
    } else {
        incoming().lock().unwrap().remove(&to);
    }
}

fn mac_family(linux: c_int) -> Option<c_int> {
    match linux {
        0..=2 => Some(linux),
        INET6 => Some(MAC_INET6),
        _ => None,
    }
}

/// An address as macOS wants it: room, and how much of it is used.
struct Address {
    bytes: [u8; 128],
    length: u32,
}

unsafe fn to_mac(from: *const u8, length: u32) -> Result<Address, c_int> {
    let mut a = Address { bytes: [0; 128], length };
    if from.is_null() || length < 2 {
        return Err(errno::EINVAL);
    }
    let family = *(from as *const u16) as c_int;
    let from = std::slice::from_raw_parts(from, length.min(128) as usize);
    let Some(mac) = mac_family(family) else { return Err(errno::EAFNOSUPPORT) };
    if family == UNIX {
        let path = &from[2..];
        let path = if path.first() == Some(&0) {
            // a name that is no file (Linux's "abstract" names): one in a folder that all processes see stands for it
            let mut hash = std::hash::DefaultHasher::new();
            path.hash(&mut hash);
            format!("/tmp/.capdroid-{:016x}", hash.finish()).into_bytes()
        } else {
            let end = path.iter().position(|&c| c == 0).unwrap_or(path.len());
            let guest = std::ffi::CString::new(&path[..end]).unwrap();
            files::path(guest.as_ptr()).to_bytes().to_vec()
        };
        if path.len() > 103 {
            return Err(errno::ENAMETOOLONG);
        }
        a.bytes[2..2 + path.len()].copy_from_slice(&path);
        a.length = if path.is_empty() { 2 } else { 106 };
    } else {
        a.bytes[..from.len()].copy_from_slice(from);
    }
    (a.bytes[0], a.bytes[1]) = (a.length as u8, mac as u8);
    Ok(a)
}

/// Writes a macOS address as a Linux one, as far as there is room.
unsafe fn from_mac(a: &Address, to: *mut u8, room: *mut u32) {
    if to.is_null() || room.is_null() {
        return;
    }
    let mut bytes = a.bytes;
    let length = a.length.min(128) as usize;
    if length >= 2 {
        let family = if bytes[1] as c_int == MAC_INET6 { INET6 } else { bytes[1] as c_int };
        (bytes[0], bytes[1]) = (family as u8, 0);
    }
    std::ptr::copy_nonoverlapping(bytes.as_ptr(), to, length.min(*room as usize));
    *room = length as u32;
}

/// Runs a call that fills an address in.
unsafe fn receive<T: errno::Returned>(to: *mut u8, room: *mut u32, f: impl FnOnce(*mut u8, *mut u32) -> T) -> T {
    let mut a = Address { bytes: [0; 128], length: 128 };
    let r = sys(f(a.bytes.as_mut_ptr(), &mut a.length));
    if !r.failed() {
        from_mac(&a, to, room);
    }
    r
}

unsafe extern "C" fn socket(family: c_int, kind: c_int, protocol: c_int) -> c_int {
    match mac_family(family) {
        Some(f) => {
            let seq = unix_seqpacket(family, kind);
            let fd = sys(capdroid_linux::sockets::capdroid_socket(f, host_kind(family, kind), protocol));
            if fd >= 0 {
                opened(fd, seq);
            }
            fd
        }
        None => fail(errno::EAFNOSUPPORT),
    }
}

unsafe extern "C" fn socketpair(family: c_int, kind: c_int, protocol: c_int, fds: *mut c_int) -> c_int {
    match mac_family(family) {
        Some(f) => {
            let seq = unix_seqpacket(family, kind);
            let made = sys(capdroid_linux::sockets::capdroid_socketpair(f, host_kind(family, kind), protocol, fds));
            if made == 0 {
                opened(*fds, seq);
                opened(*fds.add(1), seq);
                let (a, b) = (*fds, *fds.add(1));
                peers().lock().unwrap().insert(a, b);
                peers().lock().unwrap().insert(b, a);
                incoming().lock().unwrap().insert(a, Arc::new(Mutex::new(VecDeque::new())));
                incoming().lock().unwrap().insert(b, Arc::new(Mutex::new(VecDeque::new())));
            }
            made
        }
        None => fail(errno::EAFNOSUPPORT),
    }
}

unsafe extern "C" fn bind(fd: c_int, address: *const u8, length: u32) -> c_int {
    match to_mac(address, length) {
        Ok(a) => sys(mac_bind(fd, a.bytes.as_ptr(), a.length)),
        Err(e) => fail(e),
    }
}

unsafe extern "C" fn connect(fd: c_int, address: *const u8, length: u32) -> c_int {
    match to_mac(address, length) {
        Ok(a) => sys(mac_connect(fd, a.bytes.as_ptr(), a.length)),
        Err(e) => fail(e),
    }
}

unsafe extern "C" fn accept(fd: c_int, to: *mut u8, room: *mut u32) -> c_int {
    let got = receive(to, room, |a, n| mac_accept(fd, a, n));
    if got >= 0 {
        opened(got, state(fd).seqpacket);
    }
    got
}

unsafe extern "C" fn accept4(fd: c_int, to: *mut u8, room: *mut u32, flags: c_int) -> c_int {
    let got = receive(to, room, |a, n| capdroid_linux::sockets::accept4(fd, a.cast(), n, flags));
    if got >= 0 {
        opened(got, state(fd).seqpacket);
    }
    got
}

unsafe extern "C" fn getsockname(fd: c_int, to: *mut u8, room: *mut u32) -> c_int {
    receive(to, room, |a, n| mac_getsockname(fd, a, n))
}

unsafe extern "C" fn getpeername(fd: c_int, to: *mut u8, room: *mut u32) -> c_int {
    receive(to, room, |a, n| mac_getpeername(fd, a, n))
}

unsafe extern "C" fn do_listen(fd: c_int, backlog: c_int) -> c_int {
    sys(listen(fd, backlog))
}
unsafe extern "C" fn do_shutdown(fd: c_int, how: c_int) -> c_int {
    sys(shutdown(fd, how))
}

/// Linux's `MSG_` bits and macOS's
const MESSAGE: &[(c_int, c_int)] = &[(1, 1), (2, 2), (4, 4), (8, 0x20), (0x20, 0x10), (0x40, 0x80), (0x80, 8), (0x100, 0x40), (0x4000, 0x80000)];

fn mac_message(linux: c_int) -> c_int {
    MESSAGE.iter().filter(|f| linux & f.0 != 0).fold(0, |m, f| m | f.1)
}
fn linux_message(mac: c_int) -> c_int {
    MESSAGE.iter().filter(|f| mac & f.1 != 0).fold(0, |l, f| l | f.0)
}

pub unsafe extern "C" fn sendto(fd: c_int, from: *const c_void, n: usize, flags: c_int, to: *const c_void, length: u32) -> isize {
    if to.is_null() {
        return sys(mac_sendto(fd, from, n, mac_message(flags), std::ptr::null(), 0));
    }
    match to_mac(to.cast(), length) {
        Ok(a) => sys(mac_sendto(fd, from, n, mac_message(flags), a.bytes.as_ptr(), a.length)),
        Err(e) => fail(e),
    }
}

pub unsafe extern "C" fn recvfrom(fd: c_int, to: *mut c_void, n: usize, flags: c_int, from: *mut c_void, room: *mut u32) -> isize {
    receive(from.cast(), room, |a, l| mac_recvfrom(fd, to, n, mac_message(flags), a, l))
}

unsafe extern "C" fn send(fd: c_int, from: *const c_void, n: usize, flags: c_int) -> isize {
    sendto(fd, from, n, flags, std::ptr::null(), 0)
}
unsafe extern "C" fn recv(fd: c_int, to: *mut c_void, n: usize, flags: c_int) -> isize {
    sys(mac_recvfrom(fd, to, n, mac_message(flags), std::ptr::null_mut(), std::ptr::null_mut()))
}

// ---- messages with more in them: descriptors are the only extra that is passed on

/// Linux's `struct msghdr`.
#[repr(C)]
struct Message {
    name: *mut u8,
    name_length: u32,
    parts: *mut c_void,
    part_count: usize,
    control: *mut u8,
    control_length: usize,
    flags: c_int,
}

#[repr(C)]
struct MacMessage {
    name: *mut u8,
    name_length: u32,
    parts: *mut c_void,
    part_count: c_int,
    control: *mut u8,
    control_length: u32,
    flags: c_int,
}

unsafe extern "C" fn sendmsg(fd: c_int, m: *const Message, flags: c_int) -> isize {
    let m = &*m;
    // macOS's headers are 12 bytes and its records begin at multiples of 4
    let mut control: Vec<u32> = vec![];
    let mut passed: Vec<c_int> = vec![];
    let mut at = 0;
    while !m.control.is_null() && at + 16 <= m.control_length {
        let record = m.control.add(at);
        let (length, level, kind) = (*(record as *const usize), *(record.add(8) as *const c_int), *(record.add(12) as *const c_int));
        if length < 16 || at + length > m.control_length {
            break;
        }
        if level != 1 || kind != 1 {
            return fail(errno::EINVAL);
        }
        let n = (length - 16) / 4;
        control.extend([12 + 4 * n as u32, 0xffff, 1]);
        control.extend_from_slice(std::slice::from_raw_parts(record.add(16) as *const u32, n));
        passed.extend(std::slice::from_raw_parts(record.add(16) as *const c_int, n));
        at += length.next_multiple_of(8);
    }
    let mut mac = MacMessage {
        name: std::ptr::null_mut(), name_length: 0, parts: m.parts, part_count: m.part_count as c_int,
        control: if control.is_empty() { std::ptr::null_mut() } else { control.as_mut_ptr().cast() },
        control_length: control.len() as u32 * 4, flags: 0,
    };
    let mut address;
    if !m.name.is_null() && m.name_length != 0 {
        address = match to_mac(m.name, m.name_length) {
            Ok(a) => a,
            Err(e) => return fail(e),
        };
        (mac.name, mac.name_length) = (address.bytes.as_mut_ptr(), address.length);
    }
    let sent = sys(mac_sendmsg(fd, &mac, mac_message(flags)));
    // The other end of the pair gets a new descriptor for the same memory file. macOS does not say which file that is.
    if sent >= 0 && !passed.is_empty() {
        if let Some(peer) = peers().lock().unwrap().get(&fd).copied() {
            if let Some(queue) = incoming().lock().unwrap().get(&peer).cloned() {
                let mut queue = queue.lock().unwrap();
                for one in passed {
                    queue.push_back(files::memfd_share(one));
                }
            }
        }
    }
    sent
}

unsafe extern "C" fn recvmsg(fd: c_int, m: *mut Message, flags: c_int) -> isize {
    let m = &mut *m;
    let mut address = Address { bytes: [0; 128], length: 128 };
    let mut control = vec![0u32; m.control_length / 4];
    let mut mac = MacMessage {
        name: address.bytes.as_mut_ptr(), name_length: 128, parts: m.parts, part_count: m.part_count as c_int,
        control: if control.is_empty() { std::ptr::null_mut() } else { control.as_mut_ptr().cast() },
        control_length: control.len() as u32 * 4, flags: 0,
    };
    // MSG_CMSG_CLOEXEC is done by hand
    let r = sys(mac_recvmsg(fd, &mut mac, mac_message(flags)));
    if r < 0 {
        return r;
    }
    address.length = mac.name_length;
    if !m.name.is_null() {
        from_mac(&address, m.name, &mut m.name_length);
    }
    m.flags = linux_message(mac.flags);
    let (mut at, mut used) = (0, 0);
    while at + 3 <= mac.control_length as usize / 4 {
        let (length, level, kind) = (control[at] as usize, control[at + 1], control[at + 2]);
        if length < 12 {
            break;
        }
        let n = (length - 12) / 4;
        if level == 0xffff && kind == 1 {
            let fds = &control[at + 3..at + 3 + n];
            let size = 16 + 4 * n;
            if used + size <= m.control_length {
                let record = m.control.add(used);
                *(record as *mut usize) = size;
                *(record.add(8) as *mut [c_int; 2]) = [1, 1];
                std::ptr::copy_nonoverlapping(fds.as_ptr(), record.add(16) as *mut u32, n);
                if let Some(queue) = incoming().lock().unwrap().get(&fd).cloned() {
                    let mut queue = queue.lock().unwrap();
                    for &one in fds {
                        if let Some(Some(held)) = queue.pop_front() {
                            files::memfd_adopt(one as c_int, held);
                        }
                    }
                }
                used += size.next_multiple_of(8).min(m.control_length - used);
            } else {
                fds.iter().for_each(|&f| {
                    super::events::close(f as c_int);
                });
                m.flags |= 8; // MSG_CTRUNC
            }
            if flags & 0x4000_0000 != 0 {
                fds.iter().for_each(|&f| {
                    files::fcntl(f as c_int, 2, 1);
                });
            }
        }
        at += length.div_ceil(4);
    }
    if state(fd).passcred {
        used = credentials(fd, m, used);
    }
    m.control_length = used;
    r
}

/// Linux delivers `SCM_CREDENTIALS` on a socket that asked for `SO_PASSCRED`.
unsafe fn credentials(fd: c_int, m: &mut Message, used: usize) -> usize {
    let mut pid = 0u32;
    let mut size = 4u32;
    if mac_getsockopt(fd, 0, 2, (&mut pid as *mut u32).cast(), &mut size) != 0 {
        return used;
    }
    // macOS answers LOCAL_PEERCRED on a stream socket, not on the datagram socket that stands in for SOCK_SEQPACKET.
    let (uid, gid) = if pid as c_int == getpid() {
        (getuid(), getgid())
    } else {
        #[repr(C)]
        struct Peer {
            version: u32,
            uid: u32,
            groups: i16,
            ids: [u32; 16],
        }
        let mut peer = Peer { version: 0, uid: 0, groups: 0, ids: [0; 16] };
        size = std::mem::size_of::<Peer>() as u32;
        if mac_getsockopt(fd, 0, 1, (&mut peer as *mut Peer).cast(), &mut size) == 0 {
            (peer.uid, peer.ids[0])
        } else {
            (getuid(), getgid())
        }
    };
    let record = 16 + 12;
    let room = used.next_multiple_of(8);
    if m.control.is_null() || room + record > m.control_length {
        m.flags |= 8;
        return used;
    }
    let at = m.control.add(room);
    *(at as *mut usize) = record;
    *(at.add(8) as *mut c_int) = 1;
    *(at.add(12) as *mut c_int) = CREDENTIALS;
    *(at.add(16) as *mut u32) = pid;
    *(at.add(20) as *mut u32) = uid;
    *(at.add(24) as *mut u32) = gid;
    room + record
}

/// The next record after `record` in Linux's layout.
unsafe extern "C" fn cmsg_nxthdr(m: *const Message, record: *const u8) -> *const u8 {
    let next = record.add((*(record as *const usize)).next_multiple_of(8));
    let end = (*m).control.add((*m).control_length);
    if *(record as *const usize) < 16 || next.add(16) > end as *const u8 {
        std::ptr::null()
    } else {
        next
    }
}

#[repr(C)]
struct Messages {
    message: Message,
    length: u32,
}

unsafe extern "C" fn sendmmsg(fd: c_int, all: *mut Messages, n: u32, flags: c_int) -> c_int {
    for i in 0..n as usize {
        let one = &mut *all.add(i);
        let r = sendmsg(fd, &one.message, flags);
        if r < 0 {
            return if i == 0 { -1 } else { i as c_int };
        }
        one.length = r as u32;
    }
    n as c_int
}

unsafe extern "C" fn recvmmsg(fd: c_int, all: *mut Messages, n: u32, flags: c_int, _limit: *const c_void) -> c_int {
    for i in 0..n as usize {
        let one = &mut *all.add(i);
        // MSG_WAITFORONE: only the first is waited for
        let more = if i > 0 && flags & 0x10000 != 0 { 0x40 } else { 0 };
        let r = recvmsg(fd, &mut one.message, flags & !0x10000 | more);
        if r < 0 {
            return if i == 0 { -1 } else { i as c_int };
        }
        one.length = r as u32;
    }
    n as c_int
}

// ---- options

/// macOS's level and name for Linux's.
fn option(level: c_int, name: c_int) -> Option<(c_int, c_int)> {
    let pick = |pairs: &[(c_int, c_int)]| pairs.iter().find(|p| p.0 == name).map(|p| p.1);
    Some(match level {
        1 => (0xffff, pick(&[(1, 1), (2, 4), (3, 0x1008), (4, 0x1007), (5, 0x10), (6, 0x20), (7, 0x1001), (8, 0x1002), (9, 8), (10, 0x100), (13, 0x1080), (15, 0x200), (18, 0x1004), (19, 0x1003), (20, 0x1006), (21, 0x1005), (30, 2)])?),
        0 => (0, pick(&[(1, 3), (2, 4), (32, 9), (33, 10), (34, 11), (35, 12), (36, 13)])?),
        6 => (6, pick(&[(1, 1), (2, 2), (4, 0x10), (5, 0x101), (6, 0x102)])?),
        17 => (17, name), // UDP
        41 => (41, pick(&[(16, 4), (17, 9), (18, 10), (19, 11), (20, 12), (21, 13), (26, 27), (67, 36)])?),
        _ => return None,
    })
}

unsafe extern "C" fn setsockopt(fd: c_int, level: c_int, name: c_int, value: *const c_void, length: u32) -> c_int {
    if level == 1 && name == PASSCRED {
        if value.is_null() || length < 4 {
            return fail(errno::EINVAL);
        }
        let on = *(value as *const c_int) != 0;
        let mut all = asked().lock().unwrap();
        all.entry(fd).or_default().passcred = on;
        return 0;
    }
    match option(level, name) {
        Some((l, n)) => sys(mac_setsockopt(fd, l, n, value, length)),
        None => fail(errno::ENOPROTOOPT),
    }
}

unsafe extern "C" fn getsockopt(fd: c_int, level: c_int, name: c_int, value: *mut c_void, length: *mut u32) -> c_int {
    if level == 1 && name == 17 && *length >= 12 {
        // SO_PEERCRED: who is at the other end
        let who = value as *mut u32;
        let (mut process, mut size) = (0u32, 4);
        mac_getsockopt(fd, 0, 2, (&mut process as *mut u32).cast(), &mut size);
        let r = sys(getpeereid(fd, who.add(1), who.add(2)));
        *who = process;
        *length = 12;
        return r;
    }
    if level == 1 && name == PASSCRED {
        if value.is_null() || *length < 4 {
            return fail(errno::EINVAL);
        }
        *(value as *mut c_int) = state(fd).passcred as c_int;
        *length = 4;
        return 0;
    }
    let Some((l, n)) = option(level, name) else { return fail(errno::ENOPROTOOPT) };
    let r = sys(mac_getsockopt(fd, l, n, value, length));
    if r == 0 && level == 1 {
        match name {
            3 if state(fd).seqpacket && *length >= 4 => *(value as *mut c_int) = SEQPACKET,
            4 => *(value as *mut c_int) = to_linux(*(value as *mut c_int)),
            // the upper half of macOS's microseconds is not set
            20 | 21 if *length >= 16 => *(value.byte_add(12) as *mut u32) = 0,
            _ => {}
        }
    }
    r
}

// ---- waiting

#[repr(C)]
#[derive(Clone, Copy)]
struct PollFd {
    fd: c_int,
    events: i16,
    returned: i16,
}

/// `POLLWRNORM` is `POLLOUT`'s bit on macOS, and Linux's `POLLWRNORM` is macOS's `POLLWRBAND`.
fn mac_events(linux: i16) -> i16 {
    linux & 0xff | if linux & 0x100 != 0 { 4 } else { 0 }
}

pub unsafe extern "C" fn poll(all: *mut c_void, n: usize, timeout: c_int) -> c_int {
    let all = std::slice::from_raw_parts_mut(all as *mut PollFd, n);
    let mut mac: Vec<PollFd> = all.iter().map(|p| PollFd { fd: p.fd, events: mac_events(p.events), returned: 0 }).collect();
    let r = sys(mac_poll(mac.as_mut_ptr().cast(), n as u32, timeout));
    if r >= 0 {
        for (p, m) in all.iter_mut().zip(mac) {
            p.returned = m.returned | if m.returned & 4 != 0 && p.events & 0x100 != 0 { 0x100 } else { 0 };
        }
    }
    r
}

pub unsafe extern "C" fn ppoll(all: *mut c_void, n: usize, limit: *const c_void, mask: *const u64) -> c_int {
    let limit = (limit as *const [i64; 2]).as_ref();
    let timeout = limit.map_or(-1, |l| (l[0].saturating_mul(1000).saturating_add((l[1] + 999_999) / 1_000_000)).min(c_int::MAX as i64) as c_int);
    with_mask(mask, || poll(all, n, timeout))
}

/// Runs a wait with another signal mask. Not at once with the wait, as on Linux.
pub unsafe fn with_mask<T>(mask: *const u64, f: impl FnOnce() -> T) -> T {
    if mask.is_null() {
        return f();
    }
    let mut old = 0;
    super::signals::sigprocmask(2, mask, &mut old);
    let r = f();
    errno::kept(|| super::signals::sigprocmask(2, &old, std::ptr::null_mut()));
    r
}

unsafe extern "C" fn do_select(n: c_int, read: *mut c_void, write: *mut c_void, error: *mut c_void, limit: *mut [i64; 2]) -> c_int {
    sys(select(n, read, write, error, limit))
}

unsafe extern "C" fn pselect(n: c_int, read: *mut c_void, write: *mut c_void, error: *mut c_void, limit: *const [i64; 2], mask: *const u64) -> c_int {
    let mut time = limit.as_ref().map(|l| [l[0], l[1] / 1000]);
    with_mask(mask, || do_select(n, read, write, error, time.as_mut().map_or(std::ptr::null_mut(), |t| t)))
}

unsafe extern "C" fn epoll_create1(flags: c_int) -> c_int {
    sys(capdroid_linux::epoll::epoll_create1(flags))
}
unsafe extern "C" fn epoll_create(size: c_int) -> c_int {
    if size <= 0 {
        return fail(errno::EINVAL);
    }
    epoll_create1(0)
}
unsafe extern "C" fn epoll_ctl(queue: c_int, what: c_int, fd: c_int, event: *const capdroid_linux::epoll::epoll_event) -> c_int {
    sys(capdroid_linux::epoll::epoll_ctl(queue, what, fd, event))
}
unsafe extern "C" fn epoll_wait(queue: c_int, events: *mut capdroid_linux::epoll::epoll_event, max: c_int, timeout: c_int) -> c_int {
    sys(capdroid_linux::epoll::epoll_wait(queue, events, max, timeout))
}
unsafe extern "C" fn epoll_pwait(queue: c_int, events: *mut capdroid_linux::epoll::epoll_event, max: c_int, timeout: c_int, mask: *const u64) -> c_int {
    with_mask(mask, || epoll_wait(queue, events, max, timeout))
}
unsafe extern "C" fn epoll_pwait2(queue: c_int, events: *mut capdroid_linux::epoll::epoll_event, max: c_int, limit: *const [i64; 2], mask: *const u64) -> c_int {
    let timeout = limit.as_ref().map_or(-1, |l| (l[0].saturating_mul(1000).saturating_add((l[1] + 999_999) / 1_000_000)).min(c_int::MAX as i64) as c_int);
    epoll_pwait(queue, events, max, timeout, mask)
}

// ---- names

/// `struct addrinfo`, the same on both but for what the addresses in it look like.
#[repr(C)]
struct AddrInfo {
    flags: c_int,
    family: c_int,
    kind: c_int,
    protocol: c_int,
    length: u32,
    name: *mut c_char,
    address: *mut u8,
    next: *mut AddrInfo,
}

#[repr(C)]
struct Entry {
    info: AddrInfo,
    address: [u8; 128],
    name: Vec<u8>,
}

unsafe extern "C" fn getaddrinfo(node: *const c_char, service: *const c_char, hints: *const AddrInfo, result: *mut *mut AddrInfo) -> c_int {
    let mut wanted: AddrInfo = std::mem::zeroed();
    if let Some(h) = hints.as_ref() {
        let Some(family) = mac_family(h.family) else { return 5 }; // EAI_FAMILY
        (wanted.family, wanted.kind, wanted.protocol) = (family, h.kind, h.protocol);
        // AI_NUMERICSERV is the only flag with another bit
        wanted.flags = h.flags & !8 | if h.flags & 8 != 0 { 0x1000 } else { 0 };
    }
    let mut list = std::ptr::null_mut();
    let r = mac_getaddrinfo(node, service, if hints.is_null() { std::ptr::null() } else { &wanted }, &mut list);
    if r != 0 {
        if r == 11 {
            errno::set(to_linux(errno::get())); // EAI_SYSTEM
        }
        return r;
    }
    let mut at = list;
    let mut to = result;
    while let Some(a) = at.as_ref() {
        if a.family == INET || a.family == MAC_INET6 {
            let mut e = Box::new(Entry {
                info: AddrInfo { flags: a.flags, family: if a.family == INET { INET } else { INET6 }, kind: a.kind, protocol: a.protocol, length: a.length, name: std::ptr::null_mut(), address: std::ptr::null_mut(), next: std::ptr::null_mut() },
                address: [0; 128],
                name: if a.name.is_null() { vec![] } else { std::ffi::CStr::from_ptr(a.name).to_bytes_with_nul().to_vec() },
            });
            let mut room = 128;
            let mut mac = Address { bytes: [0; 128], length: a.length };
            std::ptr::copy_nonoverlapping(a.address, mac.bytes.as_mut_ptr(), a.length.min(128) as usize);
            from_mac(&mac, e.address.as_mut_ptr(), &mut room);
            e.info.address = e.address.as_mut_ptr();
            if !e.name.is_empty() {
                e.info.name = e.name.as_mut_ptr().cast();
            }
            let e = Box::into_raw(e);
            *to = &mut (*e).info;
            to = &mut (*e).info.next;
        }
        at = a.next;
    }
    *to = std::ptr::null_mut();
    mac_freeaddrinfo(list);
    0
}

unsafe extern "C" fn freeaddrinfo(mut list: *mut AddrInfo) {
    while !list.is_null() {
        let e = Box::from_raw(list as *mut Entry);
        list = e.info.next;
    }
}

unsafe extern "C" fn getnameinfo(address: *const u8, length: u32, host: *mut c_char, host_room: usize, service: *mut c_char, service_room: usize, flags: c_int) -> c_int {
    match to_mac(address, length) {
        Ok(a) => mac_getnameinfo(a.bytes.as_ptr(), a.length, host, host_room as u32, service, service_room as u32, flags),
        Err(_) => 5, // EAI_FAMILY
    }
}

#[repr(C)]
struct HostEntry {
    name: *const c_char,
    aliases: *const c_void,
    family: c_int,
    length: c_int,
    addresses: *const c_void,
}

unsafe fn host(e: *mut HostEntry) -> *mut HostEntry {
    if let Some(h) = e.as_mut() {
        if h.family == MAC_INET6 {
            h.family = INET6;
        }
    }
    e
}

unsafe extern "C" fn get_h_errno() -> *mut c_int {
    std::ptr::addr_of_mut!(h_errno)
}

unsafe extern "C" fn do_gethostbyname(name: *const c_char) -> *mut HostEntry {
    host(gethostbyname(name))
}
unsafe extern "C" fn do_gethostbyname2(name: *const c_char, family: c_int) -> *mut HostEntry {
    host(gethostbyname2(name, mac_family(family).unwrap_or(family)))
}
unsafe extern "C" fn do_gethostbyaddr(address: *const c_void, length: u32, family: c_int) -> *mut HostEntry {
    host(gethostbyaddr(address, length, mac_family(family).unwrap_or(family)))
}

unsafe extern "C" fn do_inet_ntop(family: c_int, from: *const c_void, to: *mut c_char, room: u32) -> *const c_char {
    match mac_family(family) {
        Some(f) => sys(inet_ntop(f, from, to, room) as *mut c_char) as *const c_char,
        None => {
            errno::set(errno::EAFNOSUPPORT);
            std::ptr::null()
        }
    }
}
unsafe extern "C" fn do_inet_pton(family: c_int, from: *const c_char, to: *mut c_void) -> c_int {
    match mac_family(family) {
        Some(f) => sys(inet_pton(f, from, to)),
        None => fail(errno::EAFNOSUPPORT),
    }
}

/// `struct ifaddrs`, laid out alike.
#[repr(C)]
struct Interface {
    next: *mut Interface,
    name: *mut c_char,
    flags: u32,
    address: *mut u8,
    mask: *mut u8,
    other: *mut u8,
    data: *mut c_void,
}

#[repr(C)]
struct OwnInterface {
    of: Interface,
    name: [u8; 16],
    addresses: [[u8; 28]; 3],
}

/// Only the interfaces' internet addresses are listed.
unsafe extern "C" fn getifaddrs(result: *mut *mut Interface) -> c_int {
    let mut list = std::ptr::null_mut();
    if mac_getifaddrs(&mut list) != 0 {
        return sys(-1);
    }
    let mut at = list;
    let mut to = result;
    while let Some(i) = at.as_ref() {
        at = i.next;
        if i.address.is_null() || ![INET as u8, MAC_INET6 as u8].contains(&*i.address.add(1)) {
            continue;
        }
        let family = *i.address.add(1);
        let mut e: Box<OwnInterface> = Box::new(std::mem::zeroed());
        let name = std::ffi::CStr::from_ptr(i.name).to_bytes();
        e.name[..name.len().min(15)].copy_from_slice(&name[..name.len().min(15)]);
        e.of.name = e.name.as_mut_ptr().cast();
        e.of.flags = i.flags & 0x3ff | if i.flags & 0x8000 != 0 { 0x1000 } else { 0 }; // IFF_MULTICAST
        for (k, from) in [i.address, i.mask, i.other].into_iter().enumerate() {
            if from.is_null() {
                continue;
            }
            let mut a = Address { bytes: [0; 128], length: if family == INET as u8 { 16 } else { 28 } };
            std::ptr::copy_nonoverlapping(from, a.bytes.as_mut_ptr(), (*from).min(a.length as u8) as usize);
            a.bytes[1] = family; // masks come without one
            let mut room = 28;
            from_mac(&a, e.addresses[k].as_mut_ptr(), &mut room);
            let p = e.addresses[k].as_mut_ptr();
            match k {
                0 => e.of.address = p,
                1 => e.of.mask = p,
                _ => e.of.other = p,
            }
        }
        let e = Box::into_raw(e);
        *to = &mut (*e).of;
        to = &mut (*e).of.next;
    }
    *to = std::ptr::null_mut();
    mac_freeifaddrs(list);
    0
}

unsafe extern "C" fn freeifaddrs(mut list: *mut Interface) {
    while !list.is_null() {
        let e = Box::from_raw(list as *mut OwnInterface);
        list = e.of.next;
    }
}

/// The system calls of sockets, whose arguments are those of the C function.
pub unsafe fn by_number(number: u64, a: [u64; 6]) -> i64 {
    const NAMES: [&std::ffi::CStr; 15] = [
        c"socket", c"socketpair", c"bind", c"listen", c"accept", c"connect", c"getsockname", c"getpeername", c"sendto", c"recvfrom",
        c"setsockopt", c"getsockopt", c"shutdown", c"sendmsg", c"recvmsg",
    ];
    super::events::find(if number == 242 { c"accept4" } else { NAMES[number as usize - 198] }, a)
}

pub fn table() -> Table {
    table! {
        "socket" => socket, "socketpair" => socketpair, "bind" => bind, "connect" => connect, "accept" => accept, "accept4" => accept4,
        "getsockname" => getsockname, "getpeername" => getpeername, "listen" => do_listen, "shutdown" => do_shutdown,
        "send" => send, "sendto" => sendto, "sendmsg" => sendmsg, "sendmmsg" => sendmmsg, "recv" => recv, "recvfrom" => recvfrom,
        "recvmsg" => recvmsg, "recvmmsg" => recvmmsg, "__cmsg_nxthdr" => cmsg_nxthdr, "setsockopt" => setsockopt, "getsockopt" => getsockopt,
        "poll" => poll, "ppoll" => ppoll, "ppoll64" => ppoll, "select" => do_select, "pselect" => pselect, "pselect64" => pselect,
        "epoll_create1" => epoll_create1, "epoll_create" => epoll_create, "epoll_ctl" => epoll_ctl, "epoll_wait" => epoll_wait,
        "epoll_pwait" => epoll_pwait, "epoll_pwait64" => epoll_pwait, "epoll_pwait2" => epoll_pwait2, "epoll_pwait2_64" => epoll_pwait2,
        "getaddrinfo" => getaddrinfo, "freeaddrinfo" => freeaddrinfo, "gai_strerror" => gai_strerror, "getnameinfo" => getnameinfo,
        "gethostbyname" => do_gethostbyname, "gethostbyname2" => do_gethostbyname2, "gethostbyaddr" => do_gethostbyaddr,
        "__get_h_errno" => get_h_errno, "inet_ntop" => do_inet_ntop, "inet_pton" => do_inet_pton, "getifaddrs" => getifaddrs,
        "freeifaddrs" => freeifaddrs,
    }
}
