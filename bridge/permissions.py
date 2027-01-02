"""What the user allowed each app, on capdroid's side. Permits.java explains the files; it writes them too, when it has asked.

A file has {"app": ID, "home": the inode of the app's data folder, "state": {permission: state}}. An app that was
uninstalled, or whose data was cleared, has another folder afterwards, and starts anew.
"""
import json
import os
import struct
import tempfile
import zipfile
from pathlib import Path

NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"
# Those of Android's that the user is asked for. Whether one of another app is such a permission, the apps find out.
ASKED = {"android.permission." + name for name in """
    READ_CONTACTS WRITE_CONTACTS GET_ACCOUNTS READ_CALENDAR WRITE_CALENDAR SEND_SMS RECEIVE_SMS READ_SMS RECEIVE_MMS RECEIVE_WAP_PUSH
    READ_CELL_BROADCASTS READ_EXTERNAL_STORAGE WRITE_EXTERNAL_STORAGE ACCESS_MEDIA_LOCATION READ_MEDIA_IMAGES READ_MEDIA_VIDEO READ_MEDIA_AUDIO
    READ_MEDIA_VISUAL_USER_SELECTED ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION ACCESS_BACKGROUND_LOCATION READ_CALL_LOG WRITE_CALL_LOG
    PROCESS_OUTGOING_CALLS READ_PHONE_STATE READ_PHONE_NUMBERS CALL_PHONE USE_SIP ANSWER_PHONE_CALLS ACCEPT_HANDOVER RECORD_AUDIO
    ACTIVITY_RECOGNITION CAMERA BODY_SENSORS BODY_SENSORS_BACKGROUND BLUETOOTH_SCAN BLUETOOTH_CONNECT BLUETOOTH_ADVERTISE UWB_RANGING
    NEARBY_WIFI_DEVICES RANGING POST_NOTIFICATIONS""".split()} | {"com.android.voicemail.permission.ADD_VOICEMAIL"}
SHOWN = {"granted": "allowed", "selected": "allowed for some photos", "once": "allowed this time", "denied": "not allowed", "fixed": "not allowed, does not ask again"}


class Permissions:
    def __init__(self, folder, sandboxes):
        self.folder, self.sandboxes = Path(folder), Path(sandboxes)

    def prepare(self):
        """The first time, before any app runs or is installed: the apps that are there keep everything they have."""
        if not self.folder.exists():
            self.folder.parent.mkdir(parents=True, exist_ok=True)
            made = Path(tempfile.mkdtemp(prefix="permissions-", dir=self.folder.parent))
            for apk in self.sandboxes.glob("*/data/app/[!.]*/base.apk"):
                self.keep(f"{apk.relative_to(self.sandboxes).parts[0]}/{apk.parent.name.split('-', 1)[0]}", {"*": "granted"}, made)
            os.replace(made, self.folder)
        for file in self.folder.glob("*.json"):
            kept = self.load(file)
            app = kept.get("app", "")
            if app and kept.get("state", {}).get("*") != "always" and not self.is_there(app):
                file.unlink(missing_ok=True)

    def is_there(self, app):
        """Also while it is being replaced, and if it is hidden."""
        instance, package = app.split("/")
        return self.data(app).exists() or any((self.sandboxes / instance / "data/app").glob(package + "-*"))

    def data(self, app):
        instance, package = app.split("/")
        return self.sandboxes / instance / "data/data" / package

    def home(self, app):
        try:
            return self.data(app).stat().st_ino
        except OSError:
            return 0

    def file(self, app):
        return self.folder / (app.replace("/", "_") + ".json")

    @staticmethod
    def load(file):
        try:
            return json.loads(file.read_text())
        except (OSError, ValueError):
            return {}

    def read(self, app):
        kept, home = self.load(self.file(app)), self.home(app)
        return kept.get("state", {}) if not kept.get("home") or not home or kept["home"] == home else {}

    def keep(self, app, state, folder=None):
        file = (folder or self.folder) / self.file(app).name
        part = file.with_name(f"{file.name}.{os.getpid()}")
        part.write_text(json.dumps({"app": app, "home": self.home(app), "state": state}))
        os.replace(part, file)

    def change(self, app, permission, state):
        self.keep(app, {**self.read(app), permission: state})

    def always(self, app):
        """For the phone's own parts, whatever a new version of them declares."""
        if self.read(app).get("*") != "always":
            self.keep(app, {"*": "always"})

    def trust(self, app):
        """An app that comes with the phone and would be of no use without: it has what it asks for, and the user can take that away."""
        if self.folder.exists() and not self.file(app).exists():
            self.keep(app, {"*": "granted"})

    def forget_missing(self, apps):
        for app in apps:
            if not self.is_there(app):
                self.file(app).unlink(missing_ok=True)

    def now(self, app, apk, strings):
        """The state of what an app asks the user for, by permission. `strings` is installer.py's reader for manifests."""
        names, target = requested(apk, strings)
        state, all = self.read(app), {}
        for name in names:
            if name in ASKED or name in state:
                had = state.get(name, "granted" if "*" in state or target < 23 else "ask")
                all[name] = had
        return names, all


def requested(apk, strings):
    """The permissions in an APK's manifest, and its targetSdk."""
    with zipfile.ZipFile(apk) as z:
        data = z.read("AndroidManifest.xml")
    words, numbers, names, target = [], [], [], 1
    at = struct.unpack_from("<H", data, 2)[0]
    while at + 8 <= len(data):
        kind, header, size = struct.unpack_from("<HHI", data, at)
        if size < 8:
            break
        if kind == 0x0001 and not words:
            words = strings(data, at, header)
        elif kind == 0x0180:
            numbers = struct.unpack_from(f"<{(size - header) // 4}I", data, at + header)
        elif kind == 0x0102:
            name, start, each, count = struct.unpack_from("<4xIHHH", data, at + header)
            tag, has = words[name], {}
            for i in range(count):
                what, raw, type, value = struct.unpack_from("<4xIi3xBI", data, at + header + start + i * each)
                has[numbers[what] if what < len(numbers) else words[what]] = words[value] if type == 3 else value
            if tag in ("uses-permission", "uses-permission-sdk-23") and has.get(0x01010271, 99) >= 36 and has.get(0x01010003) not in names:
                names.append(has.get(0x01010003))
            elif tag == "uses-sdk":
                least = has.get(0x0101020C, 1)
                target = has.get(0x01010270, least)
                target = target if isinstance(target, int) else 99
        at += size
    if target < 33 and NOTIFICATIONS not in names:
        names.append(NOTIFICATIONS)
    return names, target
