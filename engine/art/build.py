#!/usr/bin/env python3
"""Builds Android's runtime for Apple Silicon Macs from Android's public source.

    build.py SOURCE OUT [TARGET...]     TARGET: a library or program below, default all

SOURCE is the folder that fetch.sh filled and patched. Only what changed is compiled again."""
import concurrent.futures, os, re, shlex, shutil, subprocess, sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
from blueprint import Blueprint
import machasm

HERE = Path(__file__).resolve().parent
SRC, OUT = Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve()
GEN, ART = OUT / "gen", SRC / "art"
JOBS = int(os.environ.get("JOBS", os.cpu_count() - 1))
HEAP = 0x7000000000  # where the 4 GB for Java's objects start: macOS has no memory below 4 GB for a program

INCLUDES = [HERE / "darwin/include", GEN] + [SRC / p for p in """
 art/runtime art/libartbase art/libartbase/arch art/libdexfile art art/cmdline art/libelffile art/libprofile art/libartpalette/include
 art/libnativebridge/include art/libnativeloader/include art/sigchainlib art/compiler art/compiler/export art/libarttools/include
 art/libarttools art/disassembler art/dex2oat art/dex2oat/include art/libdexfile/external/include art/openjdkjvmti/include art/dt_fd_forward/export
 system/libbase/include system/logging/liblog/include system/libziparchive/include system/libziparchive/incfs_support/include
 libnativehelper/header_only_include libnativehelper/include libnativehelper/include_jni libnativehelper/include_platform
 libnativehelper/include_platform_header_only external/fmtlib/include external/dlmalloc external/tinyxml2 external/lz4/lib
 external/lzma/C external/cpu_features/include external/vixl/src external/vixl/src/aarch64 system/core/libcutils/include
 system/core/libutils/include system/core/libsystem/include art/tools/cpp-define-generator external/googletest/googletest/include""".split()]
DEFINES = [f"-D{d}" for d in f"""ART_ENABLE_CODEGEN_arm64 ART_DEFAULT_GC_TYPE_IS_CMS ART_PAGE_SIZE_AGNOSTIC=1 USE_D8_DESUGAR=1 NDEBUG
 ART_STACK_OVERFLOW_GAP_arm=8192 ART_STACK_OVERFLOW_GAP_arm64=8192 ART_STACK_OVERFLOW_GAP_riscv64=8192 ART_STACK_OVERFLOW_GAP_x86=8192
 ART_STACK_OVERFLOW_GAP_x86_64=8192 ART_FRAME_SIZE_LIMIT=1744 ART_BASE_ADDRESS={HEAP + 0x70000000:#x}
 ART_BASE_ADDRESS_MIN_DELTA=-0x1000000 ART_BASE_ADDRESS_MAX_DELTA=0x1000000 ART_HEAP_BASE={HEAP:#x}
 VIXL_INCLUDE_TARGET_A64 VIXL_CODE_BUFFER_MALLOC FMT_HEADER_ONLY=0 BUILDING_LIBART=1 _DARWIN_C_SOURCE __STDC_FORMAT_MACROS
 __STDC_CONSTANT_MACROS ZLIB_CONST _7ZIP_ST Z7_ST HAVE_SYSCTLBYNAME""".split()] + ['-DART_CLANG_PATH="clang"']
COMMON = ["-arch", "arm64", "-mmacosx-version-min=14.4", "-O2", "-g1", "-fPIC", "-ffixed-x18", "-fno-omit-frame-pointer", "-ftrivial-auto-var-init=zero",
          "-fvisibility=default", "-w", "-ferror-limit=30", "-include", str(HERE / "darwin/include/capdroid_darwin.h")]
CXX = ["-std=gnu++20", "-fno-rtti", "-fstrict-aliasing", "-Wthread-safety"]


def flags_header(package, sources, on=()):
    """What Android's aconfig makes of the declared flags. All are fixed, and off unless named here."""
    names = [n for s in sources for n in re.findall(r'^\s*name:\s*"(\w+)"', Path(s).read_text(), re.M)]
    space = "::".join(package.split("."))
    one = package.replace(".", "_")
    lines = ["#pragma once"]
    for n in names:
        value = "true" if n in on else "false"
        lines.append(f"#define {(one + '_' + n).upper()} {value}")
        lines.append(f"namespace {space} {{ inline constexpr bool {n}() {{ return {value}; }} }}")
        lines.append(f"static inline bool {one}_{n}(void) {{ return {value}; }}")
    write(GEN / f"{one}.h", "\n".join(lines) + "\n")


def jdwp_header():
    """The numbers of the debugger's protocol, which Android makes from its description with a tool of its own."""
    source, classes = SRC / "external/oj-libjdwp/make", GEN / "jdwp/classes"
    jdk = Path(os.environ.get("JAVA_HOME") or subprocess.run(["/usr/libexec/java_home", "-v", "21"], capture_output=True, text=True).stdout.strip())
    classes.mkdir(parents=True, exist_ok=True)
    subprocess.run([jdk / "bin/javac", "-nowarn", "-d", classes, *sorted((source / "src/classes/build/tools/jdwpgen").glob("*.java"))], capture_output=True, check=True)
    made = GEN / "jdwp/JDWPCommands.h.new"
    subprocess.run([jdk / "bin/java", "-cp", classes, "build.tools.jdwpgen.Main", source / "data/jdwp/jdwp.spec", "-include", made], capture_output=True, check=True)
    write(GEN / "jdwp/JDWPCommands.h", made.read_text())


def write(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    if not path.exists() or path.read_text() != text:
        path.write_text(text)


def generate():
    flags = ART / "build/flags"
    flags_header("com.android.art.flags", [flags / "art-flags.aconfig"])
    flags_header("com.android.art.rw.flags", [flags / "art-rw-flags.aconfig"])
    made = {}
    for folder, module, root in (("runtime", "art_operator_srcs", "runtime"), ("compiler", "art_compiler_operator_srcs", "compiler"),
                                 ("libartbase", "art_libartbase_operator_srcs", "libartbase"), ("libdexfile", "dexfile_operator_srcs", "libdexfile"),
                                 ("dex2oat", "art_dex2oat_operator_srcs", "dex2oat")):
        made[folder] = []
        for s in Blueprint(ART / folder / "Android.bp").sources(module):
            to = GEN / "operators" / folder / (s + ".operator_out.cc")
            text = subprocess.run([sys.executable, ART / "tools/generate_operator_out.py", ART / root, ART / folder / s],
                                  capture_output=True, text=True, check=True).stdout
            write(to, text)
            made[folder].append(to)
    mterp = GEN / "mterp_arm64ng.S"
    parts = sorted((ART / "runtime/interpreter/mterp/arm64ng").glob("*.S"))
    subprocess.run([sys.executable, ART / "runtime/interpreter/mterp/gen_mterp.py", str(mterp) + ".new", *map(str, parts)], check=True)
    write(mterp, Path(str(mterp) + ".new").read_text())
    return made, mterp


def compile_one(source, extra=(), depend=()):
    source = Path(source)
    base = source.relative_to(SRC) if source.is_relative_to(SRC) else Path("own") / source.relative_to(GEN if source.is_relative_to(GEN) else HERE)
    obj = OUT / "obj" / (str(base) + ".o")
    dep = obj.with_suffix(".d")
    asm, c = source.suffix == ".S", source.suffix == ".c"
    args = ["clang" if c or asm else "clang++", *COMMON, *([] if c or asm else CXX), *DEFINES, *extra,
            *[f"-I{i}" for i in INCLUDES], "-MMD", "-MF", str(dep), "-c", str(source), "-o", str(obj)]
    line = shlex.join(args)
    if obj.exists() and dep.exists() and (obj.with_suffix(".cmd")).exists() and obj.with_suffix(".cmd").read_text() == line:
        at = obj.stat().st_mtime
        names = dep.read_text().replace("\\\n", " ").split(":", 1)[1].split() + ([str(HERE / "machasm.py")] if asm else [])
        if all(os.path.exists(n) and os.path.getmtime(n) <= at for n in names + list(map(str, depend))):
            return obj, None
    obj.parent.mkdir(parents=True, exist_ok=True)
    if asm and "_arm64" in source.name:  # ART's own is written for Linux
        mach = obj.with_suffix(".mach.s")
        said = machasm.expand(source, mach, [f"-I{i}" for i in INCLUDES], DEFINES + ["-MMD", "-MF", str(dep), "-MT", str(obj)])
        if said:
            return obj, said
        run = subprocess.run(["clang", *COMMON[:3], "-c", str(mach), "-o", str(obj)], capture_output=True, text=True)
    else:
        run = subprocess.run(args, capture_output=True, text=True)
    if run.returncode:
        obj.unlink(missing_ok=True)
        return obj, run.stderr
    obj.with_suffix(".cmd").write_text(line)
    return obj, None


def asm_defines():
    """The offsets that the assembly needs, taken from the compiled classes themselves."""
    source = ART / "tools/cpp-define-generator/asm_defines.cc"
    s = OUT / "obj/asm_defines.s"
    s.parent.mkdir(parents=True, exist_ok=True)
    run = subprocess.run(["clang++", *COMMON, *CXX, *DEFINES, *[f"-I{i}" for i in INCLUDES], "-S", str(source), "-o", str(s)],
                         capture_output=True, text=True)
    if run.returncode:
        return run.stderr
    text = subprocess.run([sys.executable, ART / "tools/cpp-define-generator/make_header.py", str(s)], capture_output=True, text=True)
    if text.returncode:
        return text.stderr
    write(GEN / "asm_defines.h", text.stdout)


def bp(folder, module, **more):
    return [SRC / folder / s for s in Blueprint(SRC / folder / "Android.bp").sources(module, **more) if not s.startswith(":")]


LOG = [f + ".cpp" for f in "logger_write logger_name properties log_event_list log_event_write logprint event_tag_map".split()]


def libraries(made, mterp):
    lzma = SRC / "external/lzma/C"
    third = (bp("system/libbase", "libbase") + bp("system/libziparchive", "libziparchive") + bp("external/lz4/lib", "liblz4")
             + bp("external/vixl", "libvixl") + bp("external/tinyxml2", "libtinyxml2") + bp("external/fmtlib", "fmtlib")
             + [SRC / "system/logging/liblog" / f for f in LOG]
             + [lzma / (f + ".c") for f in """7zAlloc 7zArcIn 7zBuf2 7zBuf 7zCrc 7zCrcOpt 7zDec 7zFile 7zStream Aes AesOpt Alloc Bcj2 Bra Bra86
                BraIA64 CpuArch Delta LzFind LzFindOpt Lzma2Dec Lzma2Enc Lzma86Dec Lzma86Enc LzmaDec LzmaEnc LzmaLib Ppmd7 Ppmd7Dec Ppmd7Enc
                Sha256 Sha256Opt Sort Xz XzCrc64 XzCrc64Opt XzDec XzEnc XzIn""".split()]
             + [(SRC / "external/cpu_features/src/impl_aarch64_macos_or_iphone.c", ("-DSTACK_LINE_READER_BUFFER_SIZE=1024",))])
    art = []
    for folder, module in (("libartbase", "libartbase"), ("libdexfile", "libdexfile"), ("libprofile", "libprofile"), ("libelffile", "libelffile"),
                           ("libnativeloader", "libnativeloader"), ("libnativebridge", "libnativebridge"), ("sigchainlib", "libsigchain"),
                           ("libartpalette", "libartpalette_fake"), ("disassembler", "libart-disassembler"), ("compiler", "libart-compiler"),
                           ("runtime", "libart-runtime")):
        art += bp("art/" + folder, module)
    art += [ART / "compiler/optimizing" / f for f in ("nodes_shared.cc", "instruction_simplifier_shared.cc")]
    art = [ART / "sigchainlib/sigchain.cc" if f.name == "sigchain_fake.cc" else f for f in art]  # the real one: libart sees every signal first
    own = sorted((HERE / "darwin").glob("*.cc")) + sorted((HERE / "darwin").glob("*.c")) + sorted((HERE / "darwin").glob("*.S"))
    operators = [p for f in ("runtime", "compiler", "libartbase", "libdexfile") for p in made[f]]
    return {
        "libart.so": third + art + own + operators + [mterp],
        "libopenjdkjvm.so": bp("art/openjdkjvm", "libopenjdkjvm"),
        "libopenjdkjvmti.so": bp("art/openjdkjvmti", "libopenjdkjvmti"),
        "libnativehelper.so": bp("libnativehelper", "libnativehelper") + bp("libnativehelper", "libnativehelper_any_vm") + [SRC / "system/logging/liblog" / f for f in LOG],
        "dalvikvm": bp("art/dalvikvm", "dalvikvm"),
        "dex2oat": [(f, (f"-I{SRC}/external/boringssl/src/include",)) for f in bp("art/dex2oat", "libart-dex2oat") + [ART / "dex2oat/linker/arm/relative_patcher_arm_base.cc"]] + bp("art/dex2oat", "dex2oat") + made["dex2oat"],
        "profman": [(f, (f"-I{ART}/profman/include",)) for f in bp("art/profman", "profman-defaults")],
        "hprof-conv": [SRC / "dalvik/tools/hprof-conv/HprofConv.c"],
        "hiddenapi": [(f, (f"-I{SRC}/external/boringssl/src/include",)) for f in bp("art/tools/hiddenapi", "hiddenapi-defaults")],
    }


def for_tests():
    """Android's own native code for its tests of the runtime."""
    flags = [f"-I{ART}/test/ti-agent", f"-I{ART}/test", f"-I{ART}/openjdkjvmti/include", f"-I{ART}/openjdkjvmti",
             f"-I{SRC}/tools/dexter/slicer/export", f"-I{SRC}/system/core/libutils/include", "-include", str(HERE / "darwin/linux/barrier.h")]
    with_flags = lambda module: [(f, tuple(flags)) for f in bp("art/test", module)]
    return {"libarttest.so": with_flags("libarttest"), "libartagent.so": with_flags("libartagent"), "libtiagent.so": with_flags("libtiagent") + [(f, (f"-I{SRC}/tools/dexter/slicer/export",)) for f in bp("tools/dexter/slicer", "slicer_no_rtti")], "libarttest_external.so": with_flags("libarttest_external")}


def debug_agent():
    """What a debugger talks to (JDWP), loaded into an app as a jvmti agent. It asks for its libraries by the names that they have on a
    Mac."""
    root = SRC / "external/oj-libjdwp/src"
    flags = tuple(f"-I{f}" for f in (root / "share/javavm/export", root / "solaris/javavm/export", root / "share/back", root / "share/back/export",
                                     root / "solaris/back", root / "share/npt", root / "solaris/npt", GEN / "jdwp")) + ("-DLINUX", "-D_LITTLE_ENDIAN", "-DJDWP_LOGGING")
    part = lambda name, extra=(): [(f, flags + extra) for f in sorted((root / "share" / name).glob("*.c")) + sorted((root / "solaris" / name).glob("*.c"))]
    sockets = tuple(f"-I{root / f / 'transport/socket'}" for f in ("share", "solaris"))
    return {"libnpt.dylib": part("npt"), "libdt_socket.dylib": part("transport/socket", sockets), "libjdwp.dylib": part("back")}


def java_side():
    """The native half of Java's core library, and what it needs. Each with the flags of its own."""
    icu, crypto, luni, oj = SRC / "external/icu", SRC / "external/boringssl/src", SRC / "libcore/luni/src/main/native", SRC / "libcore/ojluni/src/main/native"
    inc = lambda *folders: [f"-I{f}" for f in folders]
    uni = inc(icu / "android_icu4c/include", icu / "icu4c/source/common", icu / "icu4c/source/i18n") + ["-frtti", "-fvisibility=hidden", "-D_REENTRANT", "-DUCONFIG_USE_ML_PHRASE_BREAKING=1"]
    ndk = inc(icu / "libicu/ndk_headers", icu / "libandroidicuinit/include")
    expat = ["-DHAVE_EXPAT_CONFIG_H", "-fno-strict-aliasing", "-include", "stdio.h", *inc(SRC / "external/expat", SRC / "external/expat/expat/lib")]
    ssl = ["-DBORINGSSL_SHARED_LIBRARY", "-DBORINGSSL_IMPLEMENTATION", "-DOPENSSL_SMALL", "-fvisibility=hidden", *inc(crypto / "include", crypto)]
    linux = inc(HERE / "darwin/linux", luni, oj, SRC / "external/expat/expat/lib", crypto / "include", SRC / "external/fdlibm") + ndk + ["-DU_USING_ICU_NAMESPACE=0", "-D_ALLBSD_SOURCE", "-include", str(HERE / "darwin/linux/compat.h")]
    sources = Blueprint(SRC / "external/boringssl/sources.bp")
    with_flags = lambda files, flags: [(f, tuple(flags)) for f in files]
    every = lambda folder, pattern: sorted(Path(folder).glob(pattern))
    return {
        "libicu.so": with_flags(every(icu / "icu4c/source/common", "*.cpp"), uni + ["-DU_COMMON_IMPLEMENTATION", "-DAOSP_ICU_INIT=1", ndk[-1]])
                        + with_flags(every(icu / "icu4c/source/i18n", "*.cpp"), uni + ["-DU_I18N_IMPLEMENTATION"])
                        + with_flags(every(icu / "icu4c/source/stubdata", "*.cpp"), uni) + with_flags(every(icu / "libandroidicuinit", "*.cpp"), uni + ndk[-1:])
                        + with_flags([icu / "libicu/src/shim.cpp"], uni + ["-DU_SHOW_CPLUSPLUS_API=0", "-DU_SHOW_CPLUSPLUS_HEADER_API=0", "-fvisibility=default"]),
        "libcrypto.so": with_flags([SRC / "external/boringssl" / s for m in ("libcrypto_sources", "libcrypto_bcm_sources")
                                       for s in sources.modules[m]["srcs"] if not s.endswith(".S")], ssl)
                           + with_flags(every(crypto / "gen", "*/*armv8*-apple.S"), ssl),
        "libicu_jni.so": with_flags(bp("external/icu/android_icu4j/libcore_bridge/src/native", "libicu_jni"),
                                      uni + ["-std=gnu++23", "-DU_USING_ICU_NAMESPACE=0", f"-I{HERE}/darwin/linux"]),
        "libandroidio.so": with_flags([luni / "AsynchronousCloseMonitor.cpp"], linux),
        "libjavacore.so": with_flags([f for f in bp("libcore/luni/src/main/native", "luni_native_srcs")], linux)
                             + with_flags(bp("external/expat", "libexpat"), expat),
        "libopenjdk.so": with_flags(bp("libcore/ojluni/src/main/native", "libopenjdk_native_srcs"), linux)
                            + with_flags(bp("external/fdlibm", "libfdlibm"), ["-fvisibility=hidden", "-D_IEEE_LIBM", "-D__LITTLE_ENDIAN", "-fno-strict-aliasing"]),
    }


NEEDS = {"libopenjdkjvm.so": ["libart.so"], "libopenjdkjvmti.so": ["libart.so"], "dex2oat": ["libart.so", "libcrypto.so"], "profman": ["libart.so"], "hiddenapi": ["libart.so", "libcrypto.so"],
         "libarttest.so": ["libnativehelper.so", "libart.so"], "libartagent.so": ["libart.so"], "libtiagent.so": ["libnativehelper.so", "libart.so"],
         "libarttest_external.so": ["libarttest.so", "libnativehelper.so", "libart.so"],
         "libicu_jni.so": ["libicu.so", "libnativehelper.so", "libart.so"],
         "libandroidio.so": ["libnativehelper.so"],
         "dalvikvm": ["libnativehelper.so", "libart.so"],
         "libjavacore.so": ["libandroidio.so", "libicu.so", "libcrypto.so", "libnativehelper.so", "libart.so"],
         "libopenjdk.so": ["libandroidio.so", "libicu.so", "libcrypto.so", "libnativehelper.so", "libopenjdkjvm.so", "libart.so"]}


RUST = OUT / "cargo/release/libcapdroid_linux.a"


def rust():
    for crate in ("linux", "bionic"):
        run = subprocess.run(["cargo", "build", "--release", "--offline", "--quiet", "--manifest-path", str(HERE.parent / "crates" / crate / "Cargo.toml")],
                             env={**os.environ, "CARGO_TARGET_DIR": str(OUT / "cargo"), "MACOSX_DEPLOYMENT_TARGET": "14.4"}, capture_output=True, text=True)
        if run.returncode:
            raise SystemExit(run.stderr)
    # what loads an app's own libraries, which are Android's: darwin/guest.cc opens it when there is one. A new file, not the old one
    # rewritten: macOS ends a program that maps code over an older signature
    new = OUT / "libbionic.so.new"
    shutil.copyfile(OUT / "cargo/release/libbionic.dylib", new)
    new.replace(OUT / "libbionic.so")


def main():
    made, mterp = generate()
    rust()
    jdwp_header()
    said = asm_defines()
    if said:
        print("asm_defines:\n" + said[:6000])
    wanted = {n: [s if isinstance(s, tuple) else (s, ()) for s in ss] for n, ss in {**libraries(made, mterp), **java_side(), **debug_agent(), **for_tests()}.items()}
    targets = sys.argv[3:] or list(wanted)
    failed = 0
    log = open(OUT / "errors.txt", "w")
    built = {}
    for name in targets:
        objs, bad = [], []
        with concurrent.futures.ThreadPoolExecutor(JOBS) as pool:
            for (source, _), (obj, error) in zip(wanted[name], pool.map(lambda s: compile_one(*s), wanted[name])):
                objs.append(str(obj))
                if error:
                    bad.append(source)
                    log.write(f"=== {source}\n{error}\n")
        print(f"{name}: {len(objs) - len(bad)} of {len(objs)} compiled")
        if bad:
            failed = 1
            continue
        built[name] = objs
    # Link after every library is compiled: dex2oat and hiddenapi need libcrypto, which is compiled later in this list
    for name, objs in built.items():
        needs = [str(OUT / l) for l in NEEDS.get(name, [])]
        how = ["-dynamiclib", "-install_name", f"@rpath/{name}"] if name.endswith((".so", ".dylib")) else []
        run = subprocess.run(["clang++", "-arch", "arm64", "-mmacosx-version-min=14.4", *how, "-Wl,-rpath,@loader_path", "-Wl,-dead_strip_dylibs",
                              *objs, *needs, str(RUST), "-lz", "-liconv", "-o", str(OUT / name)], capture_output=True, text=True)
        if run.returncode:
            failed = 1
            log.write(f"=== link {name}\n{run.stderr}\n")
            print(f"{name}: does not link, see {OUT}/errors.txt")
    log.close()
    return failed


if __name__ == "__main__":
    sys.exit(main())
