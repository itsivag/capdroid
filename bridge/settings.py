"""What the Settings app on the phone shows and changes, on capdroid's side. The app itself is in launcher/settings.

It asks at apkbox.sock like all apps (see switchboard.py). Every request has "for": its own instance.

    {"settings": true}                  how everything is now: see state()
    {"set": ACTION, "id": …, "more": …} what the launcher logs for the same: SET_DARK, SET_SIZE, SET_VOLUME, SET_LANGUAGE, SET_TEXT_SIZE, SET_LOCATION
    {"fingerprint": true or false}      whether the phone has a sensor, from the next start of each app on
    {"gboard": true or false}           whether Gboard is the on-screen keyboard, from the next start of each app on
    {"permit": ID, "permission": NAME, "state": STATE}  a permission, as permissions.py keeps it, or another choice: see Permits.java
    {"stop": ID}                        force stop
    {"clear": ID, "what": "data" or "cache"}    what the app has stored
    {"sizes": ID}                       how much that is, in bytes -> "app", "data", "cache"
"""
import hashlib
import os
import shutil
from pathlib import Path

PACKAGE = "dev.apkbox.settings"
KEY = f"{PACKAGE}/{PACKAGE}"
SET = ("SET_DARK", "SET_SIZE", "SET_VOLUME", "SET_LANGUAGE", "SET_TEXT_SIZE", "SET_LOCATION")
STATES = ("granted", "denied", "ask")


class Settings:
    """home: the open phone. installed() -> its apps. read_config() -> what the user has set."""

    def __init__(self, home, installed, read_config, save_config, sandboxes):
        self.home, self.installed, self.read_config, self.save_config, self.sandboxes = home, installed, read_config, save_config, Path(sandboxes)

    def add(self, apk, apksim):
        """Install the app, or the one that came with this capdroid."""
        noted, sum = self.home.folder / "settings.sum", hashlib.sha256(apk.read_bytes()).hexdigest()
        there = any((self.sandboxes / PACKAGE / "data/app").glob(PACKAGE + "-*/base.apk"))
        if there and noted.exists() and noted.read_text() == sum:
            return
        done = apksim("install", "--instance", PACKAGE, apk)
        if "Success: " not in done.stdout:
            raise RuntimeError("cannot install the Settings app: " + (done.stdout + done.stderr).strip()[-200:])
        noted.write_text(sum)

    def do(self, wish):
        if wish.get("for") != PACKAGE:
            raise PermissionError("only the Settings app may do that")
        if "settings" in wish:
            return self.state()
        if "set" in wish:
            if wish["set"] not in SET:
                raise ValueError(f"no such setting: {wish['set']}")
            return self.home.from_tray(wish["set"], str(wish["id"]), str(wish.get("more", "-")))
        if "fingerprint" in wish:
            return self.save_config({**self.read_config(), "fingerprint": "on" if wish["fingerprint"] else "off"})
        if "gboard" in wish:
            return self.save_config({**self.read_config(), "gboard": "on" if wish["gboard"] else "off"})
        key = next(wish[k] for k in ("permit", "stop", "clear", "sizes") if k in wish)
        if key not in self.installed():
            raise ValueError(f"{key} is not installed")
        if "permit" in wish:
            if wish["state"] not in STATES:
                raise ValueError(f"no such state: {wish['state']}")
            return self.home.permit(key, wish["permission"], wish["state"])
        if "stop" in wish:
            return self.home.force_stop(key)
        if "sizes" in wish:
            return self.sizes(key)
        self.clear(key, wish["what"] == "cache")

    def state(self):
        config, home = self.read_config(), self.home
        place = {"on": True, "latitude": 37.422, "longitude": -122.0841, **config.get("location", {})}
        out = {**home.quick(), "language": config.get("language", "en-US"), "fontScale": config.get("fontScale", 1.0), "location": place,
               "microg": bool(home.uses_microg), "fingerprint": config.get("fingerprint") != "off", "running": [k for k in (*home.children, *home.quiet) if home.is_running(k) or home.is_running(k, home.quiet)],
               "adb": getattr(home.adb, "serial", "") if home.adb else ""}
        # Only an engine that somebody built with Gboard has it. Without this, the Settings app does not show it.
        if (Path(os.environ.get("CAPDROID_ENGINE", "/")).resolve().parent.parent / "gboard/gboard.apk").is_file():
            out["gboard"] = config.get("gboard") != "off"
        return out

    # An app's files

    def places(self, key, cache=False):
        """Its own folders. The photos that all apps share are not among them."""
        instance, package = key.split("/")
        root = self.sandboxes / instance
        inside = [root / "data/data" / package, root / "data/user_de/0" / package, root / "sdcard/Android/data" / package]
        return [f / c for f in inside for c in ("cache", "code_cache")] if cache else inside + [root / "sdcard/Android/media" / package, root / "data/system/keystore" / package]

    def sizes(self, key):
        cache = sum(map(size, set(map(real, self.places(key, True)))))
        return {"app": size(Path(self.installed()[key]["apk"]).parent), "cache": cache,
                "data": sum(map(size, set(map(real, self.places(key))))) - cache}

    def clear(self, key, cache):
        """As Android: the app ends first. Without its data it is as if just installed, so it has to ask for its permissions again."""
        self.home.force_stop(key)
        for folder in self.places(key, cache):
            for each in folder.iterdir() if folder.is_dir() else ():
                if each.is_dir() and not each.is_symlink():
                    shutil.rmtree(each, ignore_errors=True)
                else:
                    each.unlink(missing_ok=True)
        if not cache:
            self.home.permissions.file(key).unlink(missing_ok=True)


def real(path):
    return Path(os.path.realpath(path))


def size(folder):
    total = 0
    for at, _, files in os.walk(folder):
        for name in files:
            try:
                total += os.lstat(os.path.join(at, name)).st_size
            except OSError:
                pass  # deleted meanwhile
    return total
