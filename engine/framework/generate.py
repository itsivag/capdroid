"""The sources that Android's build makes on the way: aconfig flags, system properties, event log tags,
RoSystemFeatures and the telemetry classes (which record nothing here)."""
import re
from pathlib import Path

from soong import release_configs


def camel(name, first=False):
    out = "".join(w[:1].upper() + w[1:] for w in re.split(r"[_.\-]", name) if w)
    return out if first else out[:1].lower() + out[1:]


def flag_values(release):
    """"package.name" -> True when the release enables it."""
    out = {}
    for config in release_configs(release):
        for f in sorted((release / "aconfig" / config).rglob("*.textproto")):
            for block in re.findall(r"flag_value\s*\{(.*?)\}", f.read_text(), re.S):
                package, name, state = (re.search(rf'{k}:\s*"?([\w.]+)', block) for k in ("package", "name", "state"))
                out[f"{package[1]}.{name[1]}"] = state[1] == "ENABLED"
    return out


def aconfig_declarations(files):
    """package -> the flags that these .aconfig files declare."""
    out = {}
    for f in files:
        text = re.sub(r"(?m)^\s*#.*$", "", f.read_text())
        package = re.search(r'^\s*package:\s*"([\w.]+)"', text, re.M)
        if package:
            names = out.setdefault(package[1], [])
            names += [n for n in re.findall(r'\bflag\s*\{[^{}]*?\bname:\s*"(\w+)"', text) if n not in names]
    return out


def flags(package, names, values):
    """Flags, FeatureFlags and the implementations that code may name."""
    value = {n: "true" if values.get(f"{package}.{n}") else "false" for n in names}
    head = f"package {package};\n"
    constants = "".join(f'    public static final String FLAG_{n.upper()} = "{package}.{n}";\n' for n in names)
    static = "".join(f"    public static boolean {camel(n)}() {{ return {value[n]}; }}\n" for n in names)
    interface = "".join(f"    boolean {camel(n)}();\n" for n in names)
    methods = "".join(f"    @Override public boolean {camel(n)}() {{ return {value[n]}; }}\n" for n in names)
    fake = "".join(f"    @Override public boolean {camel(n)}() {{ return get(Flags.FLAG_{n.upper()}); }}\n" for n in names)
    return {
        "Flags": f"{head}public final class Flags {{\n{constants}{static}}}\n",
        "FeatureFlags": f"{head}public interface FeatureFlags {{\n{interface}}}\n",
        "FeatureFlagsImpl": f"{head}public final class FeatureFlagsImpl implements FeatureFlags {{\n{methods}}}\n",
        "FakeFeatureFlagsImpl": f"{head}public class FakeFeatureFlagsImpl implements FeatureFlags {{\n"
                                "    private final java.util.Map<String, Boolean> set = new java.util.HashMap<>();\n"
                                "    public FakeFeatureFlagsImpl() {}\n"
                                "    public FakeFeatureFlagsImpl(FeatureFlags defaults) {}\n"
                                "    public void setFlag(String flag, boolean value) { set.put(flag, value); }\n"
                                "    public void resetAll() { set.clear(); }\n"
                                "    private boolean get(String flag) { return set.getOrDefault(flag, false); }\n"
                                f"{fake}}}\n",
    }


def sysprop(path):
    """What sysprop_java_gen makes of one .sysprop file: (class name, source)."""
    text = re.sub(r"(?m)^\s*#.*$", "", path.read_text())
    module = re.search(r'module:\s*"([\w.]+)"', text)[1]
    package, _, name = module.rpartition(".")
    java = {"Boolean": "Boolean", "Integer": "Integer", "UInt": "Integer", "Long": "Long", "ULong": "Long",
            "Double": "Double", "String": "String"}
    parse = {"Boolean": '"1".equals(s) || "true".equals(s) ? Boolean.TRUE : "0".equals(s) || "false".equals(s) ? Boolean.FALSE : null',
             "Integer": "Integer.valueOf(s)", "UInt": "Integer.valueOf(Integer.parseUnsignedInt(s))",
             "Long": "Long.valueOf(s)", "ULong": "Long.valueOf(Long.parseUnsignedLong(s))",
             "Double": "Double.valueOf(s)", "String": "s"}
    body = []
    for block in re.findall(r"(?m)^prop\s*\{(.*?)^\}", text, re.S):
        get = lambda k: (m := re.search(rf'\b{k}:\s*"?([^"\n]*)"?', block)) and m[1].strip()
        api, kind, prop = get("api_name"), get("type"), get("prop_name")
        is_list = kind.endswith("List")
        kind = kind.removesuffix("List")
        method = api
        if kind == "Enum":
            item = f"{method}_values"
            values = get("enum_values").split("|")
            members = ",\n".join(f'        {v.upper().replace("-", "_").replace(".", "_")}("{v}")' for v in values)
            body.append(f"    public static enum {item} {{\n{members};\n        private final String text;\n"
                        f"        {item}(String t) {{ text = t; }}\n        public String getPropValue() {{ return text; }}\n    }}\n")
            convert = f"for ({item} v : {item}.values()) if (v.getPropValue().equals(s)) return v;\n        return null;"
            render = "v.getPropValue()"
        else:
            item = java[kind]
            convert = f"try {{ return {parse[kind]}; }} catch (IllegalArgumentException e) {{ return null; }}"
            render = '(v ? "true" : "false")' if kind == "Boolean" else "String.valueOf(v)"
        body.append(f"    private static {item} parse_{method}(String s) {{\n        {convert}\n    }}\n")
        if is_list:
            body.append(f"""    public static java.util.List<{item}> {method}() {{
        java.util.List<{item}> out = new java.util.ArrayList<>();
        String all = android.os.SystemProperties.get("{prop}");
        if (!all.isEmpty()) for (String s : all.split(",")) out.add(parse_{method}(s));
        return out;
    }}
""")
        else:
            body.append(f"""    public static java.util.Optional<{item}> {method}() {{
        String s = android.os.SystemProperties.get("{prop}");
        return java.util.Optional.ofNullable(s.isEmpty() ? null : parse_{method}(s));
    }}
""")
        if get("access") != "Readonly":
            if is_list:
                body.append(f"""    public static void {method}(java.util.List<{item}> value) {{
        StringBuilder out = new StringBuilder();
        for ({item} v : value) out.append(out.length() > 0 ? "," : "").append(v == null ? "" : {render});
        android.os.SystemProperties.set("{prop}", out.toString());
    }}
""")
            else:
                body.append(f"""    public static void {method}({item} v) {{
        android.os.SystemProperties.set("{prop}", v == null ? "" : {render});
    }}
""")
    return module, f"package {package};\npublic final class {name} {{\n    private {name}() {{}}\n{''.join(body)}}}\n"


def logtags(path):
    """(class name, source) of one .logtags file."""
    package, tags = None, []
    for line in path.read_text().splitlines():
        line = line.strip()
        if line.startswith("option java_package"):
            package = line.split()[2]
        elif m := re.match(r"(\d+)\s+(\S+)\s*(.*)$", line):
            tags.append((int(m[1]), m[2], re.findall(r"\(([^)|]+)\|(\d)[^)]*\)", m[3])))
    types = {"1": "int", "2": "long", "3": "String", "4": "Object[]", "5": "float"}
    name = camel(path.stem, True)
    body = []
    for number, tag, args in tags:
        constant = re.sub(r"\W", "_", tag).upper()
        params = ", ".join(f"{types[t]} {camel(n.strip().replace(' ', '_'))}_{i}" for i, (n, t) in enumerate(args))
        values = ", ".join(f"{camel(n.strip().replace(' ', '_'))}_{i}" for i, (n, t) in enumerate(args))
        if len(args) == 1 and args[0][1] == "4":
            values = f"(Object) {values}"
        body.append(f"    public static final int {constant} = {number};\n"
                    f"    public static void write{camel(re.sub(r'[^A-Za-z0-9]', '_', tag), True)}({params}) {{\n"
                    f"        android.util.EventLog.writeEvent({constant}{', ' + values if values else ''});\n    }}\n")
    return f"{package}.{name}", f"package {package};\npublic class {name} {{\n    private {name}() {{}}\n{''.join(body)}}}\n"


def used(name, sources):
    """(constants, methods) that the code takes from the class of this simple name."""
    constants, methods = set(), set()
    for f in sources:
        text = f.read_text(errors="replace")
        if name not in text:
            continue
        found = re.findall(rf"\b{name}\s*\.\s*(\w+)\b(\s*\()?", text)
        found += re.findall(rf"^import static [\w.]+\.{name}\.(\w+);()", text, re.M)
        for member, call in found:
            (methods if call else constants).add(member)
    return constants - {"class"}, methods


def telemetry(package, name, sources):
    """A stats log class with every constant and method that is used. It records nothing."""
    constants, methods = used(name, sources)
    methods |= {"write"}
    body = "".join(f"    public static final int {c} = {i};\n" for i, c in enumerate(sorted(constants - methods), 1))
    for m in sorted(methods):
        if m.startswith("buildStatsEvent"):
            body += f"    public static android.util.StatsEvent {m}(Object... args) {{\n        return android.util.StatsEvent.newBuilder().setAtomId(1).build();\n    }}\n"
        else:
            body += f"    public static void {m}(Object... args) {{}}\n"
    return f"package {package};\npublic class {name} {{\n{body}}}\n"


def system_features(sources):
    """RoSystemFeatures for a build that fixes no features: every question goes to the package manager."""
    _, methods = used("RoSystemFeatures", sources)
    body = ""
    for m in sorted(methods):
        if m.startswith("hasFeature"):
            feature = re.sub(r"(?<!^)(?=[A-Z])", "_", m[len("hasFeature"):]).upper()
            body += (f"    public static boolean {m}(android.content.Context context) {{\n"
                     f"        return context.getPackageManager().hasSystemFeature(android.content.pm.PackageManager.FEATURE_{feature});\n    }}\n")
    return ("package com.android.internal.pm;\npublic final class RoSystemFeatures {\n" + body +
            "    public static Boolean maybeHasFeature(String featureName, int version) { return null; }\n"
            "    public static android.util.ArrayMap<String, android.content.pm.FeatureInfo> getReadOnlySystemEnabledFeatures() {\n"
            "        return new android.util.ArrayMap<>();\n    }\n}\n")


def xsd_enum(path, name, package, type_name):
    """The enum that xsdc makes of a simple type of an XML schema."""
    body = re.search(rf'<xs:simpleType name="{type_name}">(.*?)</xs:simpleType>', path.read_text(), re.S)[1]
    values = re.findall(r'<xs:enumeration value="(\w+)"', body)
    members = ",\n".join(f'    {v}("{v}")' for v in values)
    return (f"package {package};\npublic enum {name} {{\n{members};\n    private final String rawName;\n"
            f"    {name}(String rawName) {{ this.rawName = rawName; }}\n    public String getRawName() {{ return rawName; }}\n"
            f"    static {name} fromString(String raw) {{\n        for ({name} v : values()) if (v.rawName.equals(raw)) return v;\n"
            f"        throw new IllegalArgumentException(raw);\n    }}\n}}\n")


def system_features_metadata(package_manager):
    """What systemfeatures-metadata-processor writes: a stable index of the SDK's features."""
    names = sorted(set(re.findall(r'@SdkConstant\(SdkConstantType\.FEATURE\)\s*(?:@\w+(?:\([^)]*\))?\s*)*public static final String \w+\s*=\s*"([^"]+)"',
                              package_manager.read_text())))
    cases = "".join(f'        case "{n}": return {i};\n' for i, n in enumerate(names))
    return ("package com.android.internal.pm;\npublic final class SystemFeaturesMetadata {\n"
            f"    public static final int SDK_FEATURE_COUNT = {len(names)};\n"
            "    public static int maybeGetSdkFeatureIndex(String featureName) {\n        switch (featureName) {\n"
            f"{cases}        default: return -1;\n        }}\n    }}\n}}\n")


def template(path, command=""):
    """A source that a genrule makes by putting values into a template with sed."""
    text = path.read_text()
    for old, new in re.findall(r"s/(@\w+)/(\w+)/g", command):
        text = text.replace(old, new)
    return text
