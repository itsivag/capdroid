//! Checks the code of installed apps ahead of time, as Android does when it installs one. Without that, each start of an app checks the
//! code of every class that it uses again, and unpacks all of it into memory of its own. It is only checked, not compiled: that starts
//! apps as fast, and the machine code of a large app takes half a gigabyte.
//!
//!     PACKAGE-XYZ/oat/arm64/base.odex, .vdex      what Android's runtime looks for beside an APK
//!     PACKAGE-XYZ/prepared                        for which engine: the result belongs to its boot image
//!
//! Nothing depends on it. An app whose code could not be prepared runs as before.

use crate::{BOOT, environment, home, store::Instance, zip::Zip};
use std::{
    env, fs, io,
    os::unix::process::CommandExt,
    path::{Path, PathBuf},
    process::{Command, Stdio},
    time::{Duration, UNIX_EPOCH},
};

/// Nobody works on one app for so long. What is older was left behind.
const LONGEST: Duration = Duration::from_secs(600);

fn stamp(home: &Path) -> io::Result<String> {
    let image = fs::metadata(home.join("boot/arm64/boot.oat"))?;
    let changed = image.modified()?.duration_since(UNIX_EPOCH).unwrap_or_default();
    Ok(format!("{} {:x}", image.len(), changed.as_nanos()))
}

/// The folders of the apps whose code is not prepared for this engine. Side processes see those of another instance through links: that
/// one prepares them.
fn missing(instance: &Instance, stamp: &str) -> Vec<PathBuf> {
    if instance.path.join("data/app").is_symlink() {
        return Vec::new();
    }
    let apps = instance.apps().into_iter().map(|name| instance.app(&name));
    apps.filter(|folder| !folder.is_symlink() && fs::read_to_string(folder.join("prepared")).ok().as_deref() != Some(stamp)).collect()
}

/// Prepares one app that was just installed, and waits for it.
pub fn now(instance: &Instance, package: &str) {
    let done = home().and_then(|home| {
        let stamp = stamp(&home).map_err(|e| e.to_string())?;
        let folder = instance.app(package);
        if missing(instance, &stamp).contains(&folder) { one(&home, &folder, &stamp) } else { Ok(()) }
    });
    if let Err(why) = done {
        eprintln!("capdroid-engine: the code of {package} is not prepared: {why}");
    }
}

/// Lets a process of its own prepare what is missing, while the app starts: what an earlier engine has installed, or prepared.
pub fn later(instance: &Instance, home: &Path) {
    if stamp(home).is_ok_and(|stamp| !missing(instance, &stamp).is_empty()) {
        // It starts another one and ends, so that the app is not the parent of a process that it does not know
        let _ = command(&instance.name).and_then(|mut c| c.status());
    }
}

fn command(instance: &str) -> io::Result<Command> {
    let mut command = Command::new(env::current_exe()?);
    command.args(["__prepare", instance]).env_remove("DYLD_INSERT_LIBRARIES");
    command.stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null()).process_group(0);
    Ok(command)
}

/// What `later` starts: first without, then with `go`.
pub fn main(name: &str, go: bool) -> Result<u8, String> {
    if !go {
        command(name).and_then(|mut c| c.arg("go").spawn()).map_err(|e| e.to_string())?;
        return Ok(0);
    }
    unsafe extern "C" {
        fn setpriority(which: i32, who: u32, priority: i32) -> i32;
    }
    // SAFETY: it only changes how this process is scheduled: PRIO_DARWIN_PROCESS, itself, PRIO_DARWIN_BG. Its children get the same.
    unsafe { setpriority(4, 0, 0x1000) };
    let (home, instance) = (home()?, Instance::new(name)?);
    let stamp = stamp(&home).map_err(|e| e.to_string())?;
    for folder in missing(&instance, &stamp) {
        one(&home, &folder, &stamp)?;
    }
    Ok(0)
}

fn one(home: &Path, folder: &Path, stamp: &str) -> Result<(), String> {
    let name = folder.file_name().unwrap_or_default().to_string_lossy();
    // Beside the app: whoever removes the app meanwhile must not find new files in its folder
    let work = folder.with_file_name(format!(".oat-{name}"));
    if fs::metadata(&work).and_then(|m| m.modified()).is_ok_and(|t| t.elapsed().unwrap_or_default() > LONGEST) {
        let _ = fs::remove_dir_all(&work);
    }
    match fs::create_dir(&work) {
        Err(e) if e.kind() == io::ErrorKind::AlreadyExists => return Ok(()),     // somebody else is at it
        other => other.map_err(|e| e.to_string())?,
    }
    let done = compile(home, folder, &work).and_then(|()| {
        let _ = fs::remove_dir_all(folder.join("oat"));
        fs::rename(work.join("oat"), folder.join("oat")).map_err(|e| e.to_string())
    });
    let _ = fs::remove_dir_all(&work);
    // Also if it failed, as it would fail again. Without the folder, the app was removed.
    if folder.join("base.apk").is_file() {
        fs::write(folder.join("prepared"), stamp).map_err(|e| e.to_string())?;
    }
    done
}

fn compile(home: &Path, folder: &Path, work: &Path) -> Result<(), String> {
    let text = |e: io::Error| e.to_string();
    let to = work.join("oat/arm64");
    fs::create_dir_all(&to).map_err(text)?;
    let mut apks: Vec<String> = fs::read_dir(folder).map_err(text)?.flatten().filter_map(|e| e.file_name().into_string().ok()).collect();
    apks.retain(|n| n.starts_with("split_") && n.ends_with(".apk"));
    apks.sort();
    apks.insert(0, "base.apk".into());
    let boot = BOOT.map(|n| home.join("framework").join(format!("{n}.jar")).display().to_string()).join(":");
    let mut before: Vec<String> = Vec::new();
    for apk in apks {
        let file = folder.join(&apk);
        if !Zip::open(&file).is_ok_and(|z| z.entries.contains_key("classes.dex")) {
            continue;
        }
        let odex = to.join(&apk).with_extension("odex");
        let mut run = Command::new(home.join("bin/dex2oat"));
        for option in ["-Xms64m", "-Xmx512m", "-Xnorelocate", &format!("-Xbootclasspath:{boot}"), &format!("-Xbootclasspath-locations:{boot}")] {
            run.args(["--runtime-arg", option]);
        }
        run.arg(format!("--boot-image={}", home.join("boot/boot.art").display()))
            .arg(format!("--dex-file={}", file.display()))
            .arg(format!("--dex-location={apk}"))       // without its folder, as side processes have some apps elsewhere
            .arg(format!("--oat-file={}", odex.display()))
            .arg(format!("--class-loader-context=PCL[{}]", before.join(":")))
            .arg(format!("--classpath-dir={}", folder.display()))
            .args(["--instruction-set=arm64", "--instruction-set-variant=cortex-a76", "--compiler-filter=verify", "--no-watch-dog", "-j4"]);
        run.envs(environment(home, work)).env("TMPDIR", work).env("ANDROID_LOG_TAGS", "*:e").env("DYLD_INSERT_LIBRARIES", home.join("lib/libpaths.dylib"));
        let done = run.stdin(Stdio::null()).output().map_err(text)?;
        if !done.status.success() {
            let said = String::from_utf8_lossy(&done.stderr);
            return Err(format!("{apk}: dex2oat ended with {}: {}", done.status, said.lines().next().unwrap_or_default()));
        }
        before.push(apk);
    }
    Ok(())
}
