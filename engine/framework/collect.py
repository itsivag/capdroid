"""Which sources Android's build would give to a library: it follows filegroups, static libraries,
AIDL interfaces, aconfig libraries and the genrules, over all the Android.bp files."""
import re
from pathlib import Path

# Made here from the code that uses them, not by the module.
LATER = ("statslog-", "systemfeatures-gen-srcs", "remote-color-resources", "audio_policy_configuration", "apex-info-list", "expresslog-catalog")


class Sources:
    def __init__(self, tree, seen=()):
        self.tree = tree
        self.seen = set(seen)
        self.java, self.aconfig, self.sysprop, self.logtags, self.jarjar = {}, {}, {}, {}, {}
        self.aidl = {}    # file -> extra arguments for aidl
        self.proto = []   # (files, type, include folders)
        self.genrules, self.missing = set(), {}

    def file(self, path, aidl=()):
        kind = {".java": self.java, ".aconfig": self.aconfig, ".sysprop": self.sysprop, ".logtags": self.logtags}.get(path.suffix)
        if kind is not None:
            kind.setdefault(path)
        elif path.suffix == ".aidl":
            self.aidl.setdefault(path, list(aidl))

    def expand(self, module, folder, keys=("srcs", "device_common_srcs", "device_first_srcs")):
        """The files of a module's lists, following ":name" into other modules."""
        parts = [module, module.get("target", {}).get("android", {}), module.get("arch", {}).get("arm64", {})]
        drop = {f for p in parts for s in p.get("exclude_srcs", []) if not s.startswith(":") for f in folder.glob(s)}
        for ref in [s for p in parts for s in p.get("exclude_srcs", []) if s.startswith(":")]:
            drop |= set(self.files_of(ref[1:].split("{")[0]))
        for p in parts:
            for key in keys:
                for s in p.get(key, []):
                    if s.startswith(":"):
                        yield from self.files_of(s[1:].split("{")[0])
                    elif "*" in s:
                        yield from (f for f in sorted(folder.glob(s)) if f not in drop)
                    elif (folder / s) not in drop:
                        yield folder / s

    def files_of(self, name):
        """The files of a filegroup (or of whatever a ":name" means)."""
        found = self.tree.module(name)
        if not found:
            self.library(name)
            return
        module, folder = found
        kind = module["type"]
        if name.startswith(LATER):
            self.genrules.add(name)
        elif "soong_config_variables" in module:
            # What a release flag chooses; conditions_default is often a stand-in for a class of a module.
            flags = self.tree.blueprint(self.tree.index[name]).flags
            for variable, cases in module["soong_config_variables"].items():
                value = flags.get(variable.upper())
                chosen = {k: [s.replace("%s", str(value)) for s in v] if isinstance(v, list) else v for k, v in cases.items()}
                yield from self.expand(chosen if value else cases.get("conditions_default", {}), folder)
        elif kind in ("aconfig_declarations_group", "java_aconfig_library"):
            self.library(name)
        elif kind in ("filegroup", "java_library", "java_library_static"):
            yield from self.expand(module, folder)
        elif kind == "aidl_library":
            yield from self.expand(module, folder, ("srcs", "hdrs"))
        elif kind == "gensrcs" and "javastream" in module.get("cmd", ""):
            self.proto.append((list(self.expand(module, folder)), "stream", []))
        else:
            self.genrules.add(name)

    def library(self, name, by=""):
        if name in self.seen:
            return
        self.seen.add(name)
        if name.startswith(LATER):
            self.genrules.add(name)
            return
        found = self.tree.module(name)
        if not found:
            self.aidl_interface(name, by)
            return
        module, folder = found
        kind = module["type"]
        if kind == "java_aconfig_library":
            declarations = self.tree.module(module["aconfig_declarations"])
            if declarations:
                for f in self.expand(*declarations):
                    self.file(f)
            else:
                self.missing[module["aconfig_declarations"]] = name
        elif kind == "aconfig_declarations_group":
            for n in module.get("java_aconfig_libraries", []) + module.get("aconfig_declarations_groups", []):
                self.library(n, name)
        elif kind == "sysprop_library":
            for f in self.expand(module, folder):
                self.file(f)
        elif kind in ("java_library", "java_library_static", "java_sdk_library", "android_library", "filegroup"):
            if rules := module.get("jarjar_rules"):
                path = self.files_of(rules[1:]) if rules.startswith(":") else [folder / rules]
                self.jarjar.update(dict.fromkeys(path))
            files = list(self.expand(module, folder))
            protos = [f for f in files if f.suffix == ".proto"]
            if protos:
                options = module.get("proto", {})
                include = [folder] if options.get("canonical_path_from_root") is False else []
                include += [folder / d for d in options.get("local_include_dirs", [])]
                include += [self.tree.src / d for d in options.get("include_dirs", [])]
                runtime = options.get("type", "lite")
                self.proto.append((protos, runtime, include))
                if runtime in ("lite", "nano"):
                    self.library(f"libprotobuf-java-{runtime}", name)
            for f in files:
                self.file(f)
            android = module.get("target", {}).get("android", {})
            for n in module.get("static_libs", []) + module.get("impl_only_static_libs", []) + android.get("static_libs", []):
                self.library(n, name)
        else:
            list(map(self.file, self.files_of(name)))

    def aidl_interface(self, name, by):
        """name-java, name-V3-java, name-V3-java-source: the Java of an aidl_interface."""
        m = re.fullmatch(r"(.+?)(?:-V(\d+))?-java(?:-source)?", name)
        found = m and self.tree.module(m[1])
        if not found or found[0]["type"] != "aidl_interface":
            self.missing[name] = by
            return
        module, folder = found
        version, args = m[2], []
        root = folder / module.get("local_include_dir", "")
        frozen = version and folder / "aidl_api" / m[1] / version
        stable = not module.get("unstable")
        if stable and version:
            args += ["--structured", "--version", version]
            hashed = frozen / ".hash"
            args += ["--hash", hashed.read_text().split()[-1] if hashed.exists() else "notfrozen"]
        if module.get("stability"):
            args += ["--stability", module["stability"]]
        if frozen and frozen.is_dir():
            files = sorted(frozen.rglob("*.aidl"))
        else:
            files = [f for f in self.expand({"srcs": module.get("srcs", [])}, folder)]
        for f in files:
            self.file(f, args)
        for n in module.get("imports", []) + module.get("defaults_imports", []):
            self.library(n + "-java", name)
