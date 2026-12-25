#!/usr/bin/env python3
"""Tells whether CapDroid works with the newest Android CLI from Google.

    check.py             asks Google for the newest version. If CapDroid was not tested with it, tries a copy of it (and asks first)
    check.py installed   tries a copy of the version on this Mac
    check.py save        notes that CapDroid was tested with the version on this Mac

It works on a copy in a folder in /tmp, with a home folder of its own, and changes neither the installed version nor your phone.
Exits 0 if all is well, 1 if CapDroid needs a look and 2 if it could not be checked.
"""
import os, re, shutil, signal, subprocess, sys, tempfile, urllib.request
from pathlib import Path

import names

ROOT = Path(__file__).resolve().parents[3]
URL = "https://dl.google.com/android/cli/latest/darwin_arm64/"
TERMS = "https://developer.android.com/studio/terms"
SUITES = {"run.sh": "Binder calls between two apps", "apps/run.sh": "screens, sharing, links and broadcasts",
          "life/run.sh": "background, return, process death", "install/run.sh": "four phones, installing and removing apps"}
TESTED = re.compile(r'(?m)^TESTED_CLI = "([\d.]+)"')


class Unchecked(Exception):
    pass


def tested():
    return TESTED.search((ROOT / "capdroid").read_text())[1]


def fetch(name, method="GET"):
    try:
        return urllib.request.urlopen(urllib.request.Request(URL + name, method=method, headers={"User-Agent": "capdroid-check"}), timeout=30)
    except OSError as e:
        raise Unchecked(f"{URL}{name} did not answer: {e}")


def newest():
    with fetch("METADATA") as answer:
        found = re.search(r"(?m)^version=([\d.]+)\s*$", answer.read(10000).decode("utf-8", "replace"))
    if not found:
        raise Unchecked(f"{URL}METADATA does not say a version any more")
    return found[1]


def megabytes(name):
    with fetch(name, "HEAD") as answer:
        return round(int(answer.headers.get("Content-Length") or 0) / 1e6)


def installed():
    return Path(os.environ.get("ANDROID_USER_HOME") or Path.home() / ".android")


def cli(home, *args):
    done = subprocess.run([home / ".android/bin/android-cli", *args], env=environment(home), stdin=subprocess.DEVNULL, capture_output=True, text=True)
    if done.returncode:
        raise Unchecked(f"android {' '.join(args)} failed:\n{(done.stdout + done.stderr).strip()[-2000:]}")
    return done.stdout.strip()


def environment(home):
    """For a program that is to know only the copy."""
    env = {k: v for k, v in os.environ.items() if not k.startswith(("APKBOX_", "DROIDSIM_", "DYLD_", "ANDROID_"))}
    sdk = os.environ.get("ANDROID_HOME") or str(Path.home() / "Library/Android/sdk")
    if "JAVA_HOME" not in env:      # macOS also looks for it in the home folder
        found = subprocess.run(["/usr/libexec/java_home"], capture_output=True, text=True)
        env["JAVA_HOME"] = found.stdout.strip() if found.returncode == 0 else "/Applications/Android Studio.app/Contents/jbr/Contents/Home"
    return {**env, "HOME": str(home), "CFFIXED_USER_HOME": str(home), "PATH": f"{home}/bin:{env['PATH']}", "APKBOX_ANDROID": f"{home}/bin/android",
            "ANDROID_HOME": sdk, "ANDROID_CLI_APKSIM": "1", "ANDROID_ADB_SERVER_PORT": "1"}   # so that no adb of this Mac sees the test phones


def copy(home):
    """The installed version, with what it has downloaded. On APFS a copy takes no room."""
    if not (installed() / "bin/android-cli").is_file():
        raise Unchecked(f"there is no Android CLI in {installed()}")
    for part in ("bin", "cli/bundles", "cli/packs"):
        if (installed() / part).is_dir():
            (home / ".android" / part).parent.mkdir(parents=True, exist_ok=True)
            subprocess.run(["cp", "-Rc", installed() / part, home / ".android" / part], check=True)


def download(home):
    file = home / ".android/bin/android-cli"
    file.parent.mkdir(parents=True)
    with fetch("android-cli") as answer, open(file, "wb") as out:
        shutil.copyfileobj(answer, out)
    file.chmod(0o755)


def pack_of(home):
    """The version of the copy, and the folder of its apksim, which it downloads if it has none."""
    version = cli(home, "--version").split()[-1]
    print(f"apksim: {cli(home, 'apksim', '--', 'version').splitlines()[-1].split(' (')[0]}, of Android CLI {version}")
    pack = home / ".android/cli/packs" / version / "apksim"
    if not pack.is_dir():
        raise Unchecked(f"the CLI no longer keeps apksim in {pack.relative_to(home)}")
    return version, pack / "lib/apksim" if (pack / "lib/apksim").is_dir() else pack


def compare(version, pack):
    """Prints what is missing, and returns how much that is."""
    saved = names.SAVED.read_text().splitlines()
    classes = names.classes_of(pack)
    found = names.changes(classes, pack, saved)
    print(f"FAIL  {len(found)} of the names that CapDroid uses:" if found else f"ok    all {len(saved)} names that CapDroid uses are there")
    for each in found:
        print("     ", each)
    if not found and version == tested() and names.names(classes) != saved:
        print("note  the bridge's source uses other names by now. Run: check.py save")
    return len(found)


def run_suite(suite, home):
    """Whether it passes, and what it said."""
    with subprocess.Popen(["bash", ROOT / "bridge/test" / suite], env=environment(home), stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                          stderr=subprocess.STDOUT, text=True, errors="replace", start_new_session=True) as test:
        try:
            said = test.communicate(timeout=300)[0]
        except subprocess.TimeoutExpired:
            os.killpg(test.pid, signal.SIGKILL)
            said = test.communicate()[0] + "\nit did not end within 5 minutes"
    return test.returncode == 0, said


def run_suites(home):
    """Prints how the tests went, and returns how many failed twice: they wait for things, and a busy Mac can be too slow for them once."""
    failed, logs = 0, Path(tempfile.gettempdir()) / "capdroid-cli-check"
    logs.mkdir(exist_ok=True)
    for suite, about in SUITES.items():
        good, said = run_suite(suite, home)
        again = not good
        if again:
            good, said = run_suite(suite, home)
        log = logs / (suite.replace("/run.sh", "").removesuffix(".sh") + ".txt")
        log.write_text(said)
        failed += not good
        print("ok   " if good else "FAIL ", f"bridge/test/{suite}: {about}" + (", at the second try" if good and again else ""), flush=True)
        if not good:
            lines = said.splitlines()
            told = [line for line in lines if re.search(r"FAIL|FATAL|Error|did not", line)] or lines
            print(*("      " + line[:240] for line in told[:12]), f"      all of it: {log}", sep="\n")
    return failed


def try_copy(prepare):
    for each in ("bridge/bridge.dylib", "bridge/bridge.jar", "launcher.apk", "CapDroid.app/Contents/Resources/bridge/bridge.dylib"):
        if not (ROOT / each).is_file():
            raise Unchecked(f"{each} is missing. Build first: launcher/build.sh, bridge/build.sh and screen/build.sh")
    home = Path(tempfile.mkdtemp(prefix="capdroid-cli.", dir="/tmp"))     # a short path: sockets allow 103 characters
    try:
        (home / "bin").mkdir()
        (home / "bin/android").symlink_to(home / ".android/bin/android-cli")     # no script: macOS would not hand the bridge on through a shell
        prepare(home)
        version, pack = pack_of(home)
        failed = compare(version, pack) + run_suites(home)
    finally:
        subprocess.run(["pkill", "-9", "-f", f"{home}/"])     # what a failed test left behind
        shutil.rmtree(home, ignore_errors=True)
    print(f"CapDroid needs a look before it works with Android CLI {version}." if failed else f"CapDroid works with Android CLI {version}, as far as this check goes.")
    if not failed and version != tested():
        print("Next: run `android update` and all tests in docs/development.md, then check.py save.")
    return 1 if failed else 0


def save():
    versions = [p for p in (installed() / "cli/packs").glob("*/apksim") if p.is_dir()]
    if len(versions) != 1:
        raise Unchecked(f"expected one version in {installed()}/cli/packs, there are {len(versions)}. Start apksim once after an update")
    version, pack = versions[0].parent.name, versions[0] / "lib/apksim"
    lines = names.names(names.classes_of(pack))
    names.SAVED.write_text("\n".join(lines) + "\n")
    program = ROOT / "capdroid"
    program.write_text(TESTED.sub(f'TESTED_CLI = "{version}"', program.read_text()))
    print(f"saved {len(lines)} names of Android CLI {version}. README.md and docs/guide.md also say which version was tested.")
    return 0


def check_newest():
    version, known = newest(), tested()
    if version == known:
        print(f"ok    {version} is still the newest Android CLI, and CapDroid was tested with it")
        return 0
    print(f"NEW   Google has Android CLI {version}. CapDroid was tested with {known}.")
    if (installed() / "cli/packs" / version / "apksim").is_dir():
        print("It is on this Mac already, so this tries a copy of that.")
        return try_copy(copy)
    if not sys.stdin.isatty():
        print("To try it, run bridge/test/cli/check.py in a terminal.")
        return 1
    print(f"To try it, this downloads {megabytes('android-cli') + megabytes('apksim_pack.zip')} MB from {URL} into a folder in /tmp, and deletes it afterwards.\n"
          f"Google's terms apply: {TERMS}")
    if input("Download it? [y/N] ").strip().lower() not in ("y", "yes"):
        print("Nothing was downloaded, and nothing checked.")
        return 2
    return try_copy(download)


def main(args):
    does = {(): check_newest, ("installed",): lambda: try_copy(copy), ("save",): save}.get(tuple(args))
    if not does:
        print(__doc__.strip())
        return 0 if args in (["-h"], ["--help"]) else 2
    try:
        return does()
    except (Unchecked, ValueError) as e:
        print(f"could not check: {e}")
        return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
