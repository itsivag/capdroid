"""The notices of everything that the engine is built from, in one file that goes with it."""
import html
import re
import subprocess
from pathlib import Path

HERE = Path(__file__).resolve().parent
# vixl writes it the British way
NAME = re.compile(r"(LICEN[SC]ES?|NOTICE|COPYING|COPYRIGHT)([-_.].*)?", re.I)
CODE = {".h", ".c", ".cc", ".cpp", ".java", ".kt", ".py", ".bp", ".xml", ".go", ".rs"}


def texts(folder):
    for file in sorted(folder.rglob("*")):
        within = {part.lower() for part in file.relative_to(folder).parts[:-1]}
        if NAME.fullmatch(file.name) and file.suffix.lower() not in CODE and file.is_file() and not within & {"test", "tests", "testdata"}:
            yield file


def write(to, source):
    """`source`: the folder with Android's sources."""
    found = {}      # a text, and what has it
    for line in (HERE / "source-lock.tsv").read_text().splitlines():
        name = line.split("\t")[0]
        if line.startswith("#") or not (source / name).is_dir():
            continue    # what is not there is not built
        for file in texts(source / name):
            found.setdefault(file.read_text(errors="replace").strip(), []).append(str(file.relative_to(source)))
    rust = Path(subprocess.run(["rustc", "--print", "sysroot"], capture_output=True, text=True, check=True).stdout.strip())
    page = (rust / "share/doc/rust/COPYRIGHT-library.html").read_text()     # COPYRIGHT.html is about the compiler, which is not in the engine
    page = re.sub(r"<(head|style|script)\b.*?</\1>|<[^>]+>", "", page, flags=re.S)
    found[re.sub(r"\n\s*\n\s*\n+", "\n\n", html.unescape(page)).strip()] = ["Rust's standard library"]
    for needed in ("libcore/", "art/", "frameworks/base/", "external/vixl/", "external/icu/", "external/skia/", "Rust"):
        if not any(where.startswith(needed) for all in found.values() for where in all):
            raise SystemExit(f"notices.py: no notice of {needed} in {source}")
    line = "=" * 100
    with to.open("w") as out:
        out.write("CapDroid's engine is built from the Android Open Source Project, with changes, and from the projects below.\n"
                  "Its source: https://github.com/itsivag/capdroid, in the folder engine. source-lock.tsv there lists the repository and the commit\n"
                  "of each part, and the scripts next to it have all the changes and build the engine from them. This is also the source of the\n"
                  "parts under the GNU General Public License, version 2, with the Classpath Exception. Chromium's WebView has its license in webview/LICENSE.\n")
        for text, where in found.items():
            out.write(f"\n{line}\n" + "\n".join(where) + f"\n{line}\n\n{text}\n")
