"""capdroid goes on as a process that loads its compiled code."""
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

CAPDROID = Path(__file__).resolve().parents[3] / "capdroid"


class Compiled(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = Path(folder.name).resolve()
        self.home, self.tool = self.folder / "home", self.folder / "capdroid"
        self.home.mkdir()
        self.write("one")

    def write(self, word):
        """The real program, except that the phone only says how it was started."""
        said = f'    print("{word}", "gone_on" in globals(), __name__, __file__, sys.argv[1:], sys.pycache_prefix, sys.dont_write_bytecode, os.getpid())\n'
        text, at = CAPDROID.read_text(), "    Home(o).run()\n"
        self.assertEqual(text.count(at), 1)
        self.tool.write_text(text.replace(at, said))

    def start(self, *args):
        env = {k: v for k, v in os.environ.items() if not k.startswith(("APKBOX", "PYTHON"))}
        process = subprocess.Popen([sys.executable, self.tool, *args], cwd=self.folder, env={**env, "APKBOX_HOME": str(self.home)},
                                   stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
        out, errors = process.communicate(timeout=60)
        self.assertEqual((process.returncode, errors), (0, ""))
        return out.strip(), process.pid

    def expect(self, word, *args):
        out, pid = self.start(*args)
        self.assertEqual(out, f"{word} True __main__ {self.tool} {list(args)} {sys.pycache_prefix} True {pid}")

    def test_same_process_and_newest_source(self):
        self.expect("one", "home", "--headless")
        self.assertEqual(len(list((self.home / "compiled").rglob("capdroid*.pyc"))), 1)
        self.expect("one", "home")
        self.write("another")
        self.expect("another", "home")

    def test_nothing_from_the_current_folder(self):
        for name in ("importlib", "json", "argparse"):
            (self.folder / "away" / name).mkdir(parents=True)
            (self.folder / "away" / name / "__init__.py").write_text("raise SystemExit('planted')\n")
        self.tool = self.tool.rename(self.home / "capdroid")
        self.folder = self.folder / "away"
        self.expect("one", "home")

    def test_without_a_place_to_keep_it(self):
        (self.home / "compiled").write_text("")
        self.expect("one", "home")


if __name__ == "__main__":
    unittest.main()
