use std::{
    fs,
    io::{BufRead, BufReader, Write},
    os::unix::net::UnixListener,
    path::PathBuf,
    process::{Command, Output},
    thread,
};

struct Phone(PathBuf);

impl Phone {
    fn new(name: &str) -> Phone {
        // Short, because the path of a socket has room for 103 characters only
        let root = PathBuf::from(format!("/tmp/cde-{name}-{}", std::process::id()));
        let _ = fs::remove_dir_all(&root);
        fs::create_dir_all(&root).unwrap();
        Phone(root)
    }

    fn engine(&self, args: &[&str]) -> Output {
        Command::new(env!("CARGO_BIN_EXE_capdroid-engine")).args(args).env("DROIDSIM_ROOT", &self.0).output().unwrap()
    }

    fn says(&self, args: &[&str]) -> (Option<i32>, String, String) {
        let out = self.engine(args);
        (out.status.code(), String::from_utf8(out.stdout).unwrap(), String::from_utf8(out.stderr).unwrap())
    }
}

impl Drop for Phone {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

#[test]
fn version_is_ours() {
    let (code, out, err) = Phone::new("v").says(&["version"]);
    assert_eq!((code, out.as_str(), err.as_str()), (Some(0), "capdroid-engine 0.1.0\n", ""));
}

#[test]
fn what_it_cannot_do_fails_honestly() {
    let phone = Phone::new("u");
    for args in [&["fly"][..], &["version", "extra"], &[], &["run", "com.example.none"], &["ctl", "a", "ping"], &["run", "--fly", "x.y"], &["path", "../up"]] {
        let (code, out, err) = phone.says(args);
        assert_eq!((code, out.as_str()), (Some(2), ""), "{args:?}");
        assert!(err.starts_with("capdroid-engine: "), "{args:?}: {err}");
    }
}

#[test]
fn a_file_that_is_no_app_is_not_installed() {
    let phone = Phone::new("i");
    let file = phone.0.join("no.apk");
    fs::write(&file, "nothing").unwrap();
    let (code, _, err) = phone.says(&["install", "--instance", "a", file.to_str().unwrap()]);
    assert_eq!(code, Some(1));
    assert!(err.starts_with("Failure [INSTALL_PARSE_FAILED_NOT_APK: "), "{err}");
    assert_eq!(phone.says(&["instances"]).1, "");
}

#[test]
fn a_profile_is_json() {
    let (code, out, _) = Phone::new("p").says(&["profiles", "phone"]);
    assert_eq!(code, Some(0));
    assert!(out.contains("\"densityDpi\": 420") && out.starts_with('{') && out.ends_with("}\n"));
}

#[test]
fn a_command_reaches_the_app_and_its_answer_comes_back() {
    let phone = Phone::new("c");
    fs::create_dir_all(phone.0.join("run/a")).unwrap();
    let server = UnixListener::bind(phone.0.join("run/a/control.sock")).unwrap();
    let app = thread::spawn(move || {
        let mut heard = Vec::new();
        for answer in ["OK 4\npong", "ERR no window\n", "OK 0\n"] {
            let (mut one, _) = server.accept().unwrap();
            let mut line = String::new();
            BufReader::new(one.try_clone().unwrap()).read_line(&mut line).unwrap();
            heard.push(line);
            one.write_all(answer.as_bytes()).unwrap();
        }
        heard
    });
    assert_eq!(phone.says(&["ctl", "a", "ping"]), (Some(0), "pong\n".into(), "".into()));
    assert_eq!(phone.says(&["input", "--instance", "a", "tap", "1", "2"]), (Some(2), "".into(), "capdroid-engine: no window\n".into()));
    assert_eq!(phone.says(&["input", "--instance", "a", "text", "say \"hi\""]).0, Some(0));
    assert_eq!(app.join().unwrap(), ["ping\n", "input tap 1 2\n", "input text \"say \\\"hi\\\"\"\n"]);
}

#[test]
fn webview_cannot_be_uninstalled() {
    let phone = Phone::new("w");
    let webview = phone.0.join("run/a/data/app/com.android.webview-1");
    fs::create_dir_all(&webview).unwrap();
    fs::write(webview.join("base.apk"), "webview").unwrap();
    let (code, out, err) = phone.says(&["uninstall", "--instance", "a", "com.android.webview"]);
    assert_eq!((code, out.as_str()), (Some(1), ""));
    assert!(err.starts_with("Failure [DELETE_FAILED_INTERNAL_ERROR: com.android.webview belongs to the phone itself"), "{err}");
    assert!(webview.join("base.apk").is_file());
}

#[test]
fn apps_do_not_start_without_webview() {
    let phone = Phone::new("m");
    let app = phone.0.join("run/a/data/app/org.example-1");
    fs::create_dir_all(&app).unwrap();
    fs::write(app.join("base.apk"), "app").unwrap();
    let home = phone.0.join("home");
    fs::create_dir_all(&home).unwrap();
    let out = Command::new(env!("CARGO_BIN_EXE_capdroid-engine"))
        .args(["run", "org.example", "--instance", "a", "--headless"])
        .env("DROIDSIM_ROOT", &phone.0)
        .env("CAPDROID_ENGINE_HOME", &home)
        .output()
        .unwrap();
    assert_eq!(out.status.code(), Some(2));
    assert!(String::from_utf8(out.stderr).unwrap().contains("the engine's WebView is missing"));
}
