"""Tests of the preferences that capdroid writes for microG; never invoke a real phone."""
import os
from pathlib import Path
import runpy
import tempfile
import unittest
from unittest.mock import Mock, patch
import xml.etree.ElementTree as ElementTree

ROOT = Path(__file__).resolve().parents[3]
PLACES = ("data", "user/0", "user_de/0")


class MicroGPreferences(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory(prefix="capdroid-microg-")
        self.addCleanup(folder.cleanup)
        home = folder.name
        isolated = patch.dict(os.environ, {"HOME": home, "CFFIXED_USER_HOME": home, "PATH": "/usr/bin:/bin"}, clear=True)
        isolated.start()
        self.addCleanup(isolated.stop)
        self.module = runpy.run_path(str(ROOT / "capdroid"))
        self.instance = self.module["MICROG_INSTANCES"][0]
        data = self.module["RUNS"] / self.instance / "data"
        self.files = [data / place / "com.google.android.gms/shared_prefs/com.google.android.gms_preferences.xml"
                      for place in PLACES]

    def read(self, file):
        entries = list(ElementTree.parse(file).getroot())
        found = {entry.get("name"): entry.get("value", entry.text) for entry in entries}
        self.assertEqual(len(found), len(entries))
        return found

    def expected(self, push):
        return {"checkin_enable_service": push, "gcm_enable_mcs_service": push,
                "safetynet_enabled": "true", "droidguard_enabled": "true"}

    def test_attestation_is_on_and_push_follows_the_choice(self):
        for push in (False, True):
            with self.subTest(push=push):
                self.module["set_microg_preferences"](self.instance, push)
                for file in self.files:
                    self.assertEqual(self.read(file), self.expected("true" if push else "false"))

    def test_other_preferences_are_kept(self):
        file = self.files[0]
        file.parent.mkdir(parents=True)
        file.write_text("<map><string name='device_profile'>auto</string>"
                        "<boolean name='safetynet_enabled' value='false' /></map>")
        self.module["set_microg_preferences"](self.instance, False)
        self.assertEqual(self.read(file), {**self.expected("false"), "device_profile": "auto"})

    def test_starting_microg_turns_attestation_on(self):
        home = self.module["Home"].__new__(self.module["Home"])
        home.outside, home.microg, home.stopping = set(), {}, False
        home.folder = Path(os.environ["HOME"])
        home.install_one = home.flags = home.settings_for = Mock(return_value=[])
        (home.folder / f"{self.instance}.log").write_text("x com.google.android.gms is on the bus\n")
        process = Mock(**{"poll.return_value": None})

        def launch(*_):
            self.assertEqual(self.read(self.files[0]), self.expected("false"))
            return process

        with patch.dict(self.module["main"].__globals__, {"launch": launch}):
            home.start_one(self.instance, "microg.apk", "com.google.android.gms")
        self.assertIs(home.microg[self.instance], process)


if __name__ == "__main__":
    unittest.main()
