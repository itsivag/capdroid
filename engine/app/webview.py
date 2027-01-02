#!/usr/bin/env python3
"""The WebView that every engine carries: the public AOSP prebuilt of Chromium's com.android.webview for arm64.

    webview.py BUILD        makes sure BUILD/webview/webview.apk is there, and fetches it if it is not"""
import hashlib
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

SOURCE = "https://android.googlesource.com/platform/external/chromium-webview"
COMMIT = "04e0e02c9aac0d05b99d2c20c19b74b5b3577728"  # android17-release
VERSION = "145.0.7632.218"
PLACE = f"{VERSION}/arm64/webview.apk"
SHA256 = "15061a7c42ec4a84aedf8c091b9bb6b9ef32b2dab3b2e95ef3282f366681753b"


def digest(file):
    found = hashlib.sha256()
    with open(file, "rb") as read:
        while chunk := read.read(1 << 20):
            found.update(chunk)
    return found.hexdigest()


def right(file):
    return file.is_file() and digest(file) == SHA256


def git(folder, *args, into=subprocess.DEVNULL):
    done = subprocess.run(["git", "-C", str(folder), *args], stdout=into, stderr=subprocess.PIPE)
    if done.returncode:
        raise SystemExit(f"webview.py: cannot fetch WebView {VERSION} from {SOURCE}: {done.stderr.decode(errors='replace').strip()}")


def ensure(build):
    """BUILD/webview/webview.apk, the pinned one."""
    build = Path(build)
    target = build / "webview/webview.apk"
    if right(target):
        return target
    target.parent.mkdir(parents=True, exist_ok=True)
    new = target.with_name("webview.apk.new")
    local = build / "src/external/chromium-webview" / PLACE
    try:
        if right(local):
            shutil.copyfile(local, new)
        else:
            print(f"fetching WebView {VERSION}", file=sys.stderr)
            with tempfile.TemporaryDirectory(prefix="fetch-", dir=target.parent) as work:
                git(work, "init", "-q")
                git(work, "remote", "add", "source", SOURCE)
                git(work, "fetch", "-q", "--depth", "1", "--filter=blob:none", "source", COMMIT)
                with open(new, "wb") as out:
                    git(work, "cat-file", "blob", f"{COMMIT}:{PLACE}", into=out)
        if not right(new):
            raise SystemExit(f"webview.py: the WebView from {SOURCE} does not have the expected checksum {SHA256}")
        new.replace(target)
    finally:
        new.unlink(missing_ok=True)
    return target


if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit("usage: webview.py BUILD")
    print(ensure(Path(sys.argv[1]).resolve()))
