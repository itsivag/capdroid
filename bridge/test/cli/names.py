"""The names of Google's that CapDroid uses, and whether a version of apksim still has them.

The bridge finds most of apksim's and Android's internals by name while an app runs, so no compiler notices when one is gone. This
reads the names from the bridge's source, and looks them up in the program files (dex) that apksim comes with. Nothing is run.
"""
import re, struct, zipfile
from pathlib import Path

BRIDGE = Path(__file__).resolve().parents[2]
SAVED = Path(__file__).with_name("names.txt")
FILES = ("host/bin/apksim_engine", "sysroot/apex/com.android.conscrypt/cacerts")    # what capdroid itself looks for
CODE = re.compile(r"""'(?:[^'\\\n]|\\.)+'|//[^\n]*|/\*.*?\*/|"((?:[^"\\\n]|\\.)*)\"""", re.S)
LOOKUP = re.compile(r'Hidden\.(?:run|get|set|call|field|method)\(')
WORD, CLASS = re.compile(r"[A-Za-z_$][\w$]*"), re.compile(r"[a-z]\w*(?:[./][\w$]+)+")
WRITTEN = re.compile(r"\b(?:android|com\.android|dalvik|java|javax|libcore|sun)(?:\.[a-z]\w*)+((?:\.[A-Z]\w*)+)")


class Dex:
    """One file of Android program code: https://source.android.com/docs/core/runtime/dex-format"""

    def __init__(self, data):
        if data[:4] != b"dex\n" or data[4:7] > b"040":
            raise ValueError(f"apksim's program files have a new format ({data[:7]!r}), which names.py cannot read")
        self.data = data
        (_, self.strings, _, self.types, _, self.protos, _, self.fields, _, self.methods, count, at) = self.numbers("12I", 56)
        self.classes = {}
        for i in range(count):
            name, _, parent, _, _, _, members, _ = self.numbers("8I", at + 32 * i)
            self.classes[self.type(name)] = (None if parent == 0xFFFFFFFF else parent, members)

    def numbers(self, what, at):
        return struct.unpack_from("<" + what, self.data, at)

    def string(self, i):
        at, = self.numbers("I", self.strings + 4 * i)
        while self.data[at] & 0x80:     # its length, which the zero at its end tells as well
            at += 1
        return self.data[at + 1:self.data.index(0, at + 1)].decode("utf-8", "replace")

    def type(self, i):
        return self.string(self.numbers("I", self.types + 4 * i)[0])

    def signature(self, i):
        _, result, at = self.numbers("3I", self.protos + 12 * i)
        takes = self.numbers(f"{self.numbers('I', at)[0]}H", at + 4) if at else ()
        return "(" + "".join(map(self.type, takes)) + ")" + self.type(result)

    def parent(self, name):
        parent = self.classes[name][0]
        return None if parent is None else self.type(parent)

    def members(self, name):
        """(name, type) of each field and (name, signature) of each method."""
        at = self.classes[name][1]
        if not at:
            return

        def number():
            nonlocal at
            value = shift = 0
            while True:
                byte = self.data[at]
                at, value, shift = at + 1, value | (byte & 127) << shift, shift + 7
                if byte < 128:
                    return value
        counts = [number() for _ in range(4)]
        for kind, count in enumerate(counts):
            i = 0
            for _ in range(count):
                i += number()
                number()
                if kind < 2:
                    _, is_, called = self.numbers("HHI", self.fields + 8 * i)
                    yield self.string(called), self.type(is_)
                else:
                    number()
                    _, is_, called = self.numbers("HHI", self.methods + 8 * i)
                    yield self.string(called), self.signature(is_)


def classes_of(pack):
    """Every class that apksim's own Android has: {name: Dex}."""
    found = {}
    for jar in sorted((pack / "sysroot").glob("system/framework/*.jar")) + sorted((pack / "sysroot").glob("apex/*/javalib/*.jar")):
        with zipfile.ZipFile(jar) as file:
            for name in file.namelist():
                if name.endswith(".dex"):
                    dex = Dex(file.read(name))
                    for each in dex.classes:
                        found.setdefault(each, dex)
    return found


def used(bridge=BRIDGE):
    """What the source says: every word in quotes and the files with it, those looked up with Hidden, and the classes it is written with."""
    words, looked_up, written = {}, set(), set()
    sources = [*bridge.glob("src/**/*.java"), *bridge.glob("*.c"), *bridge.glob("ndkcamera/*.c")]
    for source in sources:
        text = source.read_text()
        quoted = {m.start(): m[1] for m in CODE.finditer(text) if m[1] is not None}
        for word in quoted.values():
            words.setdefault(word, set()).add(source.name)
        for start in LOOKUP.finditer(text):     # the second argument, if it is a word in quotes
            at, depth = start.end(), 0
            while at < len(text) and depth >= 0 and not (text[at] == "," and depth == 0):
                skip = CODE.match(text, at)
                depth += 0 if skip else (text[at] in "([{") - (text[at] in ")]}")
                at = skip.end() if skip else at + 1
            at += len(text[at + 1:]) - len(text[at + 1:].lstrip()) + 1
            if at in quoted:
                looked_up.add(quoted[at])
        written |= {m[0][:m.start(1) - m.start()] + "." + m[1][1:].replace(".", "$") for m in WRITTEN.finditer(text)}
    return words, looked_up, written


def internal(name):
    return "L" + name.replace(".", "/") + ";"


def plain(name):
    return name[1:-1].replace("/", ".")


def names(classes, bridge=BRIDGE):
    """The lines for names.txt: "class", or "class member type"."""
    words, looked_up, written = used(bridge)
    starts = [w for w in words if re.fullmatch(r"(?:[a-z]\w*\.)+", w)]     # the bridge puts some names together
    simple = {w for w in words if WORD.fullmatch(w)}
    quoted = {internal(w) for w in [*filter(CLASS.fullmatch, words), *(a + b for a in starts for b in simple)]} & classes.keys()
    quoted |= {each[:-1] + "$Stub;" for each in quoted} & classes.keys()
    lines, seen = {plain(each) for each in quoted}, set()

    def look(at, wanted, follow):
        todo = [at]
        while todo:
            each = todo.pop()
            while each in classes and (each, follow) not in seen:
                seen.add((each, follow))
                for name, kind in classes[each].members(each):
                    if name in wanted:
                        lines.add(f"{plain(each)} {name} {kind}")
                        result = kind.split(")")[-1].lstrip("[")
                        if follow and result.startswith("Lcom/droidsim/"):     # the bridge goes on with what it gets there
                            todo.append(result)
                each = classes[each].parent(each)
    for each in quoted:
        look(each, simple, True)
    for each in {internal(w) for w in written} & classes.keys():
        look(each, looked_up, False)
    # The rest is looked up in objects whose class the source does not say. Unusual names tell which it is.
    rest = {each: [] for each in looked_up - {line.split(" ")[1] for line in lines if " " in line}}
    for each, dex in classes.items():
        for name, kind in dex.members(each):
            if name in rest:
                rest[name].append(f"{plain(each)} {name} {kind}")
    lines.update(line for some in rest.values() if len(some) <= 6 for line in some)
    return sorted(lines)


def changes(classes, pack, saved, bridge=BRIDGE):
    """What a version lacks of the saved names, in plain words."""
    words = used(bridge)[0]
    found, gone, members = [f"the file {each} is gone" for each in FILES if not (pack / each).exists()], set(), {}
    for line in saved:
        name, *member = line.split(" ")
        files = words.get(name, set()) | words.get(name.replace(".", "/"), set()) | words.get(name.rpartition(".")[2], set())
        if internal(name) not in classes:
            if name not in gone:
                gone.add(name)
                found.append(f"{name} is gone" + where(files))
        elif member and member[0] in words:     # not one that the bridge has stopped using
            if name not in members:
                members[name] = {}
                for called, kind in classes[internal(name)].members(internal(name)):
                    members[name].setdefault(called, []).append(kind)
            now = members[name].get(member[0], [])
            if not now:
                found.append(f"{name}.{member[0]} is gone" + where(words[member[0]]))
            elif member[1] not in now:
                found.append(f"{name}.{member[0]} has changed: it was {member[1]} and is {' or '.join(now)}" + where(words[member[0]]))
    return list(dict.fromkeys(found))


def where(files):
    return f"  (used in {', '.join(sorted(files))})" if files else ""
