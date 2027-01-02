"""How Home waits: it hears at once of what apps say, looks rarely when nothing happens, and lets an app go that closes."""
import contextlib
import importlib.machinery
import importlib.util
import io
import os
import tempfile
import threading
import time
import types
import unittest
from pathlib import Path

CAPDROID = Path(__file__).resolve().parents[3] / "capdroid"
loader = importlib.machinery.SourceFileLoader("capdroid_pace", str(CAPDROID))
capdroid = importlib.util.module_from_spec(importlib.util.spec_from_loader("capdroid_pace", loader))
loader.exec_module(capdroid)


def replace(folder, name, text):
    part = folder / f"{name}.part"
    part.write_text(text)
    os.replace(part, folder / name)


class PaceTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.folder = Path(self.temporary.name)

    def waited(self, pace, event):
        start = time.monotonic()
        pace.wait(event)
        return time.monotonic() - start

    def test_a_replaced_file_ends_the_wait(self):
        event = threading.Event()
        pace = capdroid.Pace(lambda: [self.folder, *self.folder.glob("*/app")], lambda: False)
        pace.waiting = [event]
        threading.Thread(target=pace.watch, daemon=True).start()
        self.assertLess(self.waited(pace, event), 1)    # it has begun to watch
        for work in (lambda: replace(self.folder, "a.life", "1"), lambda: replace(self.folder, "a.life", "2"),
                     lambda: (self.folder / "x/app").mkdir(parents=True), lambda: replace(self.folder / "x/app", "one", "1")):
            time.sleep(0.2)
            event.clear()
            pace.until = 0      # as if all had been still for a while
            threading.Timer(0.1, work).start()
            self.assertLess(self.waited(pace, event), 1)

    def test_it_looks_often_once_it_cannot_watch(self):
        def fails():
            raise OSError("no")

        pace, said = capdroid.Pace(fails, lambda: False), io.StringIO()
        pace.watched = True
        with contextlib.redirect_stderr(said):
            pace.watch()
        self.assertFalse(pace.watched)
        self.assertIn("looking for changes", said.getvalue())

    def test_it_looks_rarely_when_all_is_still(self):
        busy = []
        pace, event = capdroid.Pace(lambda: [], lambda: busy), threading.Event()
        pace.waiting = [event]
        self.assertLess(self.waited(pace, event), 1)    # nobody would tell
        pace.watched = True
        self.assertGreater(self.waited(pace, event), 1.5)
        busy.append(1)
        self.assertLess(self.waited(pace, event), 1)
        busy.clear()
        pace.stir()
        self.assertLess(self.waited(pace, event), 0.15)
        self.assertLess(self.waited(pace, event), 1)    # and often for a while after that


class LeavingTest(unittest.TestCase):
    def test_an_app_that_closes_is_not_asked_to_come_back(self):
        with tempfile.TemporaryDirectory() as folder:
            bus, asked, over = Path(folder), [], threading.Event()
            (bus / "one.life").write_text("background\tfinished\t2")
            home = types.SimpleNamespace(stopping=False, turn=threading.Event(), children={"one/app": object()}, bus=bus, opening={}, small=None,
                                         asleep=False, is_seen=lambda instance: True, tell=lambda **_: None,
                                         tell_app=lambda instance, goal, *more, **_: asked.append(goal), background=capdroid.Home.background)
            home.pace = types.SimpleNamespace(wait=lambda event: time.sleep(0.01))     # it looks many times before the app is gone

            def finished(key):
                time.sleep(0.15)
                del home.children[key]
                over.set()

            home.finished = finished
            loop = threading.Thread(target=capdroid.Home.follow_life, args=(home,), daemon=True)
            loop.start()
            self.assertTrue(over.wait(5))
            home.stopping = True
            loop.join(5)
            self.assertEqual(asked, [])


if __name__ == "__main__":
    unittest.main()
