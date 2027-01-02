"""Reads Android.bp files, as much as the engine's build needs: which sources a library has on arm64."""
import re
from pathlib import Path

TOKEN = re.compile(r'\s*(?://[^\n]*|/\*.*?\*/|("(?:\\.|[^"\\])*"|`[^`]*`|\+=|[A-Za-z_][\w.]*|-?\d+|[{}\[\]():,=+]))', re.S)


def tokens(text):
    at, out = 0, []
    while at < len(text):
        m = TOKEN.match(text, at)
        if not m or m.end() == at:
            break
        at = m.end()
        if m.group(1):
            out.append(m.group(1))
    return out


def merge(a, b):
    """What Soong does with a default's properties: lists and text are joined, blocks merged."""
    for k, v in b.items():
        if isinstance(v, dict) and isinstance(a.get(k), dict):
            merge(a[k], v)
        elif isinstance(v, list) and isinstance(a.get(k), list):
            a[k] = v + a[k]
        elif k not in a:
            a[k] = merge({}, v) if isinstance(v, dict) else list(v) if isinstance(v, list) else v
    return a


class Blueprint:
    def __init__(self, path):
        self.dir, self.modules, self.names = Path(path).parent, {}, {}
        self.t, self.i = tokens(Path(path).read_text()), 0
        while self.i < len(self.t):
            word = self.next()
            if self.t[self.i] == "{":
                block = self.value()
                block["type"] = word
                self.modules[block.get("name")] = block
            elif self.t[self.i] in ("=", "+="):
                more = self.next() == "+="
                value = self.value()
                self.names[word] = self.names[word] + value if more else value

    def next(self):
        self.i += 1
        return self.t[self.i - 1]

    def value(self):
        left = self.one()
        while self.i < len(self.t) and self.t[self.i] == "+":
            self.i += 1
            right = self.one()
            left = left + right if type(left) is type(right) and not isinstance(left, dict) else left
        return left

    def one(self):
        t = self.next()
        if t == "{":
            out = {}
            while self.t[self.i] != "}":
                key = self.next()
                self.next()
                out[key.strip('"')] = self.value()
                if self.t[self.i] == ",":
                    self.i += 1
            self.i += 1
            return out
        if t == "[":
            out = []
            while self.t[self.i] != "]":
                v = self.value()
                out += v if isinstance(v, list) else [v]
                if self.t[self.i] == ",":
                    self.i += 1
            self.i += 1
            return out
        if t in ("true", "false"):
            return t == "true"
        if t[0] == '"':
            return t[1:-1].replace('\\"', '"')
        if self.i < len(self.t) and self.t[self.i] == "(":  # select(...), soong_config_variable(...): left out
            depth = 0
            while True:
                n = self.next()
                depth += (n == "(") - (n == ")")
                if not depth:
                    return []
        return self.names.get(t, t)

    def whole(self, name):
        """The module with its defaults from the same file."""
        m = merge({}, self.modules[name])
        for d in m.pop("defaults", []):
            if d in self.modules:
                merge(m, self.whole(d))
        return m

    def sources(self, name, arch="arm64", os=("host", "darwin", "not_windows"), codegen=("arm64",)):
        m = self.whole(name)
        parts = [m, m.get("arch", {}).get(arch, {})] + [m.get("target", {}).get(o, {}) for o in os]
        parts += [m.get("codegen", {}).get(c, {}) for c in codegen]
        out, drop = [], set()
        for p in parts:
            out += p.get("srcs", [])
            drop |= set(p.get("exclude_srcs", []))
        seen = []
        for s in out:
            if s in drop or s in seen:
                continue
            seen += [str(f.relative_to(self.dir)) for f in sorted(self.dir.glob(s))] if "*" in s else [s]
        return seen
