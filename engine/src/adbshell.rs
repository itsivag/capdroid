//! The shell of the adb device. It is no shell of the Mac: it understands the little syntax that adb, Android Studio and scripts
//! use (`;` `&&` `||` `|`, quotes, `$VAR`, redirects) and has the commands of Android in itself. There is one process per app, so
//! a command goes to the instance of the package it names, and otherwise to the app that was started last.
//!
//! Paths are those of a phone. /data/data/PACKAGE, /data/app/PACKAGE and /sdcard/Android/*/PACKAGE are folders of that app's
//! instance; the rest of /sdcard and /data/local/tmp are in the instance `default`, where CapDroid keeps them too.

use crate::{apk, logcat, store::{Instance, WEBVIEW, kept_webview}};
use std::{
    collections::{BTreeMap, BTreeSet},
    env, fs,
    io::{self, Read, Write},
    os::unix::fs::{MetadataExt, PermissionsExt},
    path::{Path, PathBuf},
    process::{Command, Stdio},
    sync::{
        Arc, Mutex,
        atomic::{AtomicBool, AtomicU32, Ordering},
    },
    thread,
    time::{Duration, Instant, SystemTime},
};

// ---- paths -----------------------------------------------------------------------------------------------------------------------

/// The absolute path of the phone that `path` means, without `.` and `..`. It cannot lead above /.
pub fn normalize(cwd: &str, path: &str) -> String {
    let whole = if path.starts_with('/') { path.to_string() } else { format!("{cwd}/{path}") };
    let mut parts: Vec<&str> = Vec::new();
    for part in whole.split('/') {
        match part {
            "" | "." => {}
            ".." => {
                parts.pop();
            }
            p => parts.push(p),
        }
    }
    let mut at = format!("/{}", parts.join("/"));
    for (from, to) in [("/storage/emulated/0", "/sdcard"), ("/storage/self/primary", "/sdcard"), ("/mnt/sdcard", "/sdcard"), ("/data/user/0", "/data/data")] {
        if at == from || at.starts_with(&format!("{from}/")) {
            at = format!("{to}{}", &at[from.len()..]);
        }
    }
    at
}

enum Place {
    /// A folder that only stands for others
    Folder(Vec<String>),
    Real { path: PathBuf, base: PathBuf, writable: bool },
}

fn missing() -> io::Error {
    io::Error::from_raw_os_error(2)
}

fn denied() -> io::Error {
    io::Error::from_raw_os_error(13)
}

fn shared() -> io::Result<PathBuf> {
    let base = Instance::new("default").map_err(io::Error::other)?.path;
    for folder in ["sdcard", "data/local/tmp"] {
        fs::create_dir_all(base.join(folder))?;
    }
    Ok(base)
}

fn place(at: &str) -> io::Result<Place> {
    let parts: Vec<&str> = at.split('/').filter(|p| !p.is_empty()).collect();
    let folder = |names: &[&str]| Ok(Place::Folder(names.iter().map(|n| n.to_string()).collect()));
    let inside = |base: PathBuf, below: PathBuf, rest: &[&str], writable| {
        let path = rest.iter().fold(below, |p, part| p.join(part));
        Ok(Place::Real { path, base, writable })
    };
    match parts.as_slice() {
        [] => folder(&["data", "sdcard", "storage", "system"]),
        ["data"] => folder(&["app", "data", "local"]),
        ["data", "local"] => folder(&["tmp"]),
        ["data", "data" | "app"] => Ok(Place::Folder(packages().into_iter().collect())),
        ["storage"] => folder(&["emulated", "self"]),
        ["storage", "emulated"] => folder(&["0"]),
        ["storage", "self"] => folder(&["primary"]),
        ["system"] => folder(&["bin", "build.prop"]),
        ["system", "bin"] => folder(&[]),
        ["system", "build.prop"] => {
            let home = crate::home().map_err(io::Error::other)?;
            let path = home.join("system/build.prop").canonicalize()?;
            Ok(Place::Real { base: path.clone(), path, writable: false })
        }
        ["data", "local", "tmp", rest @ ..] => {
            let base = shared()?;
            inside(base.clone(), base.join("data/local/tmp"), rest, true)
        }
        ["data", kind @ ("data" | "app"), package, rest @ ..] => {
            let instance = owner(if *kind == "app" { package.split('-').next().unwrap_or_default() } else { package }).ok_or_else(missing)?;
            let below = if *kind == "app" { instance.app(package.split('-').next().unwrap_or_default()) } else { instance.path.join("data/data").join(package) };
            if *kind == "data" {
                fs::create_dir_all(&below)?; // on a phone it is there once the app is installed
            }
            inside(instance.path, below, rest, *kind == "data")
        }
        ["sdcard", "Android", kind @ ("data" | "media" | "obb"), package, rest @ ..] if owner(package).is_some() => {
            let instance = owner(package).ok_or_else(missing)?;
            let below = instance.path.join("sdcard/Android").join(kind).join(package);
            fs::create_dir_all(&below)?;
            inside(instance.path, below, rest, true)
        }
        ["sdcard", rest @ ..] => {
            let base = shared()?;
            inside(base.clone(), base.join("sdcard"), rest, true)
        }
        _ => Err(missing()),
    }
}

/// The folder of an app's APKs as the phone names it.
fn shown(package: &str) -> String {
    let at = owner(package).map(|i| i.app(package));
    format!("/data/app/{}", at.as_ref().and_then(|p| p.file_name()).map_or(package.into(), |n| n.to_string_lossy()))
}

/// An app may put symbolic links into its folders. None of them may lead out of the instance that `base` is.
fn confined(base: &Path, path: &Path) -> io::Result<()> {
    let base = base.canonicalize()?;
    let mut at = path;
    while at.symlink_metadata().is_err() {
        at = at.parent().ok_or_else(denied)?;
    }
    let real = at.canonicalize().map_err(|_| denied())?;
    if real.starts_with(&base) { Ok(()) } else { Err(denied()) }
}

/// The file of the Mac behind a path of the phone.
fn real(at: &str, write: bool) -> io::Result<PathBuf> {
    match place(at)? {
        Place::Folder(_) => Err(io::Error::from_raw_os_error(if write { 13 } else { 21 })),
        Place::Real { path, base, writable } => {
            if write && !writable {
                return Err(denied());
            }
            confined(&base, &path)?;
            Ok(path)
        }
    }
}

/// None for a folder that only stands for others.
pub fn look(path: &str, follow: bool) -> io::Result<Option<fs::Metadata>> {
    match place(&normalize("/", path))? {
        Place::Folder(_) => Ok(None),
        Place::Real { path, base, .. } => {
            // A link itself may be looked at, wherever it leads
            confined(&base, if follow { &path } else { path.parent().ok_or_else(denied)? })?;
            Ok(Some(if follow { fs::metadata(path)? } else { fs::symlink_metadata(path)? }))
        }
    }
}

pub fn list(path: &str) -> io::Result<Vec<String>> {
    let at = normalize("/", path);
    let mut names = match place(&at)? {
        Place::Folder(names) => names,
        Place::Real { path, base, .. } => {
            confined(&base, &path)?;
            fs::read_dir(path)?.filter_map(|e| e.ok()?.file_name().into_string().ok()).collect()
        }
    };
    names.sort();
    Ok(names)
}

pub fn open(path: &str) -> io::Result<fs::File> {
    fs::File::open(real(&normalize("/", path), false)?)
}

/// A new file, or an empty one in place of what was there; the folders above it are made as well.
pub fn create(path: &str) -> io::Result<fs::File> {
    let file = real(&normalize("/", path), true)?;
    fs::create_dir_all(file.parent().ok_or_else(denied)?)?;
    fs::File::create(file)
}

pub fn socket_path(path: &str) -> Option<PathBuf> {
    real(&normalize("/", path), false).ok()
}

// ---- apps ------------------------------------------------------------------------------------------------------------------------

fn packages() -> BTreeSet<String> {
    Instance::all().iter().flat_map(Instance::apps).collect()
}

/// The instance of an app: the one named like it, which is where adb installs to, then one that runs.
fn owner(package: &str) -> Option<Instance> {
    let mut all: Vec<Instance> = Instance::all().into_iter().filter(|i| i.apps().iter().any(|a| a == package)).collect();
    all.sort_by_key(|i| (i.name != package, !i.is_running()));
    all.into_iter().next()
}

struct Process {
    pid: u32,
    package: String,
    instance: Instance,
    since: SystemTime,
}

/// Who runs, the one that was started last at the end. `run` writes its process and app into the file that it keeps locked.
fn processes() -> Vec<Process> {
    let mut found: Vec<Process> = Instance::all()
        .into_iter()
        .filter(|i| i.is_running())
        .filter_map(|instance| {
            let lock = instance.path.join(".lock");
            let said = fs::read_to_string(&lock).ok()?;
            let (pid, package) = said.trim().split_once(' ')?;
            Some(Process { pid: pid.parse().ok()?, package: package.into(), since: fs::metadata(lock).ok()?.modified().ok()?, instance })
        })
        .collect();
    found.sort_by_key(|p| p.since);
    found
}

/// The process that a command without a package is for: the app on screen. The phone keeps its instance in the file that
/// CAPDROID_FRONT names, as the one that was started last may have no window. Without a phone, or if that app has ended, it is the
/// one that was started last.
fn front_process() -> Result<Process, String> {
    let shown = env::var_os("CAPDROID_FRONT").and_then(|file| fs::read_to_string(file).ok());
    let mut all = processes();
    let at = shown.and_then(|name| all.iter().position(|p| p.instance.name == name.trim()));
    at.map(|i| all.swap_remove(i)).or_else(|| all.pop()).ok_or_else(|| "no app is running".into())
}

/// The instance of that process.
fn front() -> Result<String, String> {
    front_process().map(|p| p.instance.name)
}

fn instance_of(package: &str) -> Option<Instance> {
    processes().into_iter().rev().find(|p| p.package == package).map(|p| p.instance).or_else(|| owner(package))
}

fn read_apk(package: &str) -> Option<apk::Apk> {
    Some(apk::read(&owner(package)?.app(package).join("base.apk")).ok()?.0)
}

/// What `adb jdwp` lists. There is no debug agent in the apps yet, so none of them can be attached to.
pub fn debuggable_processes() -> String {
    processes().iter().filter(|p| read_apk(&p.package).is_some_and(|a| a.debuggable)).map(|p| format!("{}\n", p.pid)).collect()
}

fn ask(instance: &str, line: &str) -> Result<String, String> {
    crate::ask(instance, line).map(|bytes| String::from_utf8_lossy(&bytes).into_owned())
}

/// `uiautomator dump` of the app on screen, as accessibility tells it.
fn uiautomator(args: &[&str], io: &mut Io) -> Result<i32, String> {
    match args {
        ["dump", rest @ ..] => {
            let flags: Vec<&str> = rest.iter().copied().filter(|w| w.starts_with("--")).collect();
            let files: Vec<&str> = rest.iter().copied().filter(|w| !w.starts_with("--")).collect();
            if files.len() > 1 || flags.iter().any(|f| !matches!(*f, "--compressed" | "--windows" | "--verbose")) {
                return Err("usage: uiautomator dump [--compressed] [--windows] [FILE]".into());
            }
            let path = files.first().copied().unwrap_or("/sdcard/window_dump.xml");
            let instance = front()?;
            let xml = ask(&instance, &format!("uiautomator {}", flags.join(" ")))?;
            let said = format!("UI hierchary dumped to: {path}\n");
            if matches!(path, "/dev/tty" | "/dev/stdout" | "/proc/self/fd/1") {
                io.out.write_all(xml.as_bytes()).map_err(|_| "output closed")?;
                io.out.write_all(said.as_bytes()).map_err(|_| "output closed")?;
            } else {
                let at = normalize("/", path);
                if !(at.starts_with("/sdcard/") || at.starts_with("/data/local/tmp/")) {
                    return Err(format!("cannot write {path}: use a file in /sdcard or /data/local/tmp"));
                }
                create(&at).and_then(|mut f| f.write_all(xml.as_bytes())).map_err(|e| format!("{path}: {}", words_of(&e)))?;
                io.out.write_all(said.as_bytes()).map_err(|_| "output closed")?;
            }
            Ok(0)
        }
        [] => Err("usage: uiautomator dump [--compressed] [--windows] [FILE]".into()),
        _ => Err("uiautomator: only `uiautomator dump` works on CapDroid, not events or runtest".into()),
    }
}

fn force_stop(instance: &Instance) -> Result<(), String> {
    unsafe extern "C" {
        fn kill(pid: i32, signal: i32) -> i32;
    }
    if !instance.is_running() {
        return Ok(());
    }
    let _ = ask(&instance.name, "quit");
    for attempt in 0..2 {
        let until = Instant::now() + Duration::from_secs(3);
        while Instant::now() < until {
            if !instance.is_running() {
                return Ok(());
            }
            thread::sleep(Duration::from_millis(50));
        }
        let pid = fs::read_to_string(instance.path.join(".lock")).ok().and_then(|s| s.split(' ').next()?.parse::<i32>().ok());
        if let Some(pid) = pid.filter(|p| *p > 1 && attempt == 0) {
            // SAFETY: the process that holds this instance's lock
            unsafe { kill(pid, 9) };
        }
    }
    Err(format!("{} does not stop", instance.name))
}

fn start(instance: &Instance, package: &str, words: &[String]) -> Result<(), String> {
    let mut run = Command::new(env::current_exe().map_err(|e| e.to_string())?);
    run.args(["run", package, "--instance", &instance.name, "--headless"]);
    let profile = instance.path.join("profile.json");
    if !profile.is_file() {
        if let Ok(home) = Instance::new("apkbox-home") {
            let from = home.path.join("profile.json");
            if from.is_file() {
                let _ = fs::copy(&from, &profile);
            }
        }
    }
    if profile.is_file() {
        run.arg("--profile").arg(profile);
    }
    if !words.is_empty() {
        run.arg("--").args(words);
    }
    let mut child = run.stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null()).spawn().map_err(|e| e.to_string())?;
    let until = Instant::now() + Duration::from_secs(60);
    loop {
        if ask(&instance.name, "ping").is_ok() {
            thread::spawn(move || child.wait());
            return Ok(());
        }
        if let Ok(Some(status)) = child.try_wait() {
            return Err(format!("{package} did not start ({status}); see logcat"));
        }
        if Instant::now() > until {
            let _ = child.kill();
            let _ = child.wait();
            return Err(format!("{package} did not start in time"));
        }
        thread::sleep(Duration::from_millis(50));
    }
}

// ---- syntax ----------------------------------------------------------------------------------------------------------------------

#[derive(Debug, Clone, PartialEq)]
enum Part {
    Text(String),
    /// Unquoted text, in which * and ? stand for names of files
    Bare(String),
    Var(String),
}

type Word = Vec<Part>;

#[derive(Debug, PartialEq)]
enum Token {
    Word(Word),
    Op(&'static str),
}

const OPERATORS: [&str; 14] = ["2>&1", "1>&2", "&&", "||", "2>>", "2>", ">&2", "&>", ">>", ">", "<", "|", ";", "&"];

fn tokens(line: &str) -> Result<Vec<Token>, String> {
    let (mut out, mut word, mut at): (Vec<Token>, Option<Word>, usize) = (Vec::new(), None, 0);
    fn add(word: &mut Option<Word>, part: Part) {
        let word = word.get_or_insert_default();
        match (word.last_mut(), &part) {
            (Some(Part::Text(a)), Part::Text(b)) | (Some(Part::Bare(a)), Part::Bare(b)) => a.push_str(b),
            _ => word.push(part),
        }
    }
    let variable = |at: &mut usize| -> Result<Option<Part>, String> {
        let rest = &line[*at + 1..];
        if rest.starts_with('(') {
            return Err("$( ) is not supported".into());
        }
        if let Some(inner) = rest.strip_prefix('{') {
            let end = inner.find('}').ok_or("missing }")?;
            *at += end + 3;
            return Ok(Some(Part::Var(inner[..end].into())));
        }
        let mut n = rest.find(|c: char| !c.is_ascii_alphanumeric() && c != '_').unwrap_or(rest.len());
        if n == 0 && rest.starts_with(['?', '$']) {
            n = 1;
        }
        *at += n + 1;
        Ok((n > 0).then(|| Part::Var(rest[..n].into())))
    };
    while at < line.len() {
        let rest = &line[at..];
        let c = rest.chars().next().unwrap_or(' ');
        // A digit before > belongs to the operator only where it begins a word
        if let Some(op) = OPERATORS.iter().find(|o| rest.starts_with(**o) && (word.is_none() || !o.starts_with(['1', '2']))) {
            out.extend(word.take().map(Token::Word));
            out.push(Token::Op(op));
            at += op.len();
            continue;
        }
        match c {
            ' ' | '\t' | '\r' => out.extend(word.take().map(Token::Word)),
            '\n' => {
                out.extend(word.take().map(Token::Word));
                out.push(Token::Op(";"));
            }
            '#' if word.is_none() => {
                at += rest.find('\n').unwrap_or(rest.len());
                continue;
            }
            '(' | ')' | '`' => return Err(format!("syntax error: '{c}' is not supported")),
            '\'' => {
                let end = rest[1..].find('\'').ok_or("no closing quote")?;
                add(&mut word, Part::Text(rest[1..=end].into()));
                at += end + 2;
                continue;
            }
            '"' => {
                add(&mut word, Part::Text(String::new()));
                at += 1;
                loop {
                    let mut chars = line[at..].chars();
                    match chars.next().ok_or("no closing quote")? {
                        '"' => break,
                        '\\' => {
                            let next = chars.next().ok_or("no closing quote")?;
                            let kept = if "\"\\$`".contains(next) { next.to_string() } else { format!("\\{next}") };
                            add(&mut word, Part::Text(kept));
                            at += 1 + next.len_utf8();
                        }
                        '$' => {
                            let part = variable(&mut at)?.unwrap_or(Part::Text("$".into()));
                            add(&mut word, part);
                        }
                        '`' => return Err("` is not supported".into()),
                        other => {
                            add(&mut word, Part::Text(other.into()));
                            at += other.len_utf8();
                        }
                    }
                }
            }
            '\\' => {
                let next = rest[1..].chars().next();
                if let Some(next) = next.filter(|n| *n != '\n') {
                    add(&mut word, Part::Text(next.into()));
                }
                at += 1 + next.map_or(0, char::len_utf8);
                continue;
            }
            '$' => {
                let part = variable(&mut at)?.unwrap_or(Part::Text("$".into()));
                add(&mut word, part);
                continue;
            }
            other => add(&mut word, Part::Bare(other.into())),
        }
        at += c.len_utf8();
    }
    out.extend(word.take().map(Token::Word));
    Ok(out)
}

#[derive(Debug, Default)]
struct Simple {
    words: Vec<Word>,
    redirects: Vec<(&'static str, Option<Word>)>,
}

/// Each pipeline with what joins it to the one before: ";", "&&" or "||".
fn parse(line: &str) -> Result<Vec<(&'static str, Vec<Simple>)>, String> {
    let (mut all, mut pipeline, mut command, mut join) = (Vec::new(), Vec::new(), Simple::default(), ";");
    let mut tokens = tokens(line)?.into_iter();
    loop {
        match tokens.next() {
            Some(Token::Word(w)) => command.words.push(w),
            Some(Token::Op(op @ ("2>&1" | "1>&2" | ">&2"))) => command.redirects.push((op, None)),
            Some(Token::Op(op @ (">" | ">>" | "<" | "2>" | "2>>" | "&>"))) => match tokens.next() {
                Some(Token::Word(w)) => command.redirects.push((op, Some(w))),
                _ => return Err(format!("syntax error: {op} needs a file")),
            },
            Some(Token::Op("&")) => return Err("background commands are not supported".into()),
            end => {
                let empty = command.words.is_empty() && command.redirects.is_empty();
                let op = match end {
                    Some(Token::Op(op)) => Some(op),
                    _ => None,
                };
                if empty && (op.is_some_and(|o| o != ";") || !pipeline.is_empty()) {
                    return Err("syntax error: a command is missing".into());
                }
                if !empty {
                    pipeline.push(std::mem::take(&mut command));
                }
                if op != Some("|") {
                    if !pipeline.is_empty() {
                        all.push((join, std::mem::take(&mut pipeline)));
                    }
                    let Some(op) = op else { return Ok(all) };
                    join = op;
                }
            }
        }
    }
}

/// A small regular expression as grep uses it: . * ^ $ and \ before a sign that is meant as it is.
pub fn matches(pattern: &str, text: &str, ignore_case: bool) -> bool {
    let fold = |s: &str| if ignore_case { s.to_lowercase() } else { s.to_string() }.chars().collect::<Vec<char>>();
    let (p, t) = (fold(pattern), fold(text));
    fn here(p: &[char], t: &[char]) -> bool {
        let (one, width): (Option<char>, usize) = match p {
            [] => return true,
            ['$'] => return t.is_empty(),
            ['\\', c, ..] => (Some(*c), 2),
            ['.', ..] => (None, 1),
            [c, ..] => (Some(*c), 1),
        };
        let fits = |c: &char| one.is_none_or(|o| o == *c);
        if p.get(width) == Some(&'*') {
            let most = t.iter().take_while(|c| fits(c)).count();
            (0..=most).any(|n| here(&p[width + 1..], &t[n..]))
        } else {
            t.first().is_some_and(fits) && here(&p[width..], &t[1..])
        }
    }
    match p.as_slice() {
        ['^', rest @ ..] => here(rest, &t),
        _ => (0..=t.len()).any(|i| here(&p, &t[i..])),
    }
}

// ---- running ---------------------------------------------------------------------------------------------------------------------

/// Where output goes. The stages of a pipeline share what they say on stderr.
#[derive(Clone)]
struct Sink(Arc<Mutex<Box<dyn Write + Send>>>);

impl Sink {
    fn new(to: impl Write + Send + 'static) -> Sink {
        Sink(Arc::new(Mutex::new(Box::new(to))))
    }
}

impl Write for Sink {
    fn write(&mut self, data: &[u8]) -> io::Result<usize> {
        self.0.lock().unwrap().write_all(data).map(|_| data.len())
    }

    fn flush(&mut self) -> io::Result<()> {
        self.0.lock().unwrap().flush()
    }

    /// In one piece, so that a line does not arrive word by word
    fn write_fmt(&mut self, what: std::fmt::Arguments) -> io::Result<()> {
        self.write_all(what.to_string().as_bytes())
    }
}

#[derive(Clone)]
struct Source(Arc<Mutex<Box<dyn Read + Send>>>);

impl Source {
    fn new(from: impl Read + Send + 'static) -> Source {
        Source(Arc::new(Mutex::new(Box::new(from))))
    }

    /// A line without its end, byte by byte, so that the commands after it find the rest.
    fn line(&mut self) -> Option<String> {
        let (mut line, mut byte) = (Vec::new(), [0]);
        while matches!(self.read(&mut byte), Ok(1)) {
            if byte[0] == b'\n' {
                return Some(String::from_utf8_lossy(&line).into_owned());
            }
            line.push(byte[0]);
        }
        (!line.is_empty()).then(|| String::from_utf8_lossy(&line).into_owned())
    }
}

impl Read for Source {
    fn read(&mut self, to: &mut [u8]) -> io::Result<usize> {
        self.0.lock().unwrap().read(to)
    }
}

#[derive(Clone)]
struct Shell {
    cwd: String,
    vars: BTreeMap<String, String>,
    status: i32,
    exited: bool,
    gone: Arc<AtomicBool>,
}

struct Io {
    input: Source,
    out: Sink,
    err: Sink,
}

macro_rules! say {
    ($sink:expr, $($what:tt)*) => {
        writeln!($sink, $($what)*).map_err(|_| "output closed".to_string())?
    };
}

impl Shell {
    fn new(gone: Arc<AtomicBool>) -> Shell {
        let vars = [("HOME", "/"), ("EXTERNAL_STORAGE", "/sdcard"), ("TMPDIR", "/data/local/tmp"), ("ANDROID_DATA", "/data"), ("ANDROID_ROOT", "/system"), ("PATH", "/system/bin")];
        let vars = vars.iter().map(|(k, v)| (k.to_string(), v.to_string())).collect();
        Shell { cwd: "/".into(), vars, status: 0, exited: false, gone }
    }

    fn expand(&self, word: &Word) -> Vec<String> {
        let mut text = String::new();
        let mut pattern = false;
        for part in word {
            match part {
                Part::Text(t) => text += t,
                Part::Bare(t) => {
                    pattern |= t.contains(['*', '?']);
                    text += t;
                }
                Part::Var(v) => match v.as_str() {
                    "?" => text += &self.status.to_string(),
                    "$" => text += &std::process::id().to_string(),
                    v => text += self.vars.get(v).map_or("", String::as_str),
                },
            }
        }
        if pattern {
            // Only in the last part of a path
            let (folder, name) = text.rsplit_once('/').map_or((None, text.as_str()), |(f, n)| (Some(f), n));
            let names = list(&normalize(&self.cwd, folder.map_or(".", |f| if f.is_empty() { "/" } else { f }))).unwrap_or_default();
            let found: Vec<String> = names.iter().filter(|n| glob(name, n)).map(|n| folder.map_or(n.clone(), |f| format!("{f}/{n}"))).collect();
            if !found.is_empty() {
                return found;
            }
        }
        // An unquoted variable that is empty is no word at all
        if text.is_empty() && word.iter().all(|p| matches!(p, Part::Var(_))) { Vec::new() } else { vec![text] }
    }

    fn execute(&mut self, line: &str, io: &mut Io) {
        let list = match parse(line) {
            Ok(list) => list,
            Err(why) => {
                let _ = writeln!(io.err, "/system/bin/sh: {why}");
                self.status = 2;
                return;
            }
        };
        for (join, pipeline) in list {
            if self.exited || (join == "&&" && self.status != 0) || (join == "||" && self.status == 0) {
                continue;
            }
            self.status = match pipeline.as_slice() {
                [one] => self.command(one, io),
                many => self.pipeline(many, io),
            };
        }
    }

    fn pipeline(&mut self, stages: &[Simple], io: &mut Io) -> i32 {
        thread::scope(|scope| {
            let mut input = io.input.clone();
            let mut running = Vec::new();
            for (i, stage) in stages.iter().enumerate() {
                let (mut shell, err) = (self.clone(), io.err.clone());
                let (out, next) = if i + 1 == stages.len() {
                    (io.out.clone(), None)
                } else {
                    match io::pipe() {
                        Ok((read, write)) => (Sink::new(write), Some(Source::new(read))),
                        Err(_) => return 1,
                    }
                };
                let mut here = Io { input: input.clone(), out, err };
                if let Some(next) = next {
                    input = next;
                }
                running.push(scope.spawn(move || shell.command(stage, &mut here)));
            }
            drop(input);
            running.into_iter().map(|r| r.join().unwrap_or(1)).last().unwrap_or(1)
        })
    }

    fn command(&mut self, simple: &Simple, io: &mut Io) -> i32 {
        let mut words: Vec<String> = simple.words.iter().flat_map(|w| self.expand(w)).collect();
        let mut here = Io { input: io.input.clone(), out: io.out.clone(), err: io.err.clone() };
        for (op, target) in &simple.redirects {
            match (*op, target) {
                ("2>&1", _) => here.err = here.out.clone(),
                ("1>&2" | ">&2", _) => here.out = here.err.clone(),
                (op, Some(target)) => {
                    let name = self.expand(target).join(" ");
                    let at = normalize(&self.cwd, &name);
                    let done = if op == "<" {
                        if name == "/dev/null" { Ok(here.input = Source::new(io::empty())) } else { open(&at).map(|f| here.input = Source::new(f)) }
                    } else {
                        let file = if name == "/dev/null" {
                            Ok(Sink::new(io::sink()))
                        } else {
                            let append = op.ends_with(">>");
                            real(&at, true).and_then(|p| fs::File::options().create(true).write(true).append(append).truncate(!append).open(p)).map(Sink::new)
                        };
                        file.map(|sink| {
                            if op.starts_with('2') {
                                here.err = sink;
                            } else {
                                if op == "&>" {
                                    here.err = sink.clone();
                                }
                                here.out = sink;
                            }
                        })
                    };
                    if let Err(e) = done {
                        let _ = writeln!(io.err, "/system/bin/sh: can't open {name}: {}", words_of(&e));
                        return 1;
                    }
                }
                _ => {}
            }
        }
        while let Some((name, value)) = words.first().and_then(|w| w.split_once('=')).filter(|(n, _)| !n.is_empty() && n.chars().all(|c| c.is_ascii_alphanumeric() || c == '_')) {
            self.vars.insert(name.into(), value.into());
            words.remove(0);
        }
        let Some((name, args)) = words.split_first() else { return 0 };
        let name = name.strip_prefix("/system/bin/").unwrap_or(name);
        let args: Vec<&str> = args.iter().map(String::as_str).collect();
        let done = self.built_in(name, &args, &mut here);
        let _ = here.out.flush();
        match done {
            Ok(code) => code,
            Err(why) if why == "output closed" => 1,
            Err(why) => {
                let _ = writeln!(here.err, "{name}: {why}");
                1
            }
        }
    }

    fn built_in(&mut self, name: &str, args: &[&str], io: &mut Io) -> Result<i32, String> {
        let at = |path: &str| normalize(&self.cwd, path);
        let flags: String = args.iter().take_while(|a| **a != "--").filter(|a| a.len() > 1 && a.starts_with('-') && !a.starts_with("--")).flat_map(|a| a[1..].chars()).collect();
        let names: Vec<&str> = args.iter().copied().filter(|a| *a != "--" && !(a.len() > 1 && a.starts_with('-'))).collect();
        match name {
            "true" | ":" | "sync" => {}
            "false" => return Ok(1),
            "exit" => {
                self.exited = true;
                return Ok(args.first().and_then(|a| a.parse().ok()).unwrap_or(self.status));
            }
            "exec" if !args.is_empty() => {
                let code = self.built_in(args[0], &args[1..], io);
                self.exited = true;
                return code;
            }
            "sh" if args.first() == Some(&"-c") && args.len() > 1 => {
                let mut inner = self.clone();
                inner.execute(args[1], io);
                return Ok(inner.status);
            }
            "export" => {
                for (k, v) in args.iter().filter_map(|a| a.split_once('=')) {
                    self.vars.insert(k.into(), v.into());
                }
            }
            "echo" => {
                let line = !args.first().is_some_and(|a| *a == "-n");
                let text = args[usize::from(!line)..].join(" ");
                write!(io.out, "{text}{}", if line { "\n" } else { "" }).map_err(|_| "output closed")?;
            }
            "pwd" => say!(io.out, "{}", self.cwd),
            "cd" => {
                let to = at(args.first().copied().unwrap_or("/"));
                match look(&to, true) {
                    Ok(m) if m.as_ref().is_none_or(|m| m.is_dir()) => self.cwd = to,
                    Ok(_) => return Err(format!("{to}: Not a directory")),
                    Err(e) => return Err(format!("{to}: {}", words_of(&e))),
                }
            }
            "test" | "[" => {
                let args = if name == "[" { args.strip_suffix(&["]"]).ok_or("missing ]")? } else { args };
                let (not, args) = if args.first() == Some(&"!") { (true, &args[1..]) } else { (false, args) };
                let kind = |p: &str| look(&at(p), true).ok().map(|m| m.is_none_or(|m| m.is_dir()));
                let yes = match args {
                    ["-e", p] => kind(p).is_some(),
                    ["-d", p] => kind(p) == Some(true),
                    ["-f", p] => kind(p) == Some(false),
                    ["-n", s] => !s.is_empty(),
                    ["-z", s] => s.is_empty(),
                    [a, "=", b] => a == b,
                    [a, "!=", b] => a != b,
                    [s] => !s.is_empty(),
                    _ => return Err("unsupported expression".into()),
                };
                return Ok(i32::from(yes == not));
            }
            "sleep" => {
                let seconds: f64 = args.first().and_then(|a| a.parse().ok()).filter(|s| *s >= 0.0).ok_or("needs a number of seconds")?;
                let until = Instant::now() + Duration::from_secs_f64(seconds.min(1e7));
                while Instant::now() < until && !self.gone.load(Ordering::Relaxed) {
                    thread::sleep(Duration::from_millis(50).min(until - Instant::now().min(until)));
                }
            }
            "id" => say!(io.out, "uid=2000(shell) gid=2000(shell) groups=2000(shell),1007(log) context=u:r:shell:s0"),
            "whoami" => say!(io.out, "shell"),
            "uname" => {
                let all = flags.contains('a');
                let mut said = Vec::new();
                if all || flags.is_empty() || flags.contains('s') {
                    said.push("Linux");
                }
                if all {
                    said.push("localhost");
                }
                if all || flags.contains('m') {
                    said.push("aarch64");
                }
                say!(io.out, "{}", said.join(" "));
            }
            "date" => {
                let now = SystemTime::now().duration_since(SystemTime::UNIX_EPOCH).map_or(0, |d| d.as_secs() as i64);
                match args {
                    [] => say!(io.out, "{}", logcat::format_time("%a %b %e %H:%M:%S %Z %Y", now)),
                    [f] if f.starts_with('+') => say!(io.out, "{}", logcat::format_time(&f[1..], now)),
                    _ => return Err("only date [+FORMAT] works; the clock is the Mac's".into()),
                }
            }
            "df" => df(&names, io)?,
            "getprop" => {
                let props = properties()?;
                match names.first() {
                    Some(key) => say!(io.out, "{}", props.get(*key).map_or(args.get(1).copied().unwrap_or(""), String::as_str)),
                    None => {
                        for (k, v) in props {
                            say!(io.out, "[{k}]: [{v}]");
                        }
                    }
                }
            }
            "setprop" => return Err("properties cannot be changed on CapDroid".into()),
            "cat" => {
                let mut code = 0;
                for path in if names.is_empty() { vec!["-"] } else { names } {
                    let copied = if path == "-" {
                        copy_through(&mut io.input, &mut io.out)
                    } else if path == "/dev/null" {
                        Ok(0)
                    } else {
                        open(&at(path)).and_then(|mut f| io::copy(&mut f, &mut io.out))
                    };
                    if let Err(e) = copied {
                        say!(io.err, "cat: {path}: {}", words_of(&e));
                        code = 1;
                    }
                }
                return Ok(code);
            }
            "ls" => return self.ls(&flags, &names, io),
            "mkdir" | "rm" | "rmdir" | "touch" => {
                if names.is_empty() {
                    return if flags.contains('f') { Ok(0) } else { Err("needs a path".into()) };
                }
                let modes = if name == "mkdir" && flags.contains('m') { 1 } else { 0 };
                let mut code = 0;
                for path in &names[modes..] {
                    let done = real(&at(path), true).and_then(|file| match name {
                        "mkdir" if flags.contains('p') => fs::create_dir_all(file),
                        "mkdir" => fs::create_dir(file),
                        "rmdir" => fs::remove_dir(file),
                        "touch" => fs::File::options().create(true).append(true).open(file).and_then(|f| f.set_modified(SystemTime::now())),
                        _ if fs::symlink_metadata(&file)?.is_dir() && flags.contains(['r', 'R']) => fs::remove_dir_all(file),
                        _ => fs::remove_file(file),
                    });
                    match done {
                        Err(e) if flags.contains('f') && e.kind() == io::ErrorKind::NotFound => {}
                        Err(e) => {
                            say!(io.err, "{name}: {path}: {}", words_of(&e));
                            code = 1;
                        }
                        Ok(()) => {}
                    }
                }
                return Ok(code);
            }
            "cp" | "mv" => {
                let Some((to, from)) = names.split_last().filter(|(_, from)| !from.is_empty()) else { return Err("needs a source and a destination".into()) };
                let folder = look(&at(to), true).is_ok_and(|m| m.is_none_or(|m| m.is_dir()));
                if from.len() > 1 && !folder {
                    return Err(format!("{to}: Not a directory"));
                }
                for path in from {
                    let source = at(path);
                    let target = if folder { format!("{}/{}", at(to), source.rsplit('/').next().unwrap_or("")) } else { at(to) };
                    let done = (|| {
                        let (a, b) = (real(&source, name == "mv")?, real(&target, true)?);
                        if b.starts_with(&a) {
                            return Err(io::Error::from_raw_os_error(22));
                        }
                        // Instances are folders of one disk, so a move is a rename
                        if name == "mv" { fs::rename(a, b) } else { copy(&source, &target, flags.contains(['r', 'R', 'a'])) }
                    })();
                    done.map_err(|e| format!("{path}: {}", words_of(&e)))?;
                }
            }
            "chmod" => {
                let Some((mode, files)) = names.split_first().filter(|(_, f)| !f.is_empty()) else { return Err("needs a mode and a file".into()) };
                for path in files {
                    let file = real(&at(path), true).map_err(|e| format!("{path}: {}", words_of(&e)))?;
                    let old = fs::metadata(&file).map_err(|e| format!("{path}: {}", words_of(&e)))?.permissions().mode();
                    let new = match *mode {
                        "+x" | "a+x" | "u+x" => old | 0o111,
                        "+r" | "a+r" => old | 0o444,
                        "+w" | "u+w" => old | 0o200,
                        m => u32::from_str_radix(m, 8).map_err(|_| format!("unsupported mode: {m}"))?,
                    };
                    // The owner is the Mac's user, who has to be able to remove it again
                    let keep = if fs::metadata(&file).is_ok_and(|m| m.is_dir()) { 0o700 } else { 0o400 };
                    fs::set_permissions(file, fs::Permissions::from_mode(new & 0o777 | keep)).map_err(|e| format!("{path}: {}", words_of(&e)))?;
                }
            }
            "chown" => {
                if !matches!(names.first().copied(), Some("shell:shell" | "shell" | "2000:2000")) {
                    return Err("the phone has no other users".into());
                }
                for path in &names[1..] {
                    look(&at(path), true).map_err(|e| format!("{path}: {}", words_of(&e)))?;
                }
            }
            "stat" => {
                let (mut format, mut files) = (None, Vec::new());
                let mut words = args.iter();
                while let Some(&word) = words.next() {
                    match word {
                        "-c" => format = words.next().copied(),
                        "-L" => {}
                        _ => files.push(word),
                    }
                }
                for path in files {
                    let m = look(&at(path), args.contains(&"-L")).map_err(|e| format!("{path}: {}", words_of(&e)))?;
                    let (mode, size, time) = m.as_ref().map_or((0o040771, 4096, 0), |m| (m.mode(), m.len(), m.mtime()));
                    let kind = match mode & 0o170000 {
                        0o040000 => "directory",
                        0o120000 => "symbolic link",
                        _ => "regular file",
                    };
                    let format = format.unwrap_or("  File: %n\n  Size: %s\t Type: %F\n  Mode: (%a/%A)\n Modify: %y");
                    let mut said = String::new();
                    let mut chars = format.chars();
                    while let Some(c) = chars.next() {
                        if c != '%' {
                            said.push(c);
                            continue;
                        }
                        said += &match chars.next() {
                            Some('n') => path.to_string(),
                            Some('s') => size.to_string(),
                            Some('a') => format!("{:o}", mode & 0o7777),
                            Some('A') => rights(mode),
                            Some('F') => kind.to_string(),
                            Some('Y') => time.to_string(),
                            Some('y') => logcat::format_time("%Y-%m-%d %H:%M:%S", time),
                            Some('u' | 'g') => "2000".to_string(),
                            Some('U' | 'G') => "shell".to_string(),
                            other => return Err(format!("unsupported format %{}", other.unwrap_or(' '))),
                        };
                    }
                    say!(io.out, "{said}");
                }
            }
            "grep" => return grep(args, &self.cwd, io),
            "head" | "tail" => {
                let mut count = 10;
                let mut file = None;
                let mut words = args.iter();
                while let Some(&word) = words.next() {
                    if word == "-n" {
                        count = words.next().and_then(|n| n.parse().ok()).ok_or("-n needs a number")?;
                    } else if let Some(n) = word.strip_prefix('-') {
                        count = n.trim_start_matches('n').parse().map_err(|_| format!("unsupported option: {word}"))?;
                    } else {
                        file = Some(word);
                    }
                }
                let lines = all_lines(file, &self.cwd, io)?;
                let skip = if name == "tail" { lines.len().saturating_sub(count) } else { 0 };
                for line in lines.iter().skip(skip).take(count) {
                    say!(io.out, "{line}");
                }
            }
            "wc" => {
                let mut bytes = Vec::new();
                match names.first() {
                    Some(f) => open(&at(f)).and_then(|mut f| f.read_to_end(&mut bytes)),
                    None => io.input.read_to_end(&mut bytes),
                }
                .map_err(|e| words_of(&e))?;
                let text = String::from_utf8_lossy(&bytes);
                let counts = [('l', bytes.iter().filter(|&&b| b == b'\n').count()), ('w', text.split_whitespace().count()), ('c', bytes.len())];
                let said: Vec<String> = counts.iter().filter(|(f, _)| flags.is_empty() || flags.contains(*f)).map(|(_, n)| n.to_string()).collect();
                say!(io.out, "{}{}", said.join(" "), names.first().map(|n| format!(" {n}")).unwrap_or_default());
            }
            "sort" => {
                let mut lines = all_lines(names.first().copied(), &self.cwd, io)?;
                lines.sort();
                if flags.contains('r') {
                    lines.reverse();
                }
                if flags.contains('u') {
                    lines.dedup();
                }
                for line in lines {
                    say!(io.out, "{line}");
                }
            }
            "ps" => ps(args, io)?,
            "pidof" => {
                let found: Vec<String> = processes().iter().filter(|p| names.contains(&p.package.as_str())).map(|p| p.pid.to_string()).collect();
                if found.is_empty() {
                    return Ok(1);
                }
                say!(io.out, "{}", found[..if flags.contains('s') { 1 } else { found.len() }].join(" "));
            }
            "am" => return am(args, io),
            "pm" => return pm(args, &self.cwd, io),
            "cmd" => match args.split_first() {
                Some((&"package", rest)) => return pm(rest, &self.cwd, io),
                Some((&"activity", rest)) => return am(rest, io),
                Some((&"window", rest)) => return self.built_in("wm", rest, io),
                Some((&"input", rest)) => return self.built_in("input", rest, io),
                _ => return Err(format!("Can't find service: {}", args.first().unwrap_or(&""))),
            },
            "monkey" => match args {
                ["-p", package, rest @ ..] if rest.last() == Some(&"1") => return am(&["start", "-p", package], io),
                _ => return Err("only monkey -p PACKAGE ... 1, which starts an app, works on CapDroid".into()),
            },
            "input" => input(args)?,
            "wm" => {
                let (width, height, density) = display()?;
                match args {
                    ["size"] => say!(io.out, "Physical size: {width}x{height}"),
                    ["density"] => say!(io.out, "Physical density: {density}"),
                    _ => return Err("only wm size and wm density work: the screen cannot be changed here".into()),
                }
            }
            "dumpsys" => {
                if args.is_empty() {
                    return Err("name a service, for example: dumpsys activity activities".into());
                }
                let instance = match args.iter().find_map(|a| instance_of(a.split('/').next()?)) {
                    Some(instance) => instance.name,
                    None => front()?,
                };
                let said = ask(&instance, &format!("dumpsys {}", args.join(" ")))?;
                writeln!(io.out, "{}", said.trim_end_matches('\n')).map_err(|_| "output closed")?;
            }
            "settings" => return settings(args, io),
            "uiautomator" => return uiautomator(args, io),
            "screencap" => {
                if !flags.contains('p') && !names.first().is_some_and(|n| n.ends_with(".png")) {
                    return Err("only PNG pictures here: use screencap -p".into());
                }
                let instance = front()?;
                let picture = crate::ask(&instance, "screenshot")?;
                match names.first() {
                    Some(file) => create(&at(file)).and_then(|mut f| f.write_all(&picture)).map_err(|e| format!("{file}: {}", words_of(&e)))?,
                    None => io.out.write_all(&picture).map_err(|_| "output closed")?,
                }
            }
            "logcat" => {
                let options = logcat::Options::parse(args, false)?;
                match options.file() {
                    Some(file) => {
                        let mut file = create(&at(file)).map_err(|e| format!("{file}: {}", words_of(&e)))?;
                        logcat::run(None, &options, &mut file, &self.gone)?;
                    }
                    None => logcat::run(None, &options, &mut io.out, &self.gone)?,
                }
            }
            "run-as" => {
                let package = args.first().ok_or("needs a package")?;
                match read_apk(package) {
                    None => return Err(format!("unknown package: {package}")),
                    Some(a) if !a.debuggable => return Err(format!("package not debuggable: {package}")),
                    Some(_) => {}
                }
                let mut inner = self.clone();
                inner.cwd = format!("/data/data/{package}");
                return Ok(match args.get(1) {
                    Some(command) => inner.built_in(command, &args[2..], io)?,
                    None => 0,
                });
            }
            _ => {
                say!(io.err, "/system/bin/sh: {name}: inaccessible or not found");
                return Ok(127);
            }
        }
        Ok(0)
    }

    fn ls(&self, flags: &str, names: &[&str], io: &mut Io) -> Result<i32, String> {
        let names = if names.is_empty() { vec!["."] } else { names.to_vec() };
        let mut code = 0;
        let mut queue: Vec<(String, String, bool)> = names.iter().rev().map(|n| (n.to_string(), normalize(&self.cwd, n), names.len() > 1 || flags.contains('R'))).collect();
        while let Some((shown, at, titled)) = queue.pop() {
            let row = |name: &str, path: &str| -> String {
                if !flags.contains('l') {
                    return name.to_string();
                }
                let m = look(path, false).ok().flatten();
                let (mode, links, size, time) = m.as_ref().map_or((0o040771, 2, 4096, 0), |m| (m.mode(), m.nlink(), m.len(), m.mtime()));
                format!("{} {links:>2} shell shell {size:>8} {} {name}", rights(mode), logcat::format_time("%Y-%m-%d %H:%M", time))
            };
            let folder = match look(&at, true) {
                Ok(m) => !flags.contains('d') && m.is_none_or(|m| m.is_dir()),
                Err(e) => {
                    say!(io.err, "ls: {shown}: {}", words_of(&e));
                    code = 1;
                    continue;
                }
            };
            if !folder {
                say!(io.out, "{}", row(&shown, &at));
                continue;
            }
            let found = match list(&at) {
                Ok(found) => found,
                Err(e) => {
                    say!(io.err, "ls: {shown}: {}", words_of(&e));
                    code = 1;
                    continue;
                }
            };
            if titled {
                say!(io.out, "{shown}:");
            }
            if flags.contains('l') {
                say!(io.out, "total {}", found.len());
            }
            let mut below = Vec::new();
            for name in found.iter().filter(|n| flags.contains('a') || !n.starts_with('.')) {
                let path = format!("{}/{name}", at.trim_end_matches('/'));
                say!(io.out, "{}", row(name, &path));
                if flags.contains('R') && look(&path, false).is_ok_and(|m| m.is_none_or(|m| m.is_dir())) {
                    below.push((format!("{}/{name}", shown.trim_end_matches('/')), path, true));
                }
            }
            queue.extend(below.into_iter().rev());
        }
        Ok(code)
    }
}

/// Passes on each piece as it comes, for a `cat` that someone types into.
fn copy_through(from: &mut Source, to: &mut Sink) -> io::Result<u64> {
    let (mut piece, mut all) = (vec![0; 1 << 16], 0);
    loop {
        let n = from.read(&mut piece)?;
        if n == 0 {
            return Ok(all);
        }
        to.write_all(&piece[..n])?;
        to.flush()?;
        all += n as u64;
    }
}

fn glob(pattern: &str, name: &str) -> bool {
    fn here(p: &[char], n: &[char]) -> bool {
        match p.split_first() {
            None => n.is_empty(),
            Some(('*', rest)) => (0..=n.len()).any(|i| here(rest, &n[i..])),
            Some((c, rest)) => n.split_first().is_some_and(|(first, n)| (*c == '?' || c == first) && here(rest, n)),
        }
    }
    let chars = |s: &str| s.chars().collect::<Vec<_>>();
    (pattern.starts_with('.') || !name.starts_with('.')) && here(&chars(pattern), &chars(name))
}

/// What Android says of an error, without the number that Rust adds.
fn words_of(e: &io::Error) -> String {
    let said = e.to_string();
    said.split(" (os error").next().unwrap_or(&said).to_string()
}

fn rights(mode: u32) -> String {
    let kind = match mode & 0o170000 {
        0o040000 => 'd',
        0o120000 => 'l',
        0o140000 => 's',
        _ => '-',
    };
    std::iter::once(kind).chain("rwxrwxrwx".chars().enumerate().map(|(i, c)| if mode & (0o400 >> i) != 0 { c } else { '-' })).collect()
}

fn copy(from: &str, to: &str, deep: bool) -> io::Result<()> {
    if look(from, true)?.is_none_or(|m| m.is_dir()) {
        if !deep {
            return Err(io::Error::from_raw_os_error(21));
        }
        fs::create_dir_all(real(to, true)?)?;
        for name in list(from)? {
            copy(&format!("{from}/{name}"), &format!("{to}/{name}"), deep)?;
        }
    } else {
        fs::copy(real(from, false)?, real(to, true)?)?;
    }
    Ok(())
}

fn all_lines(file: Option<&str>, cwd: &str, io: &mut Io) -> Result<Vec<String>, String> {
    let mut bytes = Vec::new();
    match file {
        Some(f) => open(&normalize(cwd, f)).and_then(|mut f| f.read_to_end(&mut bytes)).map_err(|e| format!("{f}: {}", words_of(&e)))?,
        None => io.input.read_to_end(&mut bytes).map_err(|e| words_of(&e))?,
    };
    Ok(String::from_utf8_lossy(&bytes).lines().map(str::to_string).collect())
}

/// Line by line as they come, so that `logcat | grep` shows each at once.
fn grep(args: &[&str], cwd: &str, io: &mut Io) -> Result<i32, String> {
    let (mut invert, mut fold, mut count_only, mut fixed, mut quiet, mut patterns, mut files) = (false, false, false, false, false, Vec::new(), Vec::new());
    let mut words = args.iter();
    while let Some(&word) = words.next() {
        match word {
            "-e" => patterns.push(words.next().copied().ok_or("-e needs a pattern")?),
            w if w.len() > 1 && w.starts_with('-') => {
                for c in w[1..].chars() {
                    match c {
                        'v' => invert = true,
                        'i' => fold = true,
                        'c' => count_only = true,
                        'F' => fixed = true,
                        'q' => quiet = true,
                        _ => return Err(format!("unsupported option: -{c}")),
                    }
                }
            }
            w if patterns.is_empty() => patterns.push(w),
            w => files.push(w),
        }
    }
    if patterns.is_empty() {
        return Err("needs a pattern".into());
    }
    let hit = |line: &str| {
        patterns.iter().flat_map(|p| p.split("\\|")).any(|p| {
            if !fixed {
                matches(p, line, fold)
            } else if fold {
                line.to_lowercase().contains(&p.to_lowercase())
            } else {
                line.contains(p)
            }
        }) != invert
    };
    let mut source = match files.first() {
        Some(f) => Source::new(open(&normalize(cwd, f)).map_err(|e| format!("{f}: {}", words_of(&e)))?),
        None => io.input.clone(),
    };
    let mut found = 0;
    while let Some(line) = source.line() {
        if hit(&line) {
            found += 1;
            if quiet {
                break;
            }
            if !count_only {
                say!(io.out, "{line}");
                io.out.flush().map_err(|_| "output closed")?;
            }
        }
    }
    if count_only {
        say!(io.out, "{found}");
    }
    Ok(i32::from(found == 0))
}

fn df(paths: &[&str], io: &mut Io) -> Result<(), String> {
    use std::os::unix::ffi::OsStrExt;
    #[repr(C)]
    #[derive(Default)]
    struct Statvfs {
        bsize: u64,
        frsize: u64,
        blocks: u32,
        free: u32,
        available: u32,
        files: [u32; 3],
        rest: [u64; 3],
    }
    unsafe extern "C" {
        fn statvfs(path: *const u8, into: *mut Statvfs) -> i32;
    }
    let mut path = shared().map_err(|e| e.to_string())?.as_os_str().as_bytes().to_vec();
    path.push(0);
    let mut s = Statvfs::default();
    // SAFETY: the path ends with 0 and `s` is Darwin's struct statvfs
    if unsafe { statvfs(path.as_ptr(), &mut s) } != 0 {
        return Err(words_of(&io::Error::last_os_error()));
    }
    let k = |blocks: u32| u64::from(blocks) * s.frsize / 1024;
    say!(io.out, "Filesystem     1K-blocks      Used Available Use% Mounted on");
    for at in if paths.is_empty() { &["/data"][..] } else { paths } {
        let (all, free, available) = (k(s.blocks), k(s.free), k(s.available));
        let percent = (all - free) * 100 / (all - free + available).max(1);
        say!(io.out, "{:<12} {all:>11} {:>9} {available:>9} {percent:>3}% {at}", "/dev/fuse", all - free);
    }
    Ok(())
}

/// What Android's own code would read, with what an instance sets itself.
fn properties() -> Result<BTreeMap<String, String>, String> {
    let file = crate::home()?.join("system/build.prop");
    let text = fs::read_to_string(&file).map_err(|e| format!("{}: {e}", file.display()))?;
    let mut all: BTreeMap<String, String> = text.lines().filter(|l| !l.starts_with('#')).filter_map(|l| l.split_once('=')).map(|(k, v)| (k.into(), v.into())).collect();
    if let Some(zone) = fs::read_link("/etc/localtime").ok().and_then(|p| p.to_str()?.split_once("zoneinfo/").map(|z| z.1.to_string())) {
        all.insert("persist.sys.timezone".into(), zone);
    }
    all.insert("ro.sf.lcd_density".into(), display()?.2.to_string());
    Ok(all)
}

/// Width, height and density of the front app's screen, or of a phone's if nothing runs.
fn display() -> Result<(u32, u32, u32), String> {
    let kept = front().ok().and_then(|name| fs::read_to_string(Instance::new(&name).ok()?.path.join("profile.json")).ok());
    let text = kept.or_else(|| crate::profile("phone")).ok_or("there is no profile")?;
    let number = |key: &str| {
        let after = text.split_once(&format!("\"{key}\""))?.1.trim_start().strip_prefix(':')?.trim_start();
        after.split(|c: char| !c.is_ascii_digit()).next()?.parse().ok()
    };
    Ok((number("width").ok_or("a damaged profile")?, number("height").ok_or("a damaged profile")?, number("densityDpi").ok_or("a damaged profile")?))
}

fn ps(args: &[&str], io: &mut Io) -> Result<(), String> {
    let mut columns: Vec<String> = "USER PID PPID VSZ RSS WCHAN ADDR S NAME".split(' ').map(str::to_string).collect();
    if let Some(at) = args.iter().position(|a| *a == "-o") {
        columns = args.get(at + 1).ok_or("-o needs columns")?.split(',').map(str::to_uppercase).collect();
    }
    say!(io.out, "{}", columns.iter().map(|c| format!("{c:<10}")).collect::<String>().trim_end());
    let mut all = processes();
    all.sort_by_key(|p| p.pid);
    for p in all {
        let row: String = columns
            .iter()
            .map(|c| {
                let value = match c.as_str() {
                    "USER" | "UID" => "u0_a0".into(),
                    "PID" => p.pid.to_string(),
                    "PPID" => "1".into(),
                    "NAME" | "CMD" | "CMDLINE" | "ARGS" | "COMM" => p.package.clone(),
                    "S" => "S".into(),
                    _ => "0".into(),
                };
                format!("{value:<9} ")
            })
            .collect();
        say!(io.out, "{}", row.trim_end());
    }
    Ok(())
}

fn input(args: &[&str]) -> Result<(), String> {
    let mut words = args;
    if words.first() == Some(&"-d") {
        words = words.get(2..).unwrap_or_default();
    }
    if words.first().is_some_and(|w| ["touchscreen", "keyboard", "mouse", "touchpad", "dpad", "stylus"].contains(w)) {
        words = &words[1..];
    }
    let line = match words {
        ["text", text @ ..] if !text.is_empty() => format!("input text {}", crate::json(&text.join(" ").replace("%s", " "))),
        ["tap", _, _] | ["swipe", _, _, _, _] | ["swipe", _, _, _, _, _] => format!("input {}", words.join(" ")),
        ["draganddrop", rest @ ..] if rest.len() >= 4 => format!("input swipe {}", rest.join(" ")),
        ["keyevent", keys @ ..] => {
            let keys: Vec<&str> = keys.iter().copied().filter(|k| !k.starts_with("--")).collect();
            if matches!(keys.as_slice(), ["HOME" | "KEYCODE_HOME" | "3"]) {
                "home".into()
            } else {
                format!("input key {}", keys.join(" "))
            }
        }
        ["motionevent", what @ ("DOWN" | "UP" | "MOVE" | "CANCEL"), x, y] => format!("input touch {} {x} {y}", what.to_lowercase()),
        _ => return Err("usage: input tap X Y | swipe X1 Y1 X2 Y2 [MS] | text TEXT | keyevent KEYS | motionevent DOWN|UP|MOVE|CANCEL X Y".into()),
    };
    ask(&front()?, &line).map(drop)
}

fn am(args: &[&str], io: &mut Io) -> Result<i32, String> {
    let Some((&what, rest)) = args.split_first() else { return Err("needs a command".into()) };
    match what {
        "force-stop" => {
            let package = rest.last().ok_or("force-stop needs a package")?;
            for p in processes().into_iter().filter(|p| p.package == *package) {
                force_stop(&p.instance)?;
            }
            Ok(0)
        }
        "start" | "start-activity" => am_start(rest, io),
        "broadcast" => {
            let package = rest.windows(2).find_map(|w| match w[0] {
                "-n" => w[1].split('/').next(),
                "-p" => Some(w[1]),
                _ => None,
            });
            let instance = match package {
                Some(p) => instance_of(p).ok_or_else(|| format!("there is no app {p}"))?.name,
                None => front()?,
            };
            say!(io.out, "Broadcasting: Intent {{ {} }}", rest.join(" "));
            let said = ask(&instance, &am_line("broadcast", rest)).map_err(|e| format!("Error: {e}"))?;
            say!(io.out, "{said}");
            Ok(0)
        }
        _ => Err(format!("am {what} is not supported on CapDroid")),
    }
}

/// An `am` command for the app, with its words kept apart.
fn am_line<T: AsRef<str>>(what: &str, words: &[T]) -> String {
    let all: Vec<String> = std::iter::once(what).chain(words.iter().map(AsRef::as_ref)).map(crate::json).collect();
    format!("am [{}]", all.join(","))
}

/// Whether the activity at the bottom of the task, in what `dumpsys activity activities` says, is this component.
fn began_with(dump: &str, component: &str) -> bool {
    let long = |c: &str| c.split_once('/').map(|(p, a)| if a.starts_with('.') { format!("{p}/{p}{a}") } else { c.to_string() });
    let first = dump.lines().find_map(|l| l.split_once("Hist #0: ActivityRecord{")?.1.split_once('}'));
    first.and_then(|(record, _)| long(record.rsplit(' ').find(|w| w.contains('/'))?)) == long(component)
}

fn am_start(args: &[&str], io: &mut Io) -> Result<i32, String> {
    let (mut wait, mut stop, mut package, mut component, mut plain) = (false, false, None, None, true);
    let mut intent: Vec<String> = Vec::new();
    let mut words = args.iter();
    while let Some(&word) = words.next() {
        match word {
            "-W" => wait = true,
            "-S" => stop = true,
            "--splashscreen-show-icon" => {}
            "--user" | "--display" | "--windowingMode" => {
                words.next();
            }
            "-D" | "-N" => return Err(format!("am start {word}: debugging apps is not possible on CapDroid's engine yet")),
            "-P" | "-R" | "--start-profiler" | "--sampling" | "--streaming" | "--attach-agent" | "--track-allocation" => return Err(format!("am start {word} is not supported")),
            "-n" | "-p" | "-a" | "-c" => {
                let value = *words.next().ok_or_else(|| format!("{word} needs a value"))?;
                match word {
                    "-n" => component = Some(value.to_string()),
                    "-p" => package = Some(value.to_string()),
                    "-a" => plain &= value == "android.intent.action.MAIN",
                    _ => plain &= value == "android.intent.category.LAUNCHER",
                }
                intent.extend([word.to_string(), value.to_string()]);
            }
            w if w.contains('/') && !w.contains(':') && component.is_none() => {
                component = Some(w.to_string());
                intent.extend(["-n".to_string(), w.to_string()]);
            }
            w => {
                plain = false;
                intent.push(w.to_string());
            }
        }
    }
    if let Some(c) = &component {
        package = c.split('/').next().map(str::to_string);
    }
    let (instance, package) = match package {
        Some(p) => (instance_of(&p).ok_or_else(|| format!("Error: Activity class {{{}}} does not exist.", component.as_ref().unwrap_or(&p)))?, p),
        // An intent for whoever takes it: the app in front finds out
        None => {
            let p = front_process().map_err(|_| "Error: name the app with -n or -p")?;
            (p.instance, p.package)
        }
    };
    if stop {
        force_stop(&instance)?;
    }
    let running = instance.is_running();
    let target = component.as_ref().map_or(format!("pkg={package}"), |c| format!("cmp={c}"));
    say!(io.out, "Starting: Intent {{ {target} }}");
    if !running {
        // With nothing but the component, the app starts as from its icon
        let words = if plain && component.is_none() { Vec::new() } else { intent };
        start(&instance, &package, &words)?;
    } else {
        ask(&instance.name, "front")?;
        // As on a phone: starting the screen that the app began with just brings the app back
        let first = plain && component.as_ref().is_none_or(|c| began_with(&ask(&instance.name, "dumpsys activity activities").unwrap_or_default(), c));
        if first {
            say!(io.out, "Warning: Activity not started, its current task has been brought to the front");
        } else {
            ask(&instance.name, &am_line("start", &intent)).map_err(|e| format!("Error: {e}"))?;
        }
    }
    if wait {
        say!(io.out, "Status: ok\nLaunchState: {}\nActivity: {}\nComplete", if running { "HOT" } else { "COLD" }, component.unwrap_or(package));
    }
    Ok(0)
}

// ---- pm --------------------------------------------------------------------------------------------------------------------------

/// The folder that collects the parts of one installation.
fn session_folder(number: u32) -> io::Result<PathBuf> {
    Ok(shared()?.join(format!("tmp/session-{number}")))
}

fn new_session() -> io::Result<(u32, PathBuf)> {
    static NEXT: AtomicU32 = AtomicU32::new(1);
    loop {
        let number = (std::process::id() % 100_000) * 1000 + NEXT.fetch_add(1, Ordering::Relaxed);
        let folder = session_folder(number)?;
        fs::create_dir_all(folder.parent().ok_or_else(denied)?)?;
        match fs::create_dir(&folder) {
            Err(e) if e.kind() == io::ErrorKind::AlreadyExists => {}
            done => return done.map(|_| (number, folder)),
        }
    }
}

/// Puts an APK into the session: from stdin, or from a file of the phone.
fn take_apk(to: &Path, size: Option<u64>, from: Option<&str>, cwd: &str, io: &mut Io) -> Result<u64, String> {
    let mut file = fs::File::create(to).map_err(|e| words_of(&e))?;
    let written = match (size, from) {
        (_, Some(path)) if path != "-" => open(&normalize(cwd, path)).and_then(|mut f| io::copy(&mut f, &mut file)).map_err(|e| format!("{path}: {}", words_of(&e)))?,
        (Some(size), _) => io::copy(&mut io.input.clone().take(size), &mut file).map_err(|e| words_of(&e))?,
        _ => return Err("an APK, or -S with its size, is missing".into()),
    };
    if size.is_some_and(|s| s != written) {
        return Err(format!("got {written} of {} bytes", size.unwrap_or(0)));
    }
    Ok(written)
}

/// Installs all the APKs of a session, into the instance that is named like the app.
fn install(folder: &Path) -> Result<(), (String, String)> {
    let failed = |why: String| ("INSTALL_FAILED_INTERNAL_ERROR".to_string(), why);
    let mut files: Vec<PathBuf> = fs::read_dir(folder).map_err(|e| failed(e.to_string()))?.flatten().map(|e| e.path()).collect();
    files.sort();
    let first = files.first().ok_or_else(|| failed("there is no APK".into()))?;
    let (app, _) = apk::read(first).map_err(|(code, why)| (code.to_string(), why))?;
    let instance = Instance::new(&app.package).map_err(failed)?;
    if app.package == WEBVIEW {
        return Err(("INSTALL_FAILED_INVALID_APK".into(), format!("{WEBVIEW} belongs to the phone itself")));
    }
    force_stop(&instance).map_err(failed)?;
    let _held = instance.lock().map_err(|e| failed(e.to_string()))?.ok_or_else(|| failed(format!("{} is running", instance.name)))?;
    instance.install(folder).map_err(|(code, why)| (code.to_string(), why))?;
    crate::prepare::now(&instance, &app.package);
    Ok(())
}

fn report(done: Result<(), (String, String)>, io: &mut Io) -> Result<i32, String> {
    match done {
        Ok(()) => {
            say!(io.out, "Success");
            Ok(0)
        }
        Err((code, why)) => {
            say!(io.out, "Failure [{code}: {why}]");
            Ok(1)
        }
    }
}

/// The options of `pm install` that are followed by a value.
const VALUED: [&str; 9] = ["-i", "-p", "--user", "--install-reason", "--abi", "--pkg", "--originating-uri", "--referrer", "--install-location"];

fn pm(args: &[&str], cwd: &str, io: &mut Io) -> Result<i32, String> {
    let Some((&what, rest)) = args.split_first() else { return Err("needs a command".into()) };
    let (mut flags, mut names, mut size) = (Vec::new(), Vec::new(), None);
    let mut words = rest.iter();
    while let Some(&word) = words.next() {
        if word == "-S" {
            size = Some(words.next().and_then(|s| s.parse().ok()).ok_or("-S needs a size")?);
        } else if VALUED.contains(&word) {
            words.next();
        } else if word.len() > 1 && word.starts_with('-') {
            flags.push(word);
        } else {
            names.push(word);
        }
    }
    match what {
        "list" if names.first() == Some(&"packages") => {
            // The WebView is the one app of the system; the user installed all others
            let listed = |p: &String| match (p == WEBVIEW, flags.contains(&"-s"), flags.contains(&"-3")) {
                (system, true, _) => system,
                (system, _, true) => !system,
                _ => true,
            };
            for package in packages().iter().filter(|p| listed(p)).filter(|p| names.get(1).is_none_or(|f| p.contains(f))) {
                let file = if flags.contains(&"-f") { format!("{}/base.apk=", shown(package)) } else { String::new() };
                let version = if flags.contains(&"--show-versioncode") { format!(" versionCode:{}", read_apk(package).map_or(0, |a| a.version)) } else { String::new() };
                say!(io.out, "package:{file}{package}{version}");
            }
        }
        "path" => {
            let package = names.first().ok_or("path needs a package")?;
            let Some(instance) = owner(package) else { return Ok(1) };
            let mut parts: Vec<String> = fs::read_dir(instance.app(package)).map_err(|e| words_of(&e))?.filter_map(|e| e.ok()?.file_name().into_string().ok()).collect();
            parts.retain(|p| p.ends_with(".apk"));
            parts.sort();
            for part in parts {
                say!(io.out, "package:{}/{part}", shown(package));
            }
        }
        "install" => {
            let (_, folder) = new_session().map_err(|e| words_of(&e))?;
            let done = (|| {
                if names.is_empty() {
                    take_apk(&folder.join("0.apk"), size, None, cwd, io)?;
                }
                for (i, name) in names.iter().enumerate() {
                    take_apk(&folder.join(format!("{i}.apk")), size, Some(name), cwd, io)?;
                }
                Ok::<_, String>(())
            })();
            let done = done.map_err(|why| ("INSTALL_FAILED_INTERNAL_ERROR".to_string(), why)).and_then(|_| install(&folder));
            let _ = fs::remove_dir_all(folder);
            if flags.contains(&"-g") && done.is_ok() {
                say!(io.err, "Warning: -g is not supported: grant permissions with pm grant once the app runs");
            }
            return report(done, io);
        }
        "install-create" => {
            let (number, _) = new_session().map_err(|e| words_of(&e))?;
            say!(io.out, "Success: created install session [{number}]");
        }
        "install-write" | "install-commit" | "install-abandon" => {
            let number: u32 = names.first().and_then(|n| n.parse().ok()).ok_or("needs a session")?;
            let folder = session_folder(number).map_err(|e| words_of(&e))?;
            if !folder.is_dir() {
                return Err(format!("there is no session {number}"));
            }
            match what {
                "install-write" => {
                    let part = names.get(1).ok_or("needs a name for the part")?.replace('/', "_");
                    let written = take_apk(&folder.join(format!("{part}.part.apk")), size, names.get(2).copied(), cwd, io)?;
                    say!(io.out, "Success: streamed {written} bytes");
                }
                "install-commit" => {
                    let done = install(&folder);
                    let _ = fs::remove_dir_all(folder);
                    return report(done, io);
                }
                _ => {
                    fs::remove_dir_all(folder).map_err(|e| words_of(&e))?;
                    say!(io.out, "Success");
                }
            }
        }
        "uninstall" => {
            let package = names.first().ok_or("uninstall needs a package")?;
            if *package == WEBVIEW {
                let (code, why) = kept_webview();
                return report(Err((code.to_string(), why)), io);
            }
            let holders: Vec<Instance> = Instance::all().into_iter().filter(|i| i.apps().iter().any(|a| a == package)).collect();
            let mut done = if holders.is_empty() { Err(("DELETE_FAILED_INTERNAL_ERROR".to_string(), format!("{package} is not installed"))) } else { Ok(()) };
            for instance in holders {
                force_stop(&instance)?;
                done = done.and(instance.uninstall(package).map_err(|(code, why)| (code.to_string(), why)));
            }
            return report(done, io);
        }
        "clear" => {
            let package = names.first().ok_or("clear needs a package")?;
            let holders: Vec<Instance> = Instance::all().into_iter().filter(|i| i.apps().iter().any(|a| a == package)).collect();
            if holders.is_empty() {
                say!(io.out, "Failed");
                return Ok(1);
            }
            for instance in holders {
                force_stop(&instance)?;
                for folder in instance.data(package) {
                    if folder.exists() {
                        fs::remove_dir_all(&folder).map_err(|e| words_of(&e))?;
                    }
                }
            }
            say!(io.out, "Success");
        }
        "grant" | "revoke" => {
            let [package, permission] = names.as_slice() else { return Err(format!("usage: pm {what} PACKAGE PERMISSION")) };
            let instance = instance_of(package).ok_or_else(|| format!("unknown package: {package}"))?;
            if !instance.is_running() {
                return Err(format!("{package} has to be running: CapDroid's engine keeps permissions in the app's process"));
            }
            ask(&instance.name, &format!("{what} {permission}"))?;
        }
        _ => return Err(format!("pm {what} is not supported on CapDroid")),
    }
    Ok(0)
}

// ---- settings --------------------------------------------------------------------------------------------------------------------

/// The lines of a file of java.util.Properties, as Java writes it: one setting per line.
fn read_properties(text: &str) -> BTreeMap<String, String> {
    let mut all = BTreeMap::new();
    for line in text.lines().map(str::trim_start).filter(|l| !l.is_empty() && !l.starts_with(['#', '!'])) {
        let (mut key, mut value, mut in_value) = (String::new(), String::new(), false);
        let mut chars = line.chars();
        while let Some(c) = chars.next() {
            let c = match c {
                '\\' => match chars.next() {
                    Some('t') => '\t',
                    Some('n') => '\n',
                    Some('r') => '\r',
                    Some('f') => '\x0c',
                    Some('u') => u32::from_str_radix(&chars.by_ref().take(4).collect::<String>(), 16).ok().and_then(char::from_u32).unwrap_or('\u{fffd}'),
                    Some(other) => other,
                    None => break,
                },
                '=' | ':' if !in_value => {
                    in_value = true;
                    continue;
                }
                c => c,
            };
            if in_value { value.push(c) } else { key.push(c) }
        }
        all.insert(key, value);
    }
    all
}

fn write_properties(all: &BTreeMap<String, String>) -> String {
    let escape = |text: &str| {
        text.chars()
            .map(|c| match c {
                '\\' | '=' | ':' | '#' | '!' | ' ' => format!("\\{c}"),
                '\n' => "\\n".into(),
                '\r' => "\\r".into(),
                '\t' => "\\t".into(),
                c if c.is_ascii_graphic() => c.into(),
                c => c.encode_utf16(&mut [0; 2]).iter().map(|u| format!("\\u{u:04x}")).collect(),
            })
            .collect::<String>()
    };
    all.iter().map(|(k, v)| format!("{}={}\n", escape(k), escape(v))).collect()
}

fn settings_file(instance: &Instance) -> PathBuf {
    instance.path.join("data/system/settings.properties")
}

/// Every instance has settings of its own. They are read from the front app's, and changed in all that do not run: an app that runs
/// keeps them in memory, so it would neither see a change nor keep it.
fn settings(args: &[&str], io: &mut Io) -> Result<i32, String> {
    let mut args = args;
    if args.first() == Some(&"--user") {
        args = args.get(2..).unwrap_or_default();
    }
    let (what, table, rest) = match args {
        [what, table @ ("system" | "secure" | "global"), rest @ ..] => (*what, *table, rest),
        _ => return Err("usage: settings get|put|delete|list system|secure|global [KEY [VALUE]]".into()),
    };
    let read = |instance: &Instance| read_properties(&fs::read_to_string(settings_file(instance)).unwrap_or_default());
    let shown = Instance::new(&front().unwrap_or_else(|_| "default".into()))?;
    match (what, rest) {
        ("get", [key]) => say!(io.out, "{}", read(&shown).get(&format!("{table}/{key}")).map_or("null", String::as_str)),
        ("list", []) => {
            for (k, v) in read(&shown) {
                if let Some(k) = k.strip_prefix(&format!("{table}/")) {
                    say!(io.out, "{k}={v}");
                }
            }
        }
        ("put", [key, value @ ..]) | ("delete", [key, value @ ..]) if what == "delete" || !value.is_empty() => {
            let value = if what == "put" { value.first() } else { None };
            let key = format!("{table}/{key}");
            let mut running = Vec::new();
            let mut all = Instance::all();
            if !all.iter().any(|i| i.name == "default") {
                all.push(Instance::new("default")?);
            }
            let mut removed = 0;
            for instance in all {
                if instance.is_running() {
                    running.push(instance.name);
                    continue;
                }
                let mut kept = read(&instance);
                match value {
                    Some(v) => drop(kept.insert(key.clone(), v.to_string())),
                    None => removed |= usize::from(kept.remove(&key).is_some()),
                }
                let file = settings_file(&instance);
                fs::create_dir_all(file.parent().ok_or("no folder")?).and_then(|_| fs::write(&file, write_properties(&kept))).map_err(|e| words_of(&e))?;
            }
            if what == "delete" {
                say!(io.out, "Deleted {removed} rows");
            }
            if !running.is_empty() {
                return Err(format!("apps that run keep their settings, so these did not change: {}", running.join(", ")));
            }
        }
        _ => return Err(format!("unsupported: settings {what}")),
    }
    Ok(0)
}

// ---- adb's streams ---------------------------------------------------------------------------------------------------------------

/// Shell protocol: a byte for the kind, four for the length, then as much.
const STDIN: u8 = 0;
const STDOUT: u8 = 1;
const STDERR: u8 = 2;
const EXIT: u8 = 3;
const CLOSE_STDIN: u8 = 4;

struct Framed<R> {
    from: R,
    left: usize,
    closed: bool,
}

impl<R: Read> Read for Framed<R> {
    fn read(&mut self, to: &mut [u8]) -> io::Result<usize> {
        while self.left == 0 && !self.closed {
            let mut head = [0; 5];
            if self.from.read_exact(&mut head).is_err() {
                self.closed = true;
                break;
            }
            let mut size = u32::from_le_bytes([head[1], head[2], head[3], head[4]]) as usize;
            match head[0] {
                STDIN => self.left = size,
                CLOSE_STDIN => self.closed = true,
                _ => {
                    // The window's size, which nothing here cares about
                    let mut skip = [0; 64];
                    while size > 0 {
                        let n = size.min(64);
                        self.from.read_exact(&mut skip[..n])?;
                        size -= n;
                    }
                }
            }
        }
        if self.closed {
            return Ok(0);
        }
        let most = self.left.min(to.len());
        let n = self.from.read(&mut to[..most])?;
        self.left -= n;
        self.closed = n == 0;
        Ok(n)
    }
}

/// Output of one kind, as packets of the shell protocol if there is one, and with a terminal's line ends if there is one.
struct Channel {
    to: Sink,
    kind: Option<u8>,
    terminal: bool,
}

impl Write for Channel {
    fn write(&mut self, data: &[u8]) -> io::Result<usize> {
        for piece in data.chunks(1 << 16) {
            let mut bytes = Vec::with_capacity(piece.len() + 5);
            if self.terminal {
                for &b in piece {
                    if b == b'\n' {
                        bytes.push(b'\r');
                    }
                    bytes.push(b);
                }
            } else {
                bytes.extend(piece);
            }
            if let Some(kind) = self.kind {
                let size = (bytes.len() as u32).to_le_bytes();
                bytes.splice(..0, [kind, size[0], size[1], size[2], size[3]]);
            }
            self.to.write_all(&bytes)?;
        }
        Ok(data.len())
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

/// A shell to type in, at a terminal that shows nothing by itself.
fn typed(shell: &mut Shell, io: &mut Io, mut echo: Sink) {
    let mut input = io.input.clone();
    let (mut line, mut byte) = (Vec::new(), [0]);
    let prompt = |shell: &Shell, echo: &mut Sink| write!(echo, "capdroid:{} $ ", shell.cwd).and_then(|_| echo.flush()).is_ok();
    if !prompt(shell, &mut echo) {
        return;
    }
    while !shell.exited && matches!(input.read(&mut byte), Ok(1)) {
        let done = match byte[0] {
            b'\r' | b'\n' => {
                let _ = echo.write_all(b"\n");
                shell.execute(&String::from_utf8_lossy(&line), io);
                line.clear();
                shell.exited || prompt(shell, &mut echo)
            }
            8 | 127 => {
                if line.pop().is_some() {
                    while line.last().is_some_and(|b| *b >= 0xc0) {
                        line.pop();
                    }
                    let _ = echo.write_all(b"\x08 \x08");
                }
                true
            }
            3 => {
                line.clear();
                echo.write_all(b"^C\n").is_ok() && prompt(shell, &mut echo)
            }
            4 if line.is_empty() => break,
            // Arrows and the like are not supported: their bytes are dropped
            27 => {
                let _ = input.read(&mut byte);
                if byte[0] == b'[' {
                    while matches!(input.read(&mut byte), Ok(1)) && !(0x40..=0x7e).contains(&byte[0]) {}
                }
                true
            }
            b if b >= 32 || b == b'\t' => {
                line.push(b);
                echo.write_all(&[b]).is_ok()
            }
            _ => true,
        };
        if !done || echo.flush().is_err() {
            return;
        }
    }
}

/// Runs what one `shell:` or `exec:` stream asks for.
pub fn serve(command: &str, v2: bool, terminal: bool, input: Box<dyn Read + Send>, output: Box<dyn Write + Send>, gone: Arc<AtomicBool>) {
    let raw = Sink::new(output);
    let channel = |kind: u8| Channel { to: raw.clone(), kind: v2.then_some(kind), terminal };
    let input = if v2 { Source::new(Framed { from: input, left: 0, closed: false }) } else { Source::new(input) };
    // What a command says goes out in large pieces, and at the latest when it ends
    let out = Sink::new(io::BufWriter::with_capacity(1 << 15, channel(STDOUT)));
    let mut io = Io { input, out: out.clone(), err: Sink::new(channel(STDERR)) };
    let mut shell = Shell::new(gone);
    if !command.is_empty() {
        shell.execute(command, &mut io);
    } else if terminal {
        typed(&mut shell, &mut io, out);
    } else {
        let mut input = io.input.clone();
        while !shell.exited {
            let Some(line) = input.line() else { break };
            shell.execute(&line, &mut io);
        }
    }
    if v2 {
        let mut raw = raw.clone();
        let _ = raw.write_all(&[EXIT, 1, 0, 0, 0, shell.status as u8]);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn words(line: &str) -> Vec<String> {
        let shell = Shell::new(Arc::default());
        parse(line).unwrap()[0].1[0].words.iter().flat_map(|w| shell.expand(w)).collect()
    }

    fn run(line: &str) -> (String, i32) {
        let said = Arc::new(Mutex::new(Vec::new()));
        struct Keep(Arc<Mutex<Vec<u8>>>);
        impl Write for Keep {
            fn write(&mut self, data: &[u8]) -> io::Result<usize> {
                self.0.lock().unwrap().extend(data);
                Ok(data.len())
            }
            fn flush(&mut self) -> io::Result<()> {
                Ok(())
            }
        }
        let out = Sink::new(Keep(said.clone()));
        let mut io = Io { input: Source::new(io::empty()), out: out.clone(), err: out };
        let mut shell = Shell::new(Arc::default());
        shell.execute(line, &mut io);
        let text = String::from_utf8(said.lock().unwrap().clone()).unwrap();
        (text, shell.status)
    }

    #[test]
    fn splits_words() {
        assert_eq!(words(r#"echo 'a b' "c \"d\" $HOME" e\ f ''  g#h # no"#), ["echo", "a b", "c \"d\" /", "e f", "", "g#h"]);
        assert_eq!(words("am start -n a.b/.C$D$EXTERNAL_STORAGE"), ["am", "start", "-n", "a.b/.C/sdcard"]);
        assert!(parse("a &").is_err() && parse("a $(b)").is_err() && parse("a 'b").is_err() && parse("| a").is_err());
        let list = parse("a; b && c || d | e 2>/dev/null >f 2>&1;").unwrap();
        assert_eq!(list.iter().map(|l| (l.0, l.1.len())).collect::<Vec<_>>(), [(";", 1), (";", 1), ("&&", 1), ("||", 2)]);
        assert_eq!(list[3].1[1].redirects.iter().map(|r| r.0).collect::<Vec<_>>(), ["2>", ">", "2>&1"]);
        assert_eq!(words("echo a2>x"), ["echo", "a2"]);
    }

    #[test]
    fn runs_lists_and_pipes() {
        assert_eq!(run("false && echo a || echo b; echo $?"), ("b\n0\n".into(), 0));
        assert_eq!(run("echo 'x\ny\nz' | grep -v y | wc -l"), ("2\n".into(), 0));
        assert_eq!(run("nothing 2>/dev/null"), (String::new(), 127));
        assert_eq!(run("exit 3; echo no"), (String::new(), 3));
        assert_eq!(run("A=1; echo ${A}2 -n"), ("12 -n\n".into(), 0));
    }

    #[test]
    fn paths_stay_inside() {
        assert_eq!(normalize("/sdcard", "../../../etc/passwd"), "/etc/passwd");
        assert_eq!(normalize("/", "/storage/emulated/0/a/./b"), "/sdcard/a/b");
        assert_eq!(normalize("/data/user/0/a.b", "."), "/data/data/a.b");
        assert!(place("/etc/passwd").is_err());
    }

    #[test]
    fn matches_like_grep() {
        assert!(matches("mResumed.*Activity", "  mResumedActivity: x", false) && matches("^a.c$", "abc", false) && matches("A", "a", true));
        assert!(!matches("^b", "ab", false) && matches(r"a\.b", "a.b", false) && !matches(r"a\.b", "axb", false));
    }

    #[test]
    fn knows_the_first_activity() {
        let dump = "    * Hist #1: ActivityRecord{a.b/.Two}\n    * Hist #0: ActivityRecord{a.b/.One}\n";
        assert!(began_with(dump, "a.b/a.b.One") && began_with(dump, "a.b/.One") && !began_with(dump, "a.b/.Two"));
    }

    #[test]
    fn properties_survive() {
        let all = read_properties("#now\nglobal/a=1\nsystem/b\\ c=x\\=y\\u00e9\n");
        assert_eq!(all["system/b c"], "x=y\u{e9}");
        assert_eq!(read_properties(&write_properties(&all)), all);
    }
}
