"""Contract tests using isolated homes; never invoke a real phone or Android CLI."""
import contextlib
import io
import os
from pathlib import Path
import runpy
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import Mock, patch

ROOT = Path(__file__).resolve().parents[3]
NATIVE = "/tmp/capdroid-test-engine"
LEGACY = "/does/not/exist/android"


class Dispatch(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory(prefix="capdroid-dispatch-")
        self.addCleanup(folder.cleanup)
        home = folder.name
        isolated = patch.dict(os.environ, {
            "HOME": home,
            "CFFIXED_USER_HOME": home,
            "PATH": "/usr/bin:/bin",
            "APKBOX_ANDROID": LEGACY,
            "ANDROID_CLI_APKSIM": "inherited",
        }, clear=True)
        isolated.start()
        self.addCleanup(isolated.stop)
        self.module = runpy.run_path(str(ROOT / "capdroid"))
        os.environ.pop("CAPDROID_ENGINE")

    def test_native_uses_only_our_engine(self):
        with patch.dict(os.environ, {"CAPDROID_ENGINE": NATIVE}), patch("shutil.which") as which:
            self.assertEqual(self.module["command"](["version"]), [NATIVE, "version"])
            self.assertNotIn("ANDROID_CLI_APKSIM", self.module["environment"]())
            which.assert_not_called()

    def copy_beside(self, engines=()):
        """A copy of capdroid whose engine folder holds only these engines."""
        root = Path(os.environ["HOME"]).resolve() / "checkout"
        root.mkdir(exist_ok=True)
        shutil.copy(ROOT / "capdroid", root / "capdroid")
        for name in engines:
            (root / name).parent.mkdir(parents=True, exist_ok=True)
            (root / name).touch()
        return root, runpy.run_path(str(root / "capdroid"))

    def test_packed_engine_is_used_by_default(self):
        root, module = self.copy_beside(["engine/bin/capdroid-engine", "engine/build/out/home/bin/capdroid-engine"])
        packed = str(root / "engine/bin/capdroid-engine")
        self.assertEqual(os.environ["CAPDROID_ENGINE"], packed)
        self.assertEqual(module["command"](["version"]), [packed, "version"])

    def test_built_engine_is_used_in_a_checkout(self):
        root, module = self.copy_beside(["engine/build/out/home/bin/capdroid-engine"])
        built = str(root / "engine/build/out/home/bin/capdroid-engine")
        for native in ({}, {"CAPDROID_ENGINE": ""}):
            with self.subTest(native=native), patch.dict(os.environ, native), patch("shutil.which") as which:
                self.assertEqual(module["command"](["version"]), [built, "version"])
                self.assertNotIn("ANDROID_CLI_APKSIM", module["environment"]())
                which.assert_not_called()

    def test_empty_selection_uses_the_default_engine(self):
        os.environ["CAPDROID_ENGINE"] = ""
        root, _ = self.copy_beside(["engine/bin/capdroid-engine"])
        self.assertEqual(os.environ["CAPDROID_ENGINE"], str(root / "engine/bin/capdroid-engine"))

    def test_missing_default_engine_fails_without_fallback(self):
        root, module = self.copy_beside()
        stderr = io.StringIO()
        with patch("subprocess.call") as called, patch("subprocess.run") as ran, contextlib.redirect_stderr(stderr):
            self.assertEqual(module["main"](["raw", "--", "version"]), 1)
            self.assertEqual(module["main"](["doctor"]), 1)
            called.assert_not_called()
            ran.assert_not_called()
        self.assertIn(str(root / "engine/build/out/home/bin/capdroid-engine"), stderr.getvalue())

    def test_merged_child_environment(self):
        base = {"HOME": "/tmp/another-isolated-home", "ANDROID_CLI_APKSIM": "old", "DROIDSIM_ROOT": "/tmp/phone",
                "DYLD_INSERT_LIBRARIES": "/tmp/bridge.dylib"}
        # Only the legacy CLI opt-in goes. The phone's explicitly supplied bridge is required for cross-app IPC.
        wanted = {"HOME": base["HOME"], "DROIDSIM_ROOT": base["DROIDSIM_ROOT"], "DYLD_INSERT_LIBRARIES": base["DYLD_INSERT_LIBRARIES"]}
        with patch.dict(os.environ, {"CAPDROID_ENGINE": NATIVE}):
            self.assertEqual(self.module["environment"](base), wanted)
        self.assertEqual(self.module["environment"](base), wanted)
        self.assertEqual(base["ANDROID_CLI_APKSIM"], "old")

    def test_raw_preserves_native_failure_without_fallback(self):
        with patch.dict(os.environ, {"CAPDROID_ENGINE": NATIVE}), patch("subprocess.call", return_value=2) as child:
            self.assertEqual(self.module["main"](["raw", "--", "run", "sample.apk"]), 2)
            child.assert_called_once()
            self.assertEqual(child.call_args.args[0], [NATIVE, "run", "sample.apk"])
            self.assertNotIn("ANDROID_CLI_APKSIM", child.call_args.kwargs["env"])

    def test_missing_native_binary_does_not_fall_back(self):
        stderr = io.StringIO()
        with patch.dict(os.environ, {"CAPDROID_ENGINE": NATIVE}), patch(
            "subprocess.call", side_effect=FileNotFoundError(2, "No such file or directory", NATIVE),
        ) as child, contextlib.redirect_stderr(stderr):
            self.assertNotEqual(self.module["main"](["raw", "--", "version"]), 0)
            child.assert_called_once()
            self.assertEqual(child.call_args.args[0], [NATIVE, "version"])
            self.assertIn(NATIVE, stderr.getvalue())

    def test_native_doctor_uses_runtime_version_only(self):
        stdout = io.StringIO()
        result = subprocess.CompletedProcess([NATIVE, "version"], 0, "capdroid-engine 0.1.0\n", "")
        with patch.dict(os.environ, {"CAPDROID_ENGINE": NATIVE}), patch(
            "subprocess.run", return_value=result,
        ) as child, contextlib.redirect_stdout(stdout):
            self.assertEqual(self.module["main"](["doctor"]), 0)
            child.assert_called_once()
            self.assertEqual(child.call_args.args[0], [NATIVE, "version"])
            self.assertNotIn("ANDROID_CLI_APKSIM", child.call_args.kwargs["env"])
            self.assertIn("capdroid-engine 0.1.0", stdout.getvalue())
            self.assertNotIn("android CLI", stdout.getvalue())

    def test_phone_and_apk_commands_run_on_the_native_engine(self):
        handlers = self.module["main"].__globals__
        for name, args in (("cmd_new", ["new"]), ("cmd_home", ["home"]), ("cmd_run", ["run", "sample.apk"]), ("cmd_start", ["start", "sample.apk"])):
            command = Mock(return_value=0)
            with self.subTest(args=args), patch.dict(os.environ, {"CAPDROID_ENGINE": NATIVE}), patch.dict(handlers, {name: command}):
                self.assertEqual(self.module["main"](args), 0)
                command.assert_called_once()
                self.assertEqual(handlers["command"](["version"]), [NATIVE, "version"])

    def test_an_app_that_is_still_being_unpacked_is_not_installed(self):
        runs = Path(os.environ["HOME"]) / "runs"
        for name in ("org.example-1", ".new-org.example", ".new-com.android.webview"):
            (runs / "org.example/data/app" / name).mkdir(parents=True)
            (runs / "org.example/data/app" / name / "base.apk").touch()
        with patch.dict(self.module["installed_apps"].__globals__, {"RUNS": runs}):
            self.assertEqual(list(self.module["installed_apps"]()), ["org.example/org.example"])

    def opened_without_a_window(self, meanwhile):
        """What is in front once an app has drawn, if this happened while it started."""
        home = self.module["Home"].__new__(self.module["Home"])
        home.front, home.screen, home.sheet, home.over, home.volume, home.fetching = "other", None, None, None, 100, True
        home.places, home.kept, home.names, home.children, home.quiet = {}, {}, {}, {"app/app": Mock(**{"poll.return_value": None})}, {}
        home.lock, home.board = contextlib.nullcontext(), Mock()
        home.tell, home.tell_app, home.prepare_microg, home.icon = Mock(), Mock(), Mock(), lambda key: Path("icon")
        drawn = lambda *_: meanwhile(home)
        with patch.dict(self.module["Home"].open_now.__globals__, {"wait_until_drawn": drawn}):
            self.assertIsNone(home.open_now("app/app", {"instance": "app", "package": "app"}, "App", None, None))
        return home.front

    def test_an_app_that_has_drawn_comes_to_the_front(self):
        self.assertEqual(self.opened_without_a_window(lambda home: None), "app")

    def test_an_app_that_starts_slowly_does_not_cover_what_was_opened_since(self):
        self.assertEqual(self.opened_without_a_window(lambda home: setattr(home, "front", "other")), "other")

    def test_google_provider_activity_has_a_screen_and_returns_to_requester(self):
        home = self.module["Home"].__new__(self.module["Home"])
        provider = self.module["MICROG_INSTANCES"][0]
        requester = "com.twitter.android"
        home.microg = {provider: Mock(**{"poll.return_value": None})}
        home.children = {requester: Mock(**{"poll.return_value": None})}
        home.front, home.keys, home.opening = requester, {requester: requester}, {}
        home.sheet, home.over = None, None
        home.tell = Mock()
        home.is_seen = lambda instance: home.front == instance
        home.show(provider)
        self.assertEqual(home.front, provider)
        self.assertEqual(home.tell.call_args_list[0].kwargs, {"show": provider, "title": "Google services"})
        self.assertEqual(home.tell.call_args_list[1].kwargs, {"front": provider})
        self.assertTrue(home.needs_microg())
        home.tell.reset_mock()
        home.show(requester)
        self.assertEqual(home.front, requester)
        self.assertEqual(home.tell.call_args_list[0].kwargs, {"front": requester})
        self.assertEqual(home.tell.call_args_list[1].kwargs, {"gone": provider})
        self.assertIn(provider, home.microg)

    def test_dead_google_provider_is_not_foregrounded(self):
        home = self.module["Home"].__new__(self.module["Home"])
        provider = self.module["MICROG_INSTANCES"][0]
        home.microg = {provider: Mock(**{"poll.return_value": 1})}
        home.front, home.keys = "requester", {}
        home.sheet, home.over = None, None
        home.tell = Mock()
        home.show(provider)
        self.assertEqual(home.front, "requester")
        home.tell.assert_not_called()

    def test_foreground_provider_is_kept_alive_when_temporarily_obscured(self):
        home = self.module["Home"].__new__(self.module["Home"])
        provider = self.module["MICROG_INSTANCES"][0]
        home.microg = {provider: Mock(**{"poll.return_value": None})}
        home.front = provider
        home.is_seen = lambda instance: False
        self.assertTrue(home.needs_microg())

    def test_microg_settings_entry_uses_managed_provider_not_installed_apps(self):
        home = self.module["Home"].__new__(self.module["Home"])
        home.uses_microg = True
        apk = self.module["microg_apks"]()[0]
        apk.parent.mkdir(parents=True, exist_ok=True)
        self.assertEqual(home.microg_settings_rows(), [])
        apk.touch()
        row, = home.microg_settings_rows()
        provider = self.module["MICROG_INSTANCES"][0]
        self.assertEqual(row["id"], f"{provider}/com.google.android.gms")
        self.assertEqual(row["apk"], str(apk))
        self.assertEqual(row["managedActivity"], "org.microg.gms.ui.MainSettingsActivity")
        self.assertIn(row["id"], home.microg_apps())
        self.assertNotIn(row["id"], self.module["installed_apps"]())
        home.uses_microg = False
        self.assertEqual(home.microg_settings_rows(), [])

    def test_microg_store_entry_uses_managed_companion(self):
        home = self.module["Home"].__new__(self.module["Home"])
        home.uses_microg = True
        services, store = self.module["microg_apks"]()
        store.parent.mkdir(parents=True, exist_ok=True)
        store.touch()
        row, = home.microg_settings_rows()
        self.assertEqual(row, {"id": "apkbox-home-store/com.android.vending", "apk": str(store),
                               "state": "", "managedActivity": "org.microg.vending.ui.MainActivity"})
        self.assertIn(row["id"], home.microg_apps())
        self.assertNotIn(row["id"], self.module["installed_apps"]())
        services.touch()
        settings, again = home.microg_settings_rows()
        self.assertEqual(settings["id"], "apkbox-home-gms/com.google.android.gms")
        self.assertEqual(again, row)
        home.uses_microg = False
        self.assertEqual(home.microg_settings_rows(), [])


if __name__ == "__main__":
    unittest.main()
