"""The Java of the HIDL interfaces that the framework still names, from their .hal files: constants, enums,
structs and method signatures as hidl-gen declares them. Nothing reaches a HAL: getService() throws."""
import re

PRIMITIVE = {"bool": "boolean", "int8_t": "byte", "uint8_t": "byte", "int16_t": "short", "uint16_t": "short",
             "int32_t": "int", "uint32_t": "int", "int64_t": "long", "uint64_t": "long", "float": "float",
             "double": "double", "string": "String", "handle": "android.os.NativeHandle", "memory": "android.os.HidlMemory",
             "pointer": "long", "death_recipient": "android.os.IHwBinder.DeathRecipient",
             "interface": "android.hidl.base.V1_0.IBase"}
BOXED = {"boolean": "Boolean", "byte": "Byte", "short": "Short", "int": "Integer", "long": "Long", "float": "Float", "double": "Double"}
TOKEN = re.compile(r'/\*.*?\*/|//[^\n]*|("(?:\\.|[^"\\])*"|[\w.@]+(?:::[\w.]+)*(?::\w+)?|::[\w.]+|<<|>>|\S)', re.S)


class Type:
    def __init__(self, kind, name, package, parent=None):
        self.kind, self.name, self.package, self.parent = kind, name, package, parent
        self.nested, self.members, self.base, self.export = [], [], None, None

    def java(self):
        outer = self.parent.java() if self.parent else self.package
        return f"{outer}.{self.name}"


class Hal:
    def __init__(self, roots):
        """roots: "android.hardware" -> folder, as hidl_package_root gives them."""
        self.roots, self.packages = roots, {}

    def folder(self, package):
        name, version = package.split("@")
        for root, folder in self.roots.items():
            if name.startswith(root + "."):
                return folder / name[len(root) + 1:].replace(".", "/") / version

    def load(self, package):
        if package not in self.packages:
            types = self.packages[package] = []
            folder = self.folder(package)
            for f in sorted(folder.glob("*.hal")) if folder else []:
                self.parse(f, package, types)
        return self.packages[package]

    def parse(self, path, package, out):
        t = [m for m in TOKEN.findall(path.read_text()) if m]
        at = 0

        def take():
            nonlocal at
            at += 1
            return t[at - 1]

        def skip_group(open_, close):
            nonlocal at
            depth = 0
            while True:
                word = take()
                depth += (word == open_) - (word == close)
                if not depth:
                    return

        def annotations():
            nonlocal at
            export = None
            while at < len(t) and re.match(r"@[A-Za-z_]", t[at]):  # "@1.0::T" is a type
                name = take()
                if at < len(t) and t[at] == "(":
                    start = at
                    skip_group("(", ")")
                    if name == "@export":
                        args = "".join(t[start:at])
                        export = m[1] if (m := re.search(r'value_prefix="(\w*)"', args)) else ""
            return export

        def type_ref():
            nonlocal at
            name = take()
            if at < len(t) and t[at] == "<":
                take()
                inner = type_ref()
                take()
                name = (name, inner)
            while at < len(t) and t[at] == "[":
                take()
                while take() != "]":
                    pass
                name = ("array", name)
            return name

        def params():
            take()  # (
            found = []
            while t[at] != ")":
                annotations()
                kind = type_ref()
                found.append((kind, take()))
                if t[at] == ",":
                    take()
            take()
            return found

        def declaration(parent, into):
            nonlocal at
            export = annotations()
            word = take()
            if word in ("package", "import"):
                while take() != ";":
                    pass
                return
            if word == "typedef":
                target, name = type_ref(), take()
                take()
                d = Type("typedef", name, package, parent)
                d.base = target
                into.append(d)
                return
            if word in ("enum", "struct", "union", "safe_union", "interface"):
                d = Type("struct" if word.endswith("union") else word, take(), package, parent)
                d.export = export
                into.append(d)
                if t[at] in (":", "extends"):
                    take()
                    d.base = take()
                take()  # {
                while t[at] != "}":
                    if d.kind == "enum":
                        annotations()
                        name, value = take(), []
                        if t[at] == "=":
                            take()
                            depth = 0
                            while depth or t[at] not in (",", "}"):
                                depth += (t[at] == "(") - (t[at] == ")")
                                value.append(take())
                        d.members.append((name, value))
                        if t[at] == ",":
                            take()
                    else:
                        declaration(d, d.nested)
                take()
                if at < len(t) and t[at] == ";":
                    take()
                return
            # A field or a method of the parent.
            at -= 1
            if t[at] == "oneway":
                take()
            if t[at + 1] == "(":
                name, args, results = take(), params(), []
                if t[at] == "generates":
                    take()
                    results = params()
                take()
                parent.members.append(("method", name, args, results))
            else:
                kind, name = type_ref(), take()
                while t[at] == "[":
                    skip_group("[", "]")
                    kind = ("array", kind)
                take()  # ;
                parent.members.append(("field", name, kind))

        while at < len(t):
            declaration(None, out)

    # Names

    def find(self, name, scope):
        """The declared type that this name means, seen from the type "scope"."""
        package = scope.package
        if "::" in name or "@" in name:
            prefix, _, name = name.rpartition("::") if "::" in name else (name, "", "")
            if prefix.startswith("@"):
                prefix = package.split("@")[0] + prefix
            if prefix:
                package = prefix if "." in prefix.split("@")[0] else f"{package.split('@')[0]}{prefix}"
        parts = name.split(".")
        at = scope
        while at and package == scope.package:
            for d in at.nested:
                if d.name == parts[0]:
                    return self.descend(d, parts[1:])
            at = at.parent
        for where in [package] + ([] if package != scope.package else self.imports(package)):
            for d in self.load(where):
                if d.name == parts[0]:
                    return self.descend(d, parts[1:])
                for inner in d.nested:  # "import ...::DebugInfo.Architecture" makes the inner name known
                    if inner.name == parts[0]:
                        return self.descend(inner, parts[1:])

    def descend(self, d, parts):
        for p in parts:
            d = next(x for x in d.nested if x.name == p)
        return d

    def imports(self, package):
        folder = self.folder(package)
        found = []
        for f in folder.glob("*.hal"):
            for name in re.findall(r"^import\s+([\w.]*@[\d.]+)", f.read_text(), re.M):
                name = package.split("@")[0] + name if name.startswith("@") else name
                if name not in found:
                    found.append(name)
        return found + ["android.hidl.base@1.0"]

    def java_type(self, ref, scope, boxed=False):
        if isinstance(ref, tuple):
            outer, inner = ref
            if outer == "vec":
                return f"java.util.ArrayList<{self.java_type(inner, scope, True)}>"
            if outer == "array":
                return f"{self.java_type(inner, scope)}[]"
            if outer == "bitfield":
                return self.java_type(self.find(inner, scope).base, scope, boxed)
            return "android.os.NativeHandle"  # fmq_sync and its like
        if ref in PRIMITIVE:
            name = PRIMITIVE[ref]
        else:
            d = self.find(ref, scope)
            if d is None:
                raise SystemExit(f"hal.py: {ref} is not declared ({scope.java()})")
            if d.kind == "enum":
                return self.java_type(d.base, d, boxed)
            if d.kind == "typedef":
                return self.java_type(d.base, d.parent or d, boxed)
            return java_package(d.package) + d.java()[len(d.package):]
        return BOXED.get(name, name) if boxed else name

    # Output

    def values(self, enum):
        """[(name, value)], those of the enum it extends first."""
        out = self.values(self.find(enum.base, enum)) if enum.base not in PRIMITIVE else []
        known = dict(out)
        next_value = out[-1][1] + 1 if out else 0
        for name, words in enum.members:
            if words:
                text = " ".join(words)
                text = re.sub(r"\b([\w.@]+):(\w+)", lambda m: str(dict(self.values(self.find(m[1], enum)))[m[2]]), text)
                text = re.sub(r"\b(0x[0-9a-fA-F]+|\d+)[uUlL]*\b", r"\1", text)
                next_value = eval(re.sub(r"\b[A-Za-z_]\w*\b", lambda m: str(known[m[0]]), text))
            out.append((name, next_value))
            known[name] = next_value
            next_value += 1
        return out

    def primitive(self, enum):
        return self.primitive(self.find(enum.base, enum)) if enum.base not in PRIMITIVE else PRIMITIVE[enum.base]

    def constant(self, name, value, kind):
        value &= (1 << {"byte": 8, "short": 16, "int": 32, "long": 64}[kind]) - 1
        return f"public static final {kind} {name} = ({kind}) {value}L;"

    def body(self, d, nested):
        static = "static " if nested else ""
        if d.kind == "enum":
            kind = self.primitive(d)
            lines = [self.constant(n, v, kind) for n, v in self.values(d)]
            return (f"public {static}final class {d.name} {{\n" + "\n".join(lines) +
                    f"\npublic static String toString({kind} o) {{ return String.valueOf(o); }}\n"
                    f"public static String dumpBitfield({kind} o) {{ return String.valueOf(o); }}\n}}\n")
        if d.kind == "typedef":
            return ""
        inner = "".join(self.body(x, True) for x in d.nested)
        if d.kind == "struct":
            fields = ""
            for _, name, ref in d.members:
                kind = self.java_type(ref, d)
                value = f" = new {kind}()" if kind.startswith("java.util.") else ' = ""' if kind == "String" else ""
                fields += f"public {kind} {name}{value};\n"
            return f"public {static}final class {d.name} {{\n{inner}{fields}}}\n"
        return self.interface(d, inner, static)

    def methods(self, d):
        """The interface's own methods and those of the interfaces it extends."""
        base = d.base or (None if d.package == "android.hidl.base@1.0" else "android.hidl.base@1.0::IBase")
        out = self.methods(self.find(base, d)) if base else []
        return out + [(d, m) for m in d.members if m[0] == "method"]

    def interface(self, d, inner, static):
        me = java_package(d.package) + d.java()[len(d.package):]
        base = d.base or (None if d.name == "IBase" else "android.hidl.base@1.0::IBase")
        extends = self.java_type(base, d) if base else "android.os.IHwInterface"
        declared, stubbed, callbacks = "", "", ""
        for owner, (_, name, args, results) in self.methods(d):
            params = [f"{self.java_type(k, owner)} {n}" for k, n in args]
            returns = "void"
            if len(results) == 1:
                returns = self.java_type(results[0][0], owner)
            elif results:
                params.append(f"{name}Callback _hidl_cb")
                if owner is d:
                    values = ", ".join(f"{self.java_type(k, owner)} {n}" for k, n in results)
                    callbacks += f"@FunctionalInterface public interface {name}Callback {{ void onValues({values}); }}\n"
            signature = f"{returns} {name}({', '.join(params)}) throws android.os.RemoteException"
            stubbed += f"@Override public {signature} {{ throw new UnsupportedOperationException(\"no HAL\"); }}\n"
            if owner is d:
                declared += f"{signature};\n"
        fail = 'throw new UnsupportedOperationException("no HIDL HAL here");'
        getters = "".join(f"static {me} getService({p}) throws android.os.RemoteException {{ {fail} }}\n"
                          for p in ("", "boolean retry", "String serviceName", "String serviceName, boolean retry"))
        return (f"public {static}interface {d.name} extends {extends} {{\n{inner}{declared}{callbacks}"
                f"String kInterfaceName = \"{d.package}::{d.name}\";\n"
                f"static {me} asInterface(android.os.IHwBinder binder) {{ {fail} }}\n"
                f"static {me} castFrom(android.os.IHwInterface iface) {{ return iface instanceof {me} ? ({me}) iface : null; }}\n"
                f"{getters}"
                f"abstract class Stub extends android.os.HwBinder implements {me} {{\n"
                "@Override public void ping() {}\n"
                "@Override public android.os.IHwInterface queryLocalInterface(String descriptor) { return kInterfaceName.equals(descriptor) ? this : null; }\n"
                f"@Override public java.util.ArrayList<String> interfaceChain() {{ return new java.util.ArrayList<>(java.util.List.of({me}.kInterfaceName)); }}\n"
                f"@Override public String interfaceDescriptor() {{ return {me}.kInterfaceName; }}\n"
                "@Override public java.util.ArrayList<byte[]> getHashChain() { return new java.util.ArrayList<>(); }\n"
                "@Override public void setHALInstrumentation() {}\n"
                "@Override public void notifySyspropsChanged() {}\n"
                "@Override public boolean linkToDeath(android.os.IHwBinder.DeathRecipient recipient, long cookie) { return true; }\n"
                "@Override public boolean unlinkToDeath(android.os.IHwBinder.DeathRecipient recipient) { return true; }\n"
                "@Override public void debug(android.os.NativeHandle fd, java.util.ArrayList<String> options) {}\n"
                "@Override public android.hidl.base.V1_0.DebugInfo getDebugInfo() { return new android.hidl.base.V1_0.DebugInfo(); }\n"
                f"@Override public android.os.IHwBinder asBinder() {{ return this; }}\n"
                f"@Override public void onTransact(int code, android.os.HwParcel request, android.os.HwParcel reply, int flags) "
                f"throws android.os.RemoteException {{ {fail} }}\n}}\n"
                f"final class Proxy implements {me} {{\n@Override public android.os.IHwBinder asBinder() {{ return null; }}\n{stubbed}}}\n}}\n")

    def constants(self, package):
        """The Constants class of a "-java-constants" library: what the package exports."""
        lines = []

        def walk(types):
            for d in types:
                if d.kind == "enum" and d.export is not None:
                    kind = self.primitive(d)
                    lines.extend(self.constant(d.export + n, v, kind) for n, v in self.values(d)
                                 if not any(f" {d.export + n} =" in line for line in lines))
                walk(d.nested)

        walk(self.load(package))
        # Constants.PortDataRole.HOST and the like name the values without the export prefix.
        for d in self.load(package):
            if d.kind == "enum":
                lines.append(self.body(d, True))
        return "public final class Constants {\n" + "\n".join(lines) + "\n}\n"


def java_package(package):
    name, version = package.split("@")
    return f"{name}.V{version.replace('.', '_')}"


def sources(src, names):
    """Java for every package of the referenced "android.x.y.V1_0.Name" names, and for what those use."""
    hal = Hal({"android.hardware": src / "hardware/interfaces", "android.hidl": src / "system/libhidl/transport"})
    constants, packages = set(), []
    for name in sorted(names):
        m = re.fullmatch(r"(android\.[\w.]+?)\.V(\d+)_(\d+)\.(\w+).*", name)
        package = f"{m[1]}@{m[2]}.{m[3]}"
        if m[4] == "Constants":
            constants.add(package)
        elif package not in packages:
            packages.append(package)
    out = {f"{java_package(p)}.Constants": f"package {java_package(p)};\n{hal.constants(p)}" for p in constants}
    for package in packages:  # grows as types are used
        for d in hal.load(package):
            if d.kind != "typedef":
                out[f"{java_package(package)}.{d.name}"] = f"package {java_package(package)};\n{hal.body(d, False)}"
        packages += [p for p in hal.packages if p not in packages and p not in constants]
    return out
