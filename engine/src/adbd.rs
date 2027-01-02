//! `adbd`: the phone's end of adb over TCP on this Mac, so that `adb` and Android Studio can use the phone. It speaks the
//! protocol of packets (CNXN, OPEN, OKAY, WRTE, CLSE) without asking for a key, and serves shell, exec, sync and streams to
//! sockets. What a shell command does is in adbshell.rs. Only the loopback address is listened on.

use crate::{adbshell, logcat};
use std::{
    collections::HashMap,
    fs,
    io::{self, Read, Write},
    net::{TcpListener, TcpStream},
    os::unix::{
        fs::{MetadataExt, PermissionsExt},
        net::UnixStream,
    },
    sync::{
        Arc, Mutex,
        atomic::{AtomicBool, Ordering},
        mpsc::{self, Receiver, Sender},
    },
    thread,
    time::{Duration, UNIX_EPOCH},
};

const VERSION: u32 = 0x0100_0001;
const MOST: usize = 1 << 20;
/// Only what is really here: adb then asks for exactly this.
const BANNER: &str = "device::ro.product.name=capdroid;ro.product.model=CapDroid;ro.product.device=capdroid;features=shell_v2,cmd,stat_v2,ls_v2,sendrecv_v2";

pub fn main(args: &[&str]) -> Result<u8, String> {
    let mut port = None;
    let mut words = args.iter();
    while let Some(&word) = words.next() {
        match word {
            "--port" => port = Some(words.next().and_then(|p| p.parse::<u16>().ok()).ok_or("--port needs a number")?),
            // There is no window and nothing registers with an adb server anyway
            "--headless" | "--no-register" => {}
            other => return Err(format!("unsupported option: {other}")),
        }
    }
    // A shell may have told what it starts in the background to ignore Ctrl-C
    logcat::on_signal(2, 0);
    logcat::on_signal(15, 0);
    let listener = TcpListener::bind(("127.0.0.1", port.ok_or("adbd needs --port PORT")?)).map_err(|e| format!("cannot listen: {e}"))?;
    println!("listening port={}", listener.local_addr().map_err(|e| e.to_string())?.port());
    let _ = io::stdout().flush();
    for socket in listener.incoming() {
        match socket {
            Ok(socket) => {
                thread::spawn(move || {
                    if let Err(e) = serve(socket)
                        && e.kind() != io::ErrorKind::UnexpectedEof
                    {
                        eprintln!("adbd: {e}");
                    }
                });
            }
            Err(e) => {
                eprintln!("adbd: {e}");
                thread::sleep(Duration::from_millis(100));
            }
        }
    }
    Ok(0)
}

// ---- packets ---------------------------------------------------------------------------------------------------------------------

#[derive(Debug, PartialEq)]
pub struct Packet {
    command: [u8; 4],
    a: u32,
    b: u32,
    data: Vec<u8>,
}

pub fn encode(command: &[u8; 4], a: u32, b: u32, data: &[u8]) -> Vec<u8> {
    let code = u32::from_le_bytes(*command);
    let sum = data.iter().fold(0u32, |s, &x| s.wrapping_add(x.into()));
    let mut out = Vec::with_capacity(24 + data.len());
    for word in [code, a, b, data.len() as u32, sum, !code] {
        out.extend(word.to_le_bytes());
    }
    out.extend(data);
    out
}

/// Since version 0x01000001 the checksum is not looked at.
pub fn decode(from: &mut impl Read) -> io::Result<Packet> {
    let mut head = [0; 24];
    from.read_exact(&mut head)?;
    let word = |i: usize| u32::from_le_bytes([head[4 * i], head[4 * i + 1], head[4 * i + 2], head[4 * i + 3]]);
    let size = word(3) as usize;
    if word(5) != !word(0) || size > MOST {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "this is not adb"));
    }
    let mut data = vec![0; size];
    from.read_exact(&mut data)?;
    Ok(Packet { command: [head[0], head[1], head[2], head[3]], a: word(1), b: word(2), data })
}

// ---- streams ---------------------------------------------------------------------------------------------------------------------

struct Connection {
    out: Mutex<TcpStream>,
    streams: Mutex<HashMap<u32, Peer>>,
}

/// What the thread that reads the connection knows of a stream.
struct Peer {
    data: Sender<Vec<u8>>,
    ack: Sender<()>,
    closed: Arc<AtomicBool>,
}

impl Connection {
    fn send(&self, command: &[u8; 4], a: u32, b: u32, data: &[u8]) -> io::Result<()> {
        self.out.lock().unwrap().write_all(&encode(command, a, b, data))
    }

    fn drop_stream(&self, local: u32) -> bool {
        self.streams.lock().unwrap().remove(&local).map(|p| p.closed.store(true, Ordering::Relaxed)).is_some()
    }
}

/// What adb sends on one stream. Taking a piece tells adb that it may send the next.
pub struct Reader {
    connection: Arc<Connection>,
    ids: (u32, u32),
    data: Receiver<Vec<u8>>,
    piece: Vec<u8>,
    at: usize,
}

impl Read for Reader {
    fn read(&mut self, to: &mut [u8]) -> io::Result<usize> {
        while self.at == self.piece.len() {
            let Ok(piece) = self.data.recv() else { return Ok(0) };
            self.connection.send(b"OKAY", self.ids.0, self.ids.1, &[])?;
            (self.piece, self.at) = (piece, 0);
        }
        let n = to.len().min(self.piece.len() - self.at);
        to[..n].copy_from_slice(&self.piece[self.at..self.at + n]);
        self.at += n;
        Ok(n)
    }
}

pub struct Writer {
    connection: Arc<Connection>,
    ids: (u32, u32),
    ack: Receiver<()>,
    most: usize,
    closed: Arc<AtomicBool>,
}

impl Write for Writer {
    fn write(&mut self, data: &[u8]) -> io::Result<usize> {
        let n = data.len().min(self.most);
        if n == 0 {
            return Ok(0);
        }
        if self.closed.load(Ordering::Relaxed) {
            return Err(io::ErrorKind::BrokenPipe.into());
        }
        self.connection.send(b"WRTE", self.ids.0, self.ids.1, &data[..n])?;
        self.ack.recv().map_err(|_| io::Error::from(io::ErrorKind::BrokenPipe))?;
        Ok(n)
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

fn serve(socket: TcpStream) -> io::Result<()> {
    socket.set_nodelay(true)?;
    let mut input = io::BufReader::new(socket.try_clone()?);
    let connection = Arc::new(Connection { out: Mutex::new(socket), streams: Mutex::default() });
    let (mut next, mut most, mut hello) = (0u32, 4096, false);
    let end = loop {
        let p = match decode(&mut input) {
            Ok(p) => p,
            Err(e) => break e,
        };
        match &p.command {
            b"CNXN" => {
                most = (p.b as usize).clamp(4096, MOST);
                hello = true;
                connection.send(b"CNXN", VERSION, MOST as u32, BANNER.as_bytes())?;
            }
            b"OPEN" if hello && p.a != 0 => {
                next += 1;
                let (local, remote) = (next, p.a);
                let name = String::from_utf8_lossy(&p.data).trim_end_matches('\0').to_string();
                let Some(service) = service(&name) else {
                    connection.send(b"CLSE", 0, remote, &[])?;
                    continue;
                };
                let ((data_to, data), (ack_to, ack)) = (mpsc::channel(), mpsc::channel());
                let closed = Arc::new(AtomicBool::new(false));
                connection.streams.lock().unwrap().insert(local, Peer { data: data_to, ack: ack_to, closed: closed.clone() });
                let reader = Reader { connection: connection.clone(), ids: (local, remote), data, piece: Vec::new(), at: 0 };
                let writer = Writer { connection: connection.clone(), ids: (local, remote), ack, most, closed: closed.clone() };
                connection.send(b"OKAY", local, remote, &[])?;
                let connection = connection.clone();
                thread::spawn(move || {
                    service(reader, writer, closed);
                    if connection.drop_stream(local) {
                        let _ = connection.send(b"CLSE", local, remote, &[]);
                    }
                });
            }
            b"OKAY" => {
                if let Some(peer) = connection.streams.lock().unwrap().get(&p.b) {
                    let _ = peer.ack.send(());
                }
            }
            b"WRTE" => {
                let taken = connection.streams.lock().unwrap().get(&p.b).is_some_and(|peer| peer.data.send(p.data).is_ok());
                if !taken {
                    connection.send(b"CLSE", 0, p.a, &[])?;
                }
            }
            b"CLSE" => {
                connection.drop_stream(p.b);
            }
            _ => {}
        }
    };
    // What waits for adb must not wait for ever
    for (_, peer) in connection.streams.lock().unwrap().drain() {
        peer.closed.store(true, Ordering::Relaxed);
    }
    Err(end)
}

// ---- services --------------------------------------------------------------------------------------------------------------------

type Service = Box<dyn FnOnce(Reader, Writer, Arc<AtomicBool>) + Send>;

/// What to do with a stream of this name, or None to refuse it.
fn service(name: &str) -> Option<Service> {
    let (kind, rest) = name.split_once(':').unwrap_or((name, ""));
    let rest = rest.to_string();
    if kind == "shell" || kind.starts_with("shell,") {
        let flags: Vec<&str> = kind.split(',').skip(1).collect();
        let v2 = flags.contains(&"v2");
        // Without flags, a command has no terminal, and a shell to type in has one
        let terminal = flags.contains(&"pty") || !flags.contains(&"raw") && rest.is_empty();
        return Some(Box::new(move |input, output, gone| adbshell::serve(&rest, v2, terminal, Box::new(input), Box::new(output), gone)));
    }
    Some(match kind {
        "exec" => Box::new(move |input, output, gone| adbshell::serve(&rest, false, false, Box::new(input), Box::new(output), gone)),
        "sync" => Box::new(|mut input, mut output, _| {
            if let Err(e) = sync(&mut input, &mut output)
                && ![io::ErrorKind::UnexpectedEof, io::ErrorKind::BrokenPipe].contains(&e.kind())
            {
                eprintln!("adbd: sync: {e}");
            }
        }),
        "reboot" | "root" | "unroot" | "remount" => {
            let said = match kind {
                "reboot" => "reboot: CapDroid's phone cannot be restarted this way\n",
                "unroot" => "adbd not running as root\n",
                _ => "adbd cannot run as root on CapDroid\n",
            };
            Box::new(move |_, mut output, _| {
                let _ = output.write_all(said.as_bytes());
            })
        }
        "reverse" => Box::new(|_, mut output, _| {
            let why = "reverse forwarding does not work on CapDroid: apps reach the Mac at localhost";
            let _ = output.write_all(format!("FAIL{:04x}{why}", why.len()).as_bytes());
        }),
        "jdwp" if rest.is_empty() => Box::new(|_, mut output, _| {
            let _ = output.write_all(adbshell::debuggable_processes().as_bytes());
        }),
        "track-jdwp" => Box::new(|_, mut output, gone| {
            let mut told = None;
            while !gone.load(Ordering::Relaxed) {
                let now = adbshell::debuggable_processes();
                if told.as_ref() != Some(&now) {
                    if output.write_all(format!("{:04x}{now}", now.len()).as_bytes()).is_err() {
                        return;
                    }
                    told = Some(now);
                }
                thread::sleep(Duration::from_millis(300));
            }
        }),
        // The apps run on this Mac, so a port of the phone is a port of the Mac
        "tcp" => {
            let port: u16 = rest.split(':').next()?.parse().ok()?;
            let socket = TcpStream::connect(("127.0.0.1", port)).ok()?;
            let back = socket.try_clone().ok()?;
            let end = socket.try_clone().ok()?;
            Box::new(move |input, output, gone| {
                pipe(input, output, gone, back, socket, move |how| {
                    let _ = end.shutdown(how);
                })
            })
        }
        "localabstract" | "localfilesystem" | "local" | "localreserved" => {
            let path = if kind == "localabstract" { abstract_file(&rest) } else { adbshell::socket_path(&rest)? };
            let socket = UnixStream::connect(path).ok()?;
            let back = socket.try_clone().ok()?;
            let end = socket.try_clone().ok()?;
            Box::new(move |input, output, gone| {
                pipe(input, output, gone, back, socket, move |how| {
                    let _ = end.shutdown(how);
                })
            })
        }
        // jdwp:PID among them: that needs a debug agent in the app, which the engine does not load
        _ => return None,
    })
}

/// The file that stands for a name of Linux's abstract namespace, as crates/linux/src/numbers.rs makes it.
fn abstract_file(name: &str) -> std::path::PathBuf {
    unsafe extern "C" {
        fn getuid() -> u32;
    }
    let hash = name.bytes().fold(0xcbf29ce484222325u64, |h, b| (h ^ u64::from(b)).wrapping_mul(0x100000001b3));
    // SAFETY: getuid always succeeds
    format!("/tmp/.capdroid-{}/{hash:016x}", unsafe { getuid() }).into()
}

fn pipe(
    mut input: Reader,
    mut output: Writer,
    gone: Arc<AtomicBool>,
    mut from: impl Read + Send + 'static,
    mut to: impl Write + Send + 'static,
    shut: impl Fn(std::net::Shutdown) + Send + Sync + 'static,
) {
    let shut = Arc::new(shut);
    let ended = shut.clone();
    let forward = thread::spawn(move || {
        let _ = io::copy(&mut input, &mut to);
        ended(std::net::Shutdown::Both);
    });
    // Ends when the socket does, or when adb has closed the stream and the other thread has shut the socket
    let _ = io::copy(&mut from, &mut output);
    shut(std::net::Shutdown::Both);
    if gone.load(Ordering::Relaxed) {
        let _ = forward.join();
    }
}

// ---- sync ------------------------------------------------------------------------------------------------------------------------

fn take<const N: usize>(from: &mut impl Read) -> io::Result<[u8; N]> {
    let mut bytes = [0; N];
    from.read_exact(&mut bytes)?;
    Ok(bytes)
}

fn number(from: &mut impl Read) -> io::Result<u32> {
    Ok(u32::from_le_bytes(take(from)?))
}

fn text(from: &mut impl Read, size: u32) -> io::Result<String> {
    if size > 4096 {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "too long a path"));
    }
    let mut bytes = vec![0; size as usize];
    from.read_exact(&mut bytes)?;
    Ok(String::from_utf8_lossy(&bytes).into_owned())
}

#[derive(Default)]
struct Stat {
    error: u32,
    dev: u64,
    ino: u64,
    mode: u32,
    nlink: u32,
    size: u64,
    mtime: i64,
}

fn stat(path: &str, follow: bool) -> Stat {
    match adbshell::look(path, follow) {
        Ok(Some(m)) => Stat { dev: m.dev(), ino: m.ino(), mode: m.mode(), nlink: m.nlink() as u32, size: m.len(), mtime: m.mtime(), error: 0 },
        // A folder that only stands for others
        Ok(None) => Stat { mode: 0o040771, nlink: 2, size: 4096, ..Stat::default() },
        Err(e) => Stat { error: e.raw_os_error().unwrap_or(13) as u32, ..Stat::default() },
    }
}

/// struct sync_stat_v2 without its id, which is also how a dent_v2 begins
fn long_stat(s: &Stat) -> Vec<u8> {
    let mut out = Vec::new();
    out.extend(s.error.to_le_bytes());
    out.extend(s.dev.to_le_bytes());
    out.extend(s.ino.to_le_bytes());
    for word in [s.mode, s.nlink, 2000, 2000] {
        out.extend(word.to_le_bytes());
    }
    out.extend(s.size.to_le_bytes());
    for _ in 0..3 {
        out.extend(s.mtime.to_le_bytes());
    }
    out
}

fn words(id: &[u8; 4], words: &[u32]) -> Vec<u8> {
    id.iter().copied().chain(words.iter().flat_map(|w| w.to_le_bytes())).collect()
}

fn fail(out: &mut impl Write, why: &str) -> io::Result<()> {
    let mut said = words(b"FAIL", &[why.len() as u32]);
    said.extend(why.as_bytes());
    out.write_all(&said)
}

fn sync(input: &mut impl Read, output: &mut impl Write) -> io::Result<()> {
    loop {
        let id: [u8; 4] = take(input)?;
        let length = number(input)?;
        if &id == b"QUIT" {
            return Ok(());
        }
        let path = text(input, length)?;
        match &id {
            b"STAT" => {
                let s = stat(&path, false);
                output.write_all(&words(b"STAT", &[s.mode, s.size as u32, s.mtime as u32]))?;
            }
            b"STA2" | b"LST2" => {
                let mut said = id.to_vec();
                said.extend(long_stat(&stat(&path, &id == b"STA2")));
                output.write_all(&said)?;
            }
            b"LIST" | b"LIS2" => {
                let long = &id == b"LIS2";
                let mut said = Vec::new();
                for name in adbshell::list(&path).unwrap_or_default() {
                    let s = stat(&format!("{}/{name}", path.trim_end_matches('/')), false);
                    if long {
                        said.extend(b"DNT2");
                        said.extend(long_stat(&s));
                        said.extend((name.len() as u32).to_le_bytes());
                    } else {
                        said.extend(words(b"DENT", &[s.mode, s.size as u32, s.mtime as u32, name.len() as u32]));
                    }
                    said.extend(name.as_bytes());
                }
                said.extend(b"DONE");
                said.resize(said.len() + if long { 72 } else { 16 }, 0);
                output.write_all(&said)?;
            }
            b"SEND" => {
                let (path, mode) = path.rsplit_once(',').unwrap_or((&path, "420"));
                receive(input, output, path, mode.parse().unwrap_or(0o644))?;
            }
            b"SND2" => {
                let (again, mode, flags) = (take::<4>(input)?, number(input)?, number(input)?);
                if &again != b"SND2" || flags != 0 {
                    return fail(output, "compressed transfers are not offered");
                }
                receive(input, output, &path, mode)?;
            }
            b"RECV" => give(output, &path)?,
            b"RCV2" => {
                let (again, flags) = (take::<4>(input)?, number(input)?);
                if &again != b"RCV2" || flags != 0 {
                    return fail(output, "compressed transfers are not offered");
                }
                give(output, &path)?;
            }
            _ => return fail(output, "unknown sync request"),
        }
    }
}

/// A file that adb pushes: DATA pieces and then DONE with the file's time. All of it is read even if it cannot be kept.
fn receive(input: &mut impl Read, output: &mut impl Write, path: &str, mode: u32) -> io::Result<()> {
    let mut file = if mode & 0o170000 == 0o120000 {
        Err("symbolic links cannot be made here".to_string())
    } else {
        adbshell::create(path).map_err(|e| e.to_string())
    };
    loop {
        let id: [u8; 4] = take(input)?;
        let size = number(input)?;
        match &id {
            b"DATA" if size <= 1 << 16 => {
                let mut piece = vec![0; size as usize];
                input.read_exact(&mut piece)?;
                if let Ok(f) = &mut file
                    && let Err(e) = f.write_all(&piece)
                {
                    file = Err(e.to_string());
                }
            }
            b"DONE" => {
                return match file {
                    Ok(f) => {
                        let _ = f.set_permissions(fs::Permissions::from_mode(mode & 0o777 | 0o600));
                        let _ = f.set_modified(UNIX_EPOCH + Duration::from_secs(size.into()));
                        output.write_all(&words(b"OKAY", &[0]))
                    }
                    Err(why) => fail(output, &format!("cannot create {path}: {why}")),
                };
            }
            _ => return Err(io::Error::new(io::ErrorKind::InvalidData, "a damaged transfer")),
        }
    }
}

fn give(output: &mut impl Write, path: &str) -> io::Result<()> {
    let mut file = match adbshell::open(path) {
        Ok(f) => f,
        Err(e) => return fail(output, &format!("open {path}: {e}")),
    };
    let mut piece = vec![0; 1 << 16];
    loop {
        let n = match file.read(&mut piece) {
            Ok(n) => n,
            Err(e) => return fail(output, &format!("read {path}: {e}")),
        };
        if n == 0 {
            return output.write_all(&words(b"DONE", &[0]));
        }
        let mut said = words(b"DATA", &[n as u32]);
        said.extend(&piece[..n]);
        output.write_all(&said)?;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn packets_come_back() {
        let bytes = encode(b"WRTE", 3, 4, b"ab");
        assert_eq!(&bytes[16..20], &195u32.to_le_bytes());
        assert_eq!(decode(&mut &bytes[..]).unwrap(), Packet { command: *b"WRTE", a: 3, b: 4, data: b"ab".to_vec() });
        let mut bad = bytes.clone();
        bad[20] ^= 1;
        assert!(decode(&mut &bad[..]).is_err());
    }

    #[test]
    fn stat_has_the_size_of_the_protocol() {
        assert_eq!(long_stat(&Stat::default()).len() + 4, 72);
    }
}
