//! capdroid-engine: runs Android apps as macOS processes. This is the command that people and CapDroid use. It installs apps, turns
//! into the process of an app, and talks to apps that run. `engine/docs/engine-contract.md` says what CapDroid expects of it.

mod adbd;
mod adbshell;
mod apk;
mod logcat;
mod prepare;
mod store;
mod zip;

use std::{
    env, fs,
    io::{self, BufRead, BufReader, Read, Write},
    os::unix::{net::UnixStream, process::CommandExt},
    path::{Path, PathBuf},
    process::{Command, ExitCode},
    time::Duration,
};
use store::Instance;

const COULD_NOT_START: u8 = 2;

/// The jars that every app sees, in the order in which Android looks through them
const BOOT: [&str; 8] = ["core-oj", "core-libart", "okhttp", "bouncycastle", "apache-xml", "core-icu4j", "framework", "framework-modules"];

fn main() -> ExitCode {
    let args: Vec<String> = env::args_os().skip(1).map(|a| a.to_string_lossy().into_owned()).collect();
    let all: Vec<&str> = args.iter().map(String::as_str).collect();
    let done = match all.split_first() {
        Some((&"version", [])) => {
            println!("capdroid-engine {}", env!("CARGO_PKG_VERSION"));
            Ok(0)
        }
        Some((&"profiles", rest)) => profiles(rest),
        Some((&"instances", [])) => {
            for i in Instance::all() {
                println!("{} {} {}", i.name, if i.is_running() { "running" } else { "stopped" }, i.apps().join(","));
            }
            Ok(0)
        }
        Some((&"install", rest)) => install(rest),
        Some((&"uninstall", rest)) => uninstall(rest),
        Some((&"path", [name])) => Instance::new(name).map(|i| {
            println!("{}", i.path.display());
            0
        }),
        Some((&"reset", [name])) => reset(name),
        Some((&"run", rest)) => run(rest),
        Some((&"ctl", [name, rest @ ..])) if !rest.is_empty() => ctl(name, &rest.join(" ")),
        Some((&"input", rest)) => input(rest),
        Some((&"screenshot", [name, file])) => screenshot(name, file),
        Some((&"dumpsys", rest)) => with_instance(rest, |name, rest| ctl(name, &format!("dumpsys {}", rest.join(" ")))),
        Some((&"adbd", rest)) => adbd::main(rest),
        Some((&"logcat", rest)) => logcat::main(rest),
        Some((&"__prepare", [name, go @ ..])) => prepare::main(name, !go.is_empty()),
        Some((&"__log", [file, pid])) => {
            logcat::tee(file, pid);
            Ok(0)
        }
        Some((&("help" | "--help"), [])) => {
            println!("{HELP}");
            Ok(0)
        }
        Some((first, _)) if first.ends_with(".apk") => run(&all),
        Some((other, _)) => Err(format!("unsupported command: {other}")),
        None => Err("unsupported without a command".into()),
    };
    match done {
        Ok(code) => ExitCode::from(code),
        Err(why) => {
            eprintln!("capdroid-engine: {why}");
            ExitCode::from(COULD_NOT_START)
        }
    }
}

type Done = Result<u8, String>;

const HELP: &str = "capdroid-engine runs Android apps as macOS processes.

  run APK|PACKAGE [--instance NAME] [--profile NAME] [--headless] [--fresh] [--no-activity] [--timeout S] [-- INTENT]
  install --instance NAME APK|FOLDER      uninstall --instance NAME PACKAGE
  instances    path NAME    reset NAME    profiles [NAME]    version
  ctl NAME COMMAND                        input --instance NAME tap|swipe|text|key ...
  screenshot NAME FILE                    dumpsys --instance NAME SERVICE
  logcat [--instance NAME] [-t N] [-f] FILTERS...     without --instance, of all instances; -f follows
  adbd --port PORT [--headless] [--no-register]      adb on 127.0.0.1: then `adb connect 127.0.0.1:PORT`";

fn text(e: impl std::fmt::Display) -> String {
    e.to_string()
}

/// Takes `--instance NAME` out of the arguments.
fn with_instance(args: &[&str], then: impl FnOnce(&str, &[&str]) -> Done) -> Done {
    let at = args.iter().position(|a| *a == "--instance").ok_or("--instance NAME is missing")?;
    let name = args.get(at + 1).ok_or("--instance needs a name")?;
    let rest: Vec<&str> = args[..at].iter().chain(&args[at + 2..]).copied().collect();
    then(name, &rest)
}

fn install(args: &[&str]) -> Done {
    with_instance(args, |name, rest| {
        let [from] = rest else { return Err("install needs one APK, or one folder with all parts of an app".into()) };
        match Instance::new(name)?.install(Path::new(from)) {
            Ok(app) => {
                prepare::now(&Instance::new(name)?, &app.package);
                println!("Success: {} {}", app.package, app.version);
                Ok(0)
            }
            Err((code, why)) => {
                eprintln!("Failure [{code}: {why}]");
                Ok(1)
            }
        }
    })
}

fn uninstall(args: &[&str]) -> Done {
    with_instance(args, |name, rest| {
        let [package] = rest else { return Err("uninstall needs the name of one app".into()) };
        match Instance::new(name)?.uninstall(package) {
            Ok(()) => {
                println!("Success");
                Ok(0)
            }
            Err((code, why)) => {
                eprintln!("Failure [{code}: {why}]");
                Ok(1)
            }
        }
    })
}

fn reset(name: &str) -> Done {
    let instance = Instance::new(name)?;
    let Some(_held) = instance.lock().map_err(text)? else { return Err(format!("{name} is running")) };
    instance.reset().map_err(text)?;
    Ok(0)
}

// ---- profiles --------------------------------------------------------------------------------------------------------------------

fn profile(name: &str) -> Option<String> {
    let (what, width, height, density, night) = match name {
        "phone" => ("a phone", 1080, 2400, 420, false),
        "phone-dark" => ("a phone at night", 1080, 2400, 420, true),
        "small" => ("a small phone", 720, 1280, 320, false),
        "tablet" => ("a tablet", 2560, 1600, 320, false),
        _ => return None,
    };
    Some(format!(
        "{{\n  \"name\": \"{name}\",\n  \"description\": \"{what}\",\n  \"width\": {width},\n  \"height\": {height},\n  \"densityDpi\": {density},\n  \
         \"systemBars\": false,\n  \"statusBarHeight\": 24,\n  \"navigationBarHeight\": 24,\n  \"apiLevel\": {},\n  \"night\": {night},\n  \
         \"fontScale\": 1.0,\n  \"refreshRate\": 60\n}}",
        store::SDK
    ))
}

fn profiles(args: &[&str]) -> Done {
    match args {
        [] => println!("phone\nphone-dark\nsmall\ntablet"),
        [name] => println!("{}", profile(name).ok_or_else(|| format!("there is no profile {name}"))?),
        _ => return Err("profiles takes one name".into()),
    }
    Ok(0)
}

// ---- running ---------------------------------------------------------------------------------------------------------------------

/// The folder with the runtime: bin, lib, framework, boot and system
fn home() -> Result<PathBuf, String> {
    if let Some(home) = env::var_os("CAPDROID_ENGINE_HOME") {
        return Ok(home.into());
    }
    let program = env::current_exe().and_then(|p| p.canonicalize()).map_err(text)?;
    let home = program.parent().and_then(Path::parent).ok_or("the engine is in no folder")?;
    if !home.join("framework/core-oj.jar").is_file() {
        return Err(format!("the Android runtime is not in {}", home.display()));
    }
    Ok(home.into())
}

fn run(args: &[&str]) -> Done {
    let (mut what, mut name, mut look, mut options, mut start) = (None, None, "phone", Vec::new(), &[][..]);
    let mut fresh = false;
    let mut words = args.iter();
    loop {
        let rest = words.as_slice();
        let Some(word) = words.next() else { break };
        let mut value = || words.next().copied().ok_or_else(|| format!("{word} needs a value"));
        match *word {
            "--instance" => name = Some(value()?),
            "--profile" => look = value()?,
            "--timeout" => options.push(format!("timeout={}", value()?)),
            "--audio" => options.push(format!("audio={}", value()?)),
            "--activity" => options.push(format!("activity={}", value()?)),
            "--deny-permissions" => options.push("deny=*".into()),
            w if w.starts_with("--deny-permissions=") => options.push(format!("deny={}", &w[19..])),
            "--fresh" => fresh = true,
            "--headless" => {}
            "--no-activity" => options.push("quiet=yes".into()),
            "--boot-broadcasts" => options.push("boot=yes".into()),
            "--no-register" => {}
            "--debug" => options.push("debug=yes".into()),
            "--" => {
                start = words.as_slice();
                break;
            }
            // The words of an intent, as `am` takes them
            w if what.is_some() && (w.starts_with("--e") || w.starts_with('-') && w.len() == 2) => {
                start = rest;
                break;
            }
            w if w.starts_with('-') => return Err(format!("unsupported option: {w}")),
            w if what.is_none() => what = Some(w),
            w => return Err(format!("unexpected {w}")),
        }
    }
    let what = what.ok_or("run needs an APK or the name of an app")?;
    let from = Path::new(what);
    let package = if from.exists() {
        let file = if from.is_dir() { from.join("base.apk") } else { from.into() };
        apk::read(&file).map_err(|(code, why)| format!("{code}: {why}"))?.0.package
    } else {
        what.to_string()
    };
    let instance = Instance::new(name.unwrap_or(&package))?;
    let Some(held) = instance.lock().map_err(text)? else { return Err(format!("{} is running already", instance.name)) };
    if fresh {
        instance.reset().map_err(text)?;
    }
    if from.exists() {
        instance.install(from).map_err(|(code, why)| format!("{code}: {why}"))?;
    }
    if !apk::valid_name(&package) || !instance.app(&package).join("base.apk").is_file() {
        return Err(format!("{package} is not installed in {}", instance.name));
    }

    let home = home()?;
    instance.ensure_webview(&home.join("webview/webview.apk"))?;
    let gboard = home.join("gboard/gboard.apk");
    if gboard.is_file() {
        instance.ensure_gboard(&gboard)?;
    }
    prepare::later(&instance, &home);
    let kept = instance.path.join("profile.json");
    let mut device = PathBuf::from(look);
    if device.is_file() {
        if device != kept {
            fs::copy(&device, &kept).map_err(text)?;
        }
        device = kept;
    } else {
        device = kept;
        fs::write(&device, profile(look).ok_or_else(|| format!("there is no profile {look}"))?).map_err(text)?;
    }
    for folder in ["data/system", "data/data", "data/user_de/0", "sdcard", "data/dalvik-cache/arm64", "tmp"] {
        fs::create_dir_all(instance.path.join(folder)).map_err(text)?;
    }
    let jar = |n: &str| home.join("framework").join(format!("{n}.jar")).display().to_string();
    let boot = BOOT.map(jar).join(":");
    // As Android's zygote does: the code of a debuggable app is compiled so that a debugger can stop anywhere in it
    let debuggable = apk::read(&instance.app(&package).join("base.apk")).is_ok_and(|a| a.0.debuggable);
    let mut vm = Command::new(home.join("bin/dalvikvm"));
    vm.args([format!("-Xbootclasspath:{boot}"), format!("-Xbootclasspath-locations:{boot}")])
        .arg(format!("-Ximage:{}", home.join("boot/boot.art").display()))
        .args(["-Xmx512m", "-Xms8m", "-XX:HeapGrowthLimit=256m", "-Xusejit:true"])
        // The boot image stays where it was made for. Elsewhere, each process would correct all addresses in it, in 40 MB of its own.
        .arg("-Xnorelocate")
        .args(if debuggable { &["-Xcompiler-option", "--debuggable"][..] } else { &[] })
        .args(env::var("CAPDROID_VM").iter().flat_map(|v| v.split_whitespace()))
        .args(["-cp", &jar("capdroid-engine"), "capdroid.engine.Main"])
        .args([format!("root={}", instance.path.display()), format!("app={package}"), format!("socket={}", control_socket(&instance.path).display()), format!("profile={}", device.display())])
        .arg(format!("framework={}", home.join("framework/framework-res.apk").display()))
        .args(options)
        .args(start.iter().map(|a| format!("start={a}")));
    // The first line of each log, before anything can go wrong
    println!("{}", first_line(&package, &fs::read_to_string(&device).map_err(text)?, &device));
    let data = instance.path.join("data");
    vm.envs(environment(&home, &data));
    for (key, path) in [
        ("ANDROID_STORAGE", instance.path.join("sdcard")),
        ("EXTERNAL_STORAGE", instance.path.join("sdcard")),
        ("TMPDIR", instance.path.join("tmp")),
        ("HOME", data.clone()),     // not the one on the Mac, which is none of the app's business
    ] {
        vm.env(key, path);
    }
    // First of all: it says where /system is
    let mut libraries = home.join("lib/libpaths.dylib").into_os_string();
    if let Some(more) = env::var_os("DYLD_INSERT_LIBRARIES") {
        libraries.push(":");
        libraries.push(more);
    }
    vm.env("DYLD_INSERT_LIBRARIES", libraries);
    // Or macOS keeps every large piece of memory that was freed, some whole screens, for as long as the app runs
    if env::var_os("MallocLargeCache").is_none() {
        vm.env("MallocLargeCache", "0");
    }
    vm.env("BOOTCLASSPATH", &boot).env("DEX2OATBOOTCLASSPATH", &boot);
    logcat::capture(&instance, &mut vm).map_err(|e| format!("cannot keep the log: {e}"))?;
    // Who holds the lock, for `ps` and `pidof` of adb
    held.set_len(0).and_then(|_| (&held).write_all(format!("{} {package}\n", std::process::id()).as_bytes())).map_err(text)?;
    // The lock has to stay with the process for as long as the app runs
    keep_open(&held)?;
    Err(format!("cannot start {}: {}", home.join("bin/dalvikvm").display(), vm.exec()))
}

/// Where Android's runtime finds its own files, and where it may write
fn environment(home: &Path, data: &Path) -> [(&'static str, PathBuf); 5] {
    [
        ("ANDROID_ROOT", home.join("system")),
        ("ANDROID_ART_ROOT", home.join("art")),
        ("ANDROID_I18N_ROOT", home.join("i18n")),
        ("ANDROID_TZDATA_ROOT", home.join("tzdata")),
        ("ANDROID_DATA", data.into()),
    ]
}

fn first_line(package: &str, profile: &str, file: &Path) -> String {
    let value = |key: &str| Some(profile.split_once(&format!("\"{key}\""))?.1.split_once(':')?.1.split([',', '}']).next()?.trim().trim_matches('"').to_string());
    let number = |key: &str| value(key).and_then(|v| v.parse::<i64>().ok()).unwrap_or(0);
    let (width, height, density) = (number("width"), number("height"), number("densityDpi").max(1));
    let name = value("name").unwrap_or_else(|| file.file_stem().unwrap_or_default().to_string_lossy().into_owned());
    format!(
        "droidsim: {package}: profile {name}: {width}x{height} @{density}dpi ({}x{} dp), {}, {}, API {}; headless",
        width * 160 / density, height * 160 / density, value("locale").unwrap_or_else(|| "en-US".into()),
        if value("night").as_deref() == Some("true") { "dark" } else { "light" }, store::SDK
    )
}

fn keep_open(file: &fs::File) -> Result<(), String> {
    use std::os::fd::AsRawFd;
    unsafe extern "C" {
        fn fcntl(fd: i32, what: i32, ...) -> i32;
    }
    // SAFETY: the descriptor belongs to `file`; 2 is F_SETFD, and 0 takes FD_CLOEXEC away
    if unsafe { fcntl(file.as_raw_fd(), 2, 0) } == 0 { Ok(()) } else { Err(text(io::Error::last_os_error())) }
}

// ---- talking to an app that runs ---------------------------------------------------------------------------------------------------

/// Where an instance answers. The name of a socket has room for 103 bytes only, so a long one gets a short stand-in.
fn control_socket(instance: &Path) -> PathBuf {
    let path = instance.join("control.sock");
    if path.as_os_str().len() < 104 {
        return path;
    }
    let mut hash = std::collections::hash_map::DefaultHasher::new();
    std::hash::Hash::hash(path.as_os_str(), &mut hash);
    unsafe extern "C" {
        fn getuid() -> u32;
    }
    // SAFETY: it only answers
    let folder = PathBuf::from(format!("/tmp/capdroid-{}", unsafe { getuid() }));
    let _ = std::os::unix::fs::DirBuilderExt::mode(&mut fs::DirBuilder::new(), 0o700).create(&folder);
    folder.join(format!("{:016x}.sock", std::hash::Hasher::finish(&hash)))
}

/// Sends one line. "OK LENGTH" and as many bytes come back, or "ERR" and why.
fn ask(name: &str, line: &str) -> Result<Vec<u8>, String> {
    let path = control_socket(&Instance::new(name)?.path);
    let mut socket = UnixStream::connect(&path).map_err(|_| format!("{name} is not running"))?;
    socket.set_read_timeout(Some(Duration::from_secs(30))).map_err(text)?;
    if line.contains('\n') {
        return Err("a command is one line".into());
    }
    socket.write_all(format!("{line}\n").as_bytes()).map_err(text)?;
    let mut answer = BufReader::new(socket);
    let mut head = String::new();
    answer.by_ref().take(4096).read_line(&mut head).map_err(|e| format!("{name} did not answer: {e}"))?;
    let len = match head.trim_end().split_once(' ') {
        Some(("OK", len)) => len.parse::<usize>().ok().filter(|l| *l <= 256 << 20).ok_or("a damaged answer")?,
        Some(("ERR", why)) => return Err(why.into()),
        _ => return Err(format!("{name} ended")),
    };
    let mut bytes = vec![0; len];
    answer.read_exact(&mut bytes).map_err(|e| format!("{name} did not answer: {e}"))?;
    Ok(bytes)
}

fn ctl(name: &str, line: &str) -> Done {
    let mut answer = ask(name, line)?;
    if !answer.is_empty() && !answer.ends_with(b"\n") {
        answer.push(b'\n');
    }
    io::stdout().write_all(&answer).map_err(text)?;
    Ok(0)
}

fn input(args: &[&str]) -> Done {
    with_instance(args, |name, rest| match rest {
        ["text", words @ ..] => ctl(name, &format!("input text {}", json(&words.join(" ")))),
        [] => Err("input needs what to do: tap, swipe, text or key".into()),
        _ => ctl(name, &format!("input {}", rest.join(" "))),
    })
}

fn json(text: &str) -> String {
    let mut out = String::from("\"");
    for c in text.chars() {
        match c {
            '"' | '\\' => out.extend(['\\', c]),
            c if (c as u32) < 32 => out += &format!("\\u{:04x}", c as u32),
            c => out.push(c),
        }
    }
    out + "\""
}

fn screenshot(name: &str, file: &str) -> Done {
    fs::write(file, ask(name, "screenshot")?).map_err(|e| format!("{file}: {e}"))?;
    Ok(0)
}
