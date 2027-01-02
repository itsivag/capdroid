"""The little of Soong that building the framework needs: modules of all Android.bp files by name,
with their defaults, and select() answered from the release's build flags."""
import re, sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "art"))
from blueprint import Blueprint, merge

SKIP = ("mainline_modules_sdks_test_data", "/tests/", "/test/")


def release_configs(release, name="cp2a"):
    """The release configuration and what it inherits, the base first."""
    text = (release / "release_configs" / f"{name}.textproto").read_text()
    out = []
    for parent in re.findall(r'inherits:\s*"(\w+)"', text):
        out += [c for c in release_configs(release, parent) if c not in out]
    return out + [name]


def build_flags(release):
    """RELEASE_* -> bool or str, as the release sets them."""
    out = {}
    for config in release_configs(release):
        for f in (release / "flag_values" / config).glob("*.textproto"):
            text = f.read_text()
            if value := re.search(r'bool_value:\s*(\w+)', text):
                out[f.stem] = value[1] == "true"
            elif value := re.search(r'string_value:\s*"([^"]*)"', text):
                out[f.stem] = value[1]
    return out


class Selecting(Blueprint):
    flags = {}

    def one(self):
        if self.t[self.i] != "select" or self.t[self.i + 1] != "(":
            return super().one()
        self.i += 2
        condition = []
        depth = 0
        while depth or self.t[self.i] != ",":
            t = self.next()
            depth += (t == "(") - (t == ")")
            condition.append(t)
        self.i += 1
        cases = {}
        self.next()  # {
        while self.t[self.i] != "}":
            key = self.next()
            if key == "(":  # several conditions: never asked for by what is built here
                while self.next() != ")":
                    pass
            self.next()  # :
            if self.t[self.i] == "unset":
                self.next()
                cases[key.strip('"')] = None
            else:
                cases[key.strip('"')] = self.value()
            if self.t[self.i] == ",":
                self.i += 1
        self.i += 1
        if self.t[self.i] == ",":
            self.i += 1
        self.next()  # )
        value = None
        if condition[0] == "release_flag":
            value = self.flags.get(condition[2].strip('"'))
        key = {True: "true", False: "false", None: "default"}.get(value, value)
        return cases.get(key, cases.get("default")) or []


class Tree:
    def __init__(self, src):
        self.src, self.index, self.parsed = src, {}, {}
        Selecting.flags = build_flags(src / "build/release")
        for p in sorted(src.rglob("*.bp")):
            if any(s in f"/{p.relative_to(src)}" for s in SKIP):
                continue
            for name in re.findall(r'^\s*name:\s*"([^"]+)"', p.read_text(errors="replace"), re.M):
                self.index.setdefault(name, p)

    def blueprint(self, path):
        if path not in self.parsed:
            self.parsed[path] = Selecting(path)
        return self.parsed[path]

    def module(self, name):
        """(the module with all its defaults, its folder), or None."""
        path = self.index.get(name)
        found = path and self.blueprint(path).modules.get(name)
        if not found:
            return None
        m = merge({}, found)
        for d in m.pop("defaults", []):
            if parent := self.module(d):
                merge(m, {k: v for k, v in parent[0].items() if k not in ("name", "type")})
        return m, path.parent
