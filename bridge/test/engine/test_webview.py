"""Tests that the engine's WebView belongs to the phone and stays; never invoke a real phone or the network."""
import hashlib
import os
from pathlib import Path
import runpy
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

ROOT = Path(__file__).resolve().parents[3]
WEBVIEW = "com.android.webview"


class BundledWebView(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory(prefix="capdroid-webview-")
        self.addCleanup(folder.cleanup)
        self.home = Path(folder.name)
        isolated = patch.dict(os.environ, {"HOME": folder.name, "CFFIXED_USER_HOME": folder.name, "PATH": "/usr/bin:/bin"}, clear=True)
        isolated.start()
        self.addCleanup(isolated.stop)
        self.module = runpy.run_path(str(ROOT / "capdroid"))

    def test_capdroid_remove_refuses_it(self):
        for name in (WEBVIEW, f"org.example/{WEBVIEW}"):
            with self.subTest(name=name), self.assertRaisesRegex(self.module["Error"], "belongs to the phone itself"):
                self.module["cmd_remove"](SimpleNamespace(package=name, yes=True))

    def test_installer_neither_removes_nor_replaces_it(self):
        installer = self.module["own_installer"](self.home / "install")
        apk = self.home / "webview.apk"
        apk.write_bytes(b"webview")
        key = f"{WEBVIEW}/{WEBVIEW}"
        installer.installed = lambda: {key: {"instance": WEBVIEW, "package": WEBVIEW, "apk": str(apk)}}
        installer.stop = installer.apksim = Mock(side_effect=AssertionError("WebView was touched"))
        with self.assertRaisesRegex(installer.Problem, "belongs to the phone itself"):
            installer.remove(key)
        installer.installed = lambda: {}
        job = installer.offer_removal(WEBVIEW, "org.example")
        self.assertEqual(job.state, "failed")
        self.assertIn("belongs to the phone itself", str(job.apps[0]["problem"]))
        app = {"package": WEBVIEW}
        installer.compare(app)
        self.assertIn("belongs to the phone itself", str(app["problem"]))


class FetchWebView(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory(prefix="capdroid-webview-")
        self.addCleanup(folder.cleanup)
        self.build = Path(folder.name)
        self.webview = runpy.run_path(str(ROOT / "engine/app/webview.py"))
        patched = patch.dict(self.webview["ensure"].__globals__, SHA256=hashlib.sha256(b"right").hexdigest())
        patched.start()
        self.addCleanup(patched.stop)

    def test_a_present_webview_is_kept(self):
        target = self.build / "webview/webview.apk"
        target.parent.mkdir()
        target.write_bytes(b"right")
        with patch.dict(self.webview["ensure"].__globals__, git=Mock(side_effect=AssertionError("fetched"))):
            self.assertEqual(self.webview["ensure"](self.build), target)

    def test_a_fetched_webview_must_have_the_pinned_checksum(self):
        def git(folder, *args, into=None):
            if args[0] == "cat-file":
                into.write(b"wrong")
        with patch.dict(self.webview["ensure"].__globals__, git=git), self.assertRaisesRegex(SystemExit, "checksum"):
            self.webview["ensure"](self.build)
        self.assertEqual(list((self.build / "webview").iterdir()), [])
