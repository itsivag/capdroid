#!/usr/bin/env python3
"""Builds Android's native framework libraries for Apple Silicon Macs from Android's public source.

    native.py SOURCE OUT [TARGET...]     TARGET: a library below, default all

SOURCE holds the clones (frameworks/base, external/skia, ...) untouched: the changes of patch_native.py are laid over them
while compiling. OUT is the folder where engine/art/build.py put libart.so and libicu.so, which these libraries use for
liblog, libbase, libziparchive and ICU. Drawing is done by the CPU. Only what changed is compiled again."""
import concurrent.futures, os, re, shlex, shutil, subprocess, sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
ART_BUILD = HERE.parent / "art"
sys.path[:0] = [str(HERE), str(ART_BUILD)]
from blueprint import Blueprint
import patch_native

SRC, OUT = Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve()
GEN, OBJ = OUT / "fwgen", OUT / "fwobj"
JOBS = int(os.environ.get("JOBS", 6))
AIDL = os.environ.get("AIDL") or str(sorted(Path.home().glob("Library/Android/sdk/build-tools/*/aidl"))[-1])

BASE, NATIVE, CORE = SRC / "frameworks/base", SRC / "frameworks/native", SRC / "system/core"
EXT, HWUI, SKIA = SRC / "external", SRC / "frameworks/base/libs/hwui", SRC / "external/skia"
MINIKIN = SRC / "frameworks/minikin"

INCLUDES = [HERE / "darwin/include", ART_BUILD / "darwin/include", GEN, GEN / "aidl"] + [SRC / p for p in """
 frameworks/base/libs/hostgraphics/include
 system/core/libutils/include system/core/libutils/binder/include system/core/libcutils/include system/core/libsystem/include
 system/libbase/include system/logging/liblog/include system/libziparchive/include system/libziparchive/incfs_support/include
 system/incremental_delivery/incfs/util/include
 libnativehelper/include libnativehelper/include_jni libnativehelper/header_only_include libnativehelper/include_platform
 libnativehelper/include_platform_header_only external/fmtlib/include
 frameworks/native/include frameworks/native/libs/binder/include frameworks/native/libs/ui/include frameworks/native/libs/ui/include_types
 frameworks/native/libs/ui/include_private frameworks/native/libs/ui/include_mock frameworks/native/libs/math/include
 frameworks/native/libs/nativebase/include frameworks/native/libs/nativewindow/include frameworks/native/libs/arect/include
 frameworks/native/libs/ftl/include frameworks/native/libs/nativedisplay/include frameworks/native/opengl/include
 external/vulkan-headers/include
 frameworks/base/libs/androidfw/include
 frameworks/base/core/jni frameworks/base/core/jni/include
 frameworks/minikin/include external/harfbuzz_ng/src external/freetype/include
 external/icu/libicu/ndk_headers external/icu/libandroidicuinit/include external/googletest/googletest/include
 frameworks/native/libs/binder/ndk/include_cpp frameworks/native/libs/binder/ndk/include_ndk
 frameworks/native/include/private hardware/libhardware/include external/perfetto/include frameworks/av/media/ndk/include""".split()]
COMMON = ["-arch", "arm64", "-mmacosx-version-min=14.4", "-O2", "-fPIC", "-ffixed-x18", "-fno-omit-frame-pointer",
          "-w", "-ferror-limit=20", "-DNDEBUG", "-D_DARWIN_C_SOURCE", "-D__STDC_FORMAT_MACROS", "-D__STDC_CONSTANT_MACROS",
          "-D__STDC_LIMIT_MACROS", "-DSK_R32_SHIFT=0", "-DU_SHOW_CPLUSPLUS_API=0", "-DU_SHOW_CPLUSPLUS_HEADER_API=0",
          "-Wno-invalid-specialization",  # pixels in memory are RGBA, as on Android
          "-include", str(ART_BUILD / "darwin/include/capdroid_darwin.h"), "-include", str(HERE / "darwin/include/capdroid_framework.h")]
CXX = ["-std=gnu++2b", "-fno-rtti"]


def inc(*folders):
    return [f"-I{SRC / f}" for f in folders]


def write(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    if not path.exists() or path.read_text() != text:
        path.write_text(text)


# What Android's build makes before it compiles

def flags_headers():
    """What Android's aconfig makes of the declared flags: all are fixed, and off."""
    packages = {}
    roots = [BASE, NATIVE, MINIKIN, SRC / "system", SKIA]
    for f in [f for root in roots for f in sorted(root.rglob("*.aconfig"))]:
        text = f.read_text()
        package = re.search(r'^package:\s*"([\w.]+)"', text, re.M)
        if package:
            packages.setdefault(package.group(1), []).extend(re.findall(r'^\s*name:\s*"(\w+)"', text, re.M))
    for package, names in packages.items():
        one, space = package.replace(".", "_"), "::".join(package.split("."))
        lines = ["#pragma once", "#ifndef __cplusplus", "#include <stdbool.h>", "#endif"]
        for n in dict.fromkeys(names):
            lines += [f"#define {(one + '_' + n).upper()} false",
                      f"#ifdef __cplusplus\nnamespace {space} {{ inline constexpr bool {n}() {{ return false; }} }}\n#endif",
                      f"static inline bool {one}_{n}(void) {{ return false; }}"]
        write(GEN / f"{one}.h", "\n".join(lines) + "\n")


def hidl():
    """The enums of the graphics HAL's older versions, which libui's headers use: made of the .hal files, as hidl-gen would."""
    enums = {}
    for version in ("1.0", "1.1", "1.2"):
        text = re.sub(r"//[^\n]*|/\*.*?\*/|@export\([^)]*\)", "", (SRC / f"hardware/interfaces/graphics/common/{version}/types.hal").read_text(), flags=re.S)
        space = f"V{version.replace('.', '_')}"
        lines = ["#pragma once", "#include <cstdint>", "namespace android::hardware::graphics::common::" + space + " {"]
        for name, base, body in re.findall(r"enum\s+(\w+)\s*(?::\s*([\w.@:]+))?\s*\{(.*?)\};", text, re.S):
            kind, values = enums.get(name, (base, []))
            enums[name] = kind, values + [v.strip() for v in body.split(",") if v.strip()]
            lines.append(f"enum class {name} : {kind} {{ {', '.join(enums[name][1])} }};")
        write(GEN / f"android/hardware/graphics/common/{version}/types.h", "\n".join(lines + ["}"]) + "\n")


def aidl():
    """The C++ of the AIDL interfaces, made by the SDK's aidl."""
    binder, inputs = NATIVE / "libs/binder", NATIVE / "libs/input"
    blueprint = Blueprint(binder / "Android.bp")
    groups = [(binder / "aidl", blueprint.sources("libbinder_aidl") + blueprint.sources("libbinder_accessor_aidl"), "binder"),
              (inputs, Blueprint(inputs / "Android.bp").sources("inputconstants_aidl"), "input")]
    groups = [(root, [f.removeprefix("aidl/") for f in files], name) for root, files, name in groups]
    groups.append((inputs, ["android/os/InputChannelCore.aidl"], "input"))
    groups.append((BASE / "core/java", sorted(
        f"android/os/binder/{f.name}" for f in (BASE / "core/java/android/os/binder").glob("*.aidl")), "stats"))
    made = {}
    for root, files, name in groups:
        for f in files:
            out = (GEN / "aidlsrc" / name / f).with_suffix(".cpp")
            made.setdefault(name, []).append(out)
            if out.exists() and out.stat().st_mtime >= (root / f).stat().st_mtime:
                continue
            out.parent.mkdir(parents=True, exist_ok=True)
            run = subprocess.run([AIDL, "--lang=cpp", "--structured", "--min_sdk_version=current", f"-I{root}", f"-I{inputs}",
                                  f"-I{NATIVE}/aidl/binder", "-h", str(GEN / "aidl"), "-o", str(GEN / "aidlsrc" / name), str(root / f)],
                                 capture_output=True, text=True)
            if run.returncode:
                raise SystemExit(f"aidl {f}:\n{run.stderr}")
            # the SDK's aidl is older than this source, which no longer has default implementations
            out.write_text(re.sub(r"\n *if \(_aidl_ret_status == ::android::UNKNOWN_TRANSACTION && \w+::getDefaultImpl\(\)\) .*?\n *\}\n", "\n",
                                  out.read_text(), flags=re.S))
    # the types of the graphics HAL, which libui's headers use
    root = SRC / "hardware/interfaces/graphics/common/aidl"
    for f in sorted(root.glob("android/hardware/graphics/common/*.aidl")):
        if not (GEN / "aidl/aidl" / f.relative_to(root).with_suffix(".h")).exists():
            run = subprocess.run([AIDL, "--lang=ndk", "--structured", "--stability=vintf", "--min_sdk_version=current", f"-I{root}",
                                  f"-I{SRC}/hardware/interfaces/common/aidl", "-h", str(GEN / "aidl"), "-o", str(GEN / "aidlsrc/graphics"), str(f)],
                                 capture_output=True, text=True)
            if run.returncode:
                raise SystemExit(f"aidl {f}:\n{run.stderr}")
    return made


# Compiling

def compile_one(lib, source, extra, overlay):
    source = Path(source)
    root = next((r for r in (SRC, GEN, HERE, ART_BUILD, HERE.parent) if source.is_relative_to(r)))
    obj = OBJ / lib / root.name / (str(source.relative_to(root)) + ".o")
    dep = Path(f"{obj}.d")
    c = source.suffix == ".c"
    args = ["clang" if c else "clang++", *COMMON, *([] if c else CXX), *extra, *[f"-I{i}" for i in INCLUDES],
            "-ivfsoverlay", str(overlay), "-MMD", "-MF", str(dep), "-c", str(source), "-o", str(obj)]
    line = shlex.join(args)
    said = Path(f"{obj}.cmd")
    if obj.exists() and dep.exists() and said.exists() and said.read_text() == line:
        at = obj.stat().st_mtime
        names = [n.replace("\0", " ") for n in dep.read_text().replace("\\\n", " ").replace("\\ ", "\0").split(":", 1)[1].split()]
        # a dependency names the source's own path, also when the overlay put a changed file there: that one's time counts too
        names += [str(changed) for n in names if n.startswith(f"{SRC}/") and (changed := GEN / "patched" / n[len(f"{SRC}/"):]).is_file()]
        if all(os.path.exists(n) and os.path.getmtime(n) <= at for n in names):
            return obj, None
    obj.parent.mkdir(parents=True, exist_ok=True)
    run = subprocess.run(args, capture_output=True, text=True)
    if run.returncode:
        obj.unlink(missing_ok=True)
        return obj, run.stderr
    said.write_text(line)
    return obj, None


# The libraries

def bp(folder, module, **more):
    return [SRC / folder / s for s in Blueprint(SRC / folder / "Android.bp").sources(module, **more)
            if not s.startswith(":") and s.endswith((".c", ".cpp", ".cc"))]


def with_flags(files, *flags):
    return [(f, tuple(flags)) for f in files]


def cutils():
    return with_flags(bp("system/core/libcutils", "libcutils") + [CORE / "libcutils/sockets_unix.cpp", CORE / "libcutils/sockets_utils.cpp"] + [
        CORE / f"libcutils/{n}.cpp" for n in """socket_inaddr_any_server_unix socket_local_client_unix socket_local_server_unix
        socket_network_client_unix""".split()])


def utils():
    return with_flags(bp("system/core/libutils", "libutils") + [CORE / "libutils/Looper.cpp"]
                      + bp("system/core/libutils/binder", "libutils_binder_impl_defaults_nodeps_no_apex")
                      + [HERE / "darwin/eventfd.cpp"], "-DANDROID_UTILS_REF_BASE_DISABLE_IMPLICIT_CONSTRUCTION")


def binder(made):
    # of Linux's headers only the two that describe binder: the rest of them would hide macOS's own
    for name in ("binder.h", "binderfs.h"):
        write(GEN / "kernel/linux/android" / name, (SRC / "bionic/libc/kernel/uapi/linux/android" / name).read_text())
    folder = "frameworks/native/libs/binder"
    names = """Binder BpBinder Debug FdTrigger IInterface IResultReceiver JavaBBinderBase Parcel ParcelFileDescriptor
        RecordedTransaction RpcSession RpcServer RpcState RpcTransportRaw Stability Status TextOutput Utils file
        BufferedTextOutput BackendUnifiedServiceManager IPCThreadState IServiceManager ProcessState Static
        IPermissionController PermissionCache PermissionController IMemory IShellCallback LazyServiceRegistrar MemoryBase
        MemoryDealer MemoryHeapBase ParcelableHolder PersistableBundle OS_unix_base ServiceManagerHost UtilsHost""".split()
    files = [SRC / folder / f"{n}.cpp" for n in names] + made["binder"] + [HERE / "darwin/binder_os.cpp"]
    return with_flags(files, "-DBINDER_WITH_KERNEL_IPC", "-DNO_LIBBINDER_BINDER_OBSERVER", "-DBUILDING_LIBBINDER",
                      "-DANDROID_BASE_UNIQUE_FD_DISABLE_IMPLICIT_CONVERSION", "-DANDROID_UTILS_REF_BASE_DISABLE_IMPLICIT_CONSTRUCTION",
                      f"-I{GEN}/kernel", f"-I{HERE}/darwin/kernel", *inc(folder, f"{folder}/include_private", f"{folder}/ndk/include_cpp"),
                      f"-I{ART_BUILD}/darwin/linux", "-include", str(HERE / "darwin/include/capdroid_linux_names.h"))


def androidfw():
    return with_flags(bp("frameworks/base/libs/androidfw", "libandroidfw") + [SRC / "system/incremental_delivery/incfs/util/map_ptr.cpp"]
                      + [BASE / "libs/androidfw/PathUtils.cpp"],
                      "-DSTATIC_ANDROIDFW_FOR_TOOLS", *inc("external/libpng", "frameworks/base/libs/androidfw/include_pathutils"))


def sqlite():
    cflags = Blueprint(EXT / "sqlite/dist/Android.bp").whole("libsqlite").get("cflags", [])
    defines = [f for f in cflags if f.startswith("-D")] + ["-DSQLITE_ENABLE_ICU", "-DSQLITE_ENABLE_ICU_COLLATIONS", "-DUSE_PREAD64"]
    defines.remove("-DUSE_PREAD64")
    include = inc("external/sqlite/dist/sqlite-default", "external/sqlite/android", "external/icu/icu4c/source/common",
                  "external/icu/icu4c/source/i18n") + ["-DU_SHOW_CPLUSPLUS_API=0"]
    return (with_flags([EXT / "sqlite/dist/sqlite-default/sqlite3.c"], *defines, *include)
            + with_flags(bp("external/sqlite/android", "libsqlite3_android"), *defines, *include))


SKIA_INCLUDES = """external/skia external/skia/include/private external/skia/src/core external/skia/src/utils external/skia/src/codec
    external/skia/include/android external/skia/include/codec external/skia/include/config external/skia/include/core
    external/skia/include/docs external/skia/include/effects external/skia/include/encode external/skia/include/gpu
    external/skia/include/pathops external/skia/include/ports external/skia/include/utils external/skia/include/utils/mac
    external/skia/client_utils/android external/skia/modules/skcms external/skia/mac""".split()


def skia():
    blueprint = Blueprint(SKIA / "Android.bp")
    module = blueprint.whole("libskia")
    files = module["srcs"] + ["src/ports/SkLog_stdio.cpp", "src/ports/SkOSFile_posix.cpp"]
    files += blueprint.modules["libskia_skcms"]["srcs"]
    # Without the fonts code in Rust (FreeType does that) and without raw camera pictures
    files = [SKIA / f for f in files if not re.search(r"[Ff]ontations|SkRawCodec|SkCrabbyAvif|_rust|Rust", f) and f.endswith((".cpp", ".cc"))]
    cflags = [f for f in module["cflags"] if f.startswith("-D")] + ["-DSKIA_IMPLEMENTATION=1", "-fvisibility=default"]
    include = inc(*SKIA_INCLUDES, "external/libjpeg-turbo", "external/libpng", "external/webp/src", "external/expat/expat/lib",
                  "external/wuffs-mirror-release-c/release/c", "external/piex", "external/zlib")
    return with_flags(files, *cflags, *include)


def third_party():
    """Fonts, pictures and XML."""
    jpeg = Blueprint(EXT / "libjpeg-turbo/Android.bp")
    out = []
    ft = bp("external/freetype", "libft2")
    out += with_flags(ft, "-DDARWIN_NO_CARBON", "-DFT2_BUILD_LIBRARY", "-DFT_CONFIG_OPTION_USE_PNG", "-DFT_CONFIG_OPTION_USE_ZLIB",
                      "-DFT_CONFIG_OPTION_SYSTEM_ZLIB", *inc("external/libpng"))
    hb = ["-DHAVE_ICU", "-DHAVE_ICU_BUILTIN", "-DHAVE_OT", "-DHAVE_PTHREAD", "-DHB_NO_PRAGMA_GCC_DIAGNOSTIC", "-DU_USING_ICU_NAMESPACE=0"]
    out += with_flags(dict.fromkeys(bp("external/harfbuzz_ng", "libharfbuzz_ng") + bp("external/harfbuzz_ng", "libharfbuzz_subset")), *hb)
    png = [f for f in bp("external/libpng", "libpng") if f.name not in ("example.c", "pngtest.c")]
    out += with_flags(png, "-DPNG_ARM_NEON_IMPLEMENTATION=1", *inc("external/libpng"))
    out += with_flags(bp("external/libjpeg-turbo", "libjpeg"), "-DWITH_SIMD", "-DNO_GETENV", "-DNEON_INTRINSICS", *inc("external/libjpeg-turbo", "external/libjpeg-turbo/simd/arm"))
    webp = bp("external/webp", "libwebp-decode") + bp("external/webp", "libwebp-encode")
    out += with_flags(dict.fromkeys(webp), "-DWEBP_SWAP_16BIT_CSP", "-DWEBP_USE_THREAD", *inc("external/webp", "external/webp/src"))
    out += with_flags(bp("external/wuffs-mirror-release-c", "libwuffs_mirror_release_c"), "-DWUFFS_IMPLEMENTATION", "-DWUFFS_CONFIG__MODULES",
                      *[f"-DWUFFS_CONFIG__MODULE__{n}" for n in ("BASE", "GIF", "LZW")])
    out += with_flags(bp("external/expat", "libexpat"), "-DHAVE_EXPAT_CONFIG_H", "-include", "stdio.h", *inc("external/expat", "external/expat/expat/lib"))
    hdr = inc("external/libultrahdr", "external/libultrahdr/lib/include", "external/image_io/includes", "external/libjpeg-turbo")
    out += with_flags([f for m in ("libultrahdr", "libjpegencoder", "libjpegdecoder") for f in bp("external/libultrahdr", m)],
                      "-DUHDR_ENABLE_INTRINSICS", "-DUHDR_WRITE_XMP", "-frtti", *hdr)
    out += with_flags(bp("external/image_io", "libimage_io") + [EXT / "modp_b64/modp_b64.cc"], "-DUNIX_ENV=1", "-frtti", *hdr, *inc("external/modp_b64", "external/modp_b64/modp_b64"))
    return out


HWUI_INCLUDES = SKIA_INCLUDES + """frameworks/base/libs/hwui frameworks/base/libs/hwui/platform/host frameworks/base/libs/hwui/apex/include
    frameworks/base/libs/hwui/jni frameworks/base/libs/hostgraphics external/libultrahdr external/libultrahdr/lib/include
    external/image_io/includes external/libjpeg-turbo external/libpng""".split()


def binder_ndk():
    """The C face of libbinder, of which hwui uses the parcels. parcel_jni.cpp asks libandroid_runtime for the Parcel of a Java one,
    which is above this library: that name is found when the program runs."""
    folder = "frameworks/native/libs/binder"
    return with_flags([SRC / folder / "ndk" / f"{n}.cpp" for n in ("ibinder", "parcel", "parcel_jni", "stability", "status")],
                      "-DBINDER_WITH_KERNEL_IPC", "-DBUILDING_LIBBINDER_NDK", f"-I{GEN}/kernel", f"-I{HERE}/darwin/kernel",
                      *inc(folder, f"{folder}/include_private", f"{folder}/ndk/include_platform", "frameworks/base/core/jni"))


def hwui():
    blueprint = Blueprint(HWUI / "Android.bp")
    host = ("host", "darwin", "not_windows")
    names = []
    for module in ("libhwui_defaults", "android_graphics_apex", "android_graphics_jni"):
        names += blueprint.sources(module, os=host)
    files = [HWUI / f for f in dict.fromkeys(names) if f.endswith(".cpp") and f not in ("apex/LayoutlibLoader.cpp", "platform/host/Readback.cpp")]
    # The host stub of the WebView functors draws nothing. WebView needs the ones that call Chromium.
    files = [HWUI / "WebViewFunctorManager.cpp" if f.name == "WebViewFunctorManager.cpp" else f for f in files]
    # TextureView and PixelCopy, which the host build leaves out
    files += [HWUI / "pipeline/skia/LayerDrawable.cpp", HWUI / "jni/android_graphics_TextureLayer.cpp", *sorted((HERE / "darwin/hwui").glob("*.cpp"))]
    files = list(dict.fromkeys(files))
    files += bp("frameworks/base/libs/hostgraphics", "libhostgraphics")
    files.append(HWUI / "jni/pdf/PdfDocument.cpp")
    files.append(HWUI / "apex/android_bitmap.cpp")  # ABitmap, by which GLUtils reads a Bitmap
    files += [NATIVE / "libs/ui" / f"{n}.cpp" for n in ("ColorSpace", "Rect", "Region", "Transform")]
    flags = ["-DHWUI_NULL_GPU", "-DNULL_GPU_MAX_TEXTURE_SIZE=4096", "-DATRACE_TAG=ATRACE_TAG_VIEW", '-DLOG_TAG="HWUI"',
             "-DGL_GLEXT_PROTOTYPES", "-DEGL_EGLEXT_PROTOTYPES", "-DU_USING_ICU_NAMESPACE=0", *inc(*HWUI_INCLUDES, "frameworks/native/libs/binder/ndk/include_platform")]
    minikin = bp("frameworks/minikin/libs/minikin", "libminikin")
    return with_flags(files, *flags) + with_flags(minikin, "-iquote", str(MINIKIN / "libs/minikin"), "-DU_USING_ICU_NAMESPACE=0")


def libinput(made):
    folder = NATIVE / "libs/input"
    names = """AccelerationCurve CoordinateFilter Input InputConsumer InputDevice InputEventLabels InputTransport KeyCharacterMap KeyLayoutMap OneEuroFilter
        Keyboard PrintTools PropertyMap VelocityControl VelocityTracker VirtualKeyMap""".split()
    for name in ("input.h", "input-event-codes.h"):
        write(GEN / "kernel/linux" / name, (SRC / "bionic/libc/kernel/uapi/linux" / name).read_text())
    headers = [str(SRC / "bionic/libc/kernel/uapi/linux" / n) for n in ("input.h", "input-event-codes.h")]
    write(GEN / "input.h-labels.h", subprocess.run([sys.executable, "-I", str(SRC / "system/core/toolbox/generate-input.h-labels.py"), *headers],
                                                   check=True, capture_output=True, text=True).stdout)
    return with_flags([folder / f"{n}.cpp" for n in names] + made["input"], "-DANDROID_UTILS_REF_BASE_DISABLE_IMPLICIT_CONSTRUCTION",
                      f"-I{GEN}/kernel")


# android_*.cpp and com_*.cpp of frameworks/base/core/jni: see darwin/jni/runtime.cpp for what registers them and what is left out
CORE_JNI = """android_animation_PropertyValuesHolder android_content_res_ApkAssets android_database_CursorWindow
 android_database_SQLiteCommon android_database_SQLiteConnection android_database_SQLiteGlobal android_database_SQLiteDebug
 android_database_SQLiteRawStatement android_os_SystemClock android_os_SystemProperties android_text_AndroidCharacter
 android_text_Hyphenator android_util_AssetManager android_util_EventLog android_util_Log android_util_StringBlock
 android_util_XmlBlock android_view_InputDevice android_view_KeyCharacterMap android_view_KeyEvent android_view_MotionEvent
 android_view_VelocityTracker android_view_VerifiedKeyEvent android_view_VerifiedMotionEvent com_android_internal_util_VirtualRefBasePtr
 core_jni_helpers android_os_MessageQueue android_os_Parcel android_view_InputChannel android_view_InputEventReceiver
 android_view_InputEventSender android_util_Binder android_util_FileObserver android_util_Process android_util_CharsetUtils
 android_os_SharedMemory android_os_MemoryFile android_net_LocalSocketImpl com_android_internal_util_ArrayUtils
 com_android_internal_os_ApplicationSharedMemory android_content_res_Configuration
 android_app_PropertyInvalidatedCache android_util_MemoryIntArray android_util_jar_StrictJarFile android_content_res_ResourceTimer android_media_PublicFormatUtils
 com_google_android_gles_jni_EGLImpl com_google_android_gles_jni_GLImpl android_opengl_EGL14 android_opengl_EGL15 android_opengl_EGLExt
 android_opengl_GLES10 android_opengl_GLES10Ext android_opengl_GLES11 android_opengl_GLES11Ext android_opengl_GLES20 android_opengl_GLES30
 android_opengl_GLES31 android_opengl_GLES31Ext android_opengl_GLES32 android/opengl/util android/opengl/poly_clip""".split()


def runtime(made):
    files = [BASE / "core/jni" / f"{n}.cpp" for n in CORE_JNI] + sorted((HERE / "darwin/jni").glob("*.cpp"))
    flags = ["-DU_USING_ICU_NAMESPACE=0", "-Dmemset_explicit(p,c,n)=memset_s(p,n,c,n)", "-D_SC_LEVEL1_DCACHE_LINESIZE=-1", "-include", "linux/ashmem.h",
             "-include", str(HERE / "darwin/include/capdroid_linux_names.h"), f"-I{ART_BUILD}/darwin/linux",
             *inc(*HWUI_INCLUDES, "frameworks/base/libs/hostgraphics", "external/sqlite/dist/sqlite-default", "external/sqlite/android",
                  "frameworks/base/media/jni", "system/libbase/include", "frameworks/native/libs/binder",
                  "frameworks/native/libs/binder/include_private")]
    flags += ["-idirafter", str(SRC / "system/core/libprocessgroup/include")]  # for sched_policy.h; the rest is darwin/include's
    fmt = with_flags([SRC / "external/fmtlib/src/format.cc"])
    # EGL and OpenGL ES: the extensions' functions are declared as Android's build asks, and libgui's headers ask for flags
    gl = [f for f in files if "opengl" in f.name or "gles_jni" in f.name or f.name in ("util.cpp", "poly_clip.cpp", "gl.cpp")]
    etc = with_flags([NATIVE / "opengl/libs/ETC1/etc1.cpp"], f"-I{NATIVE}/opengl/include")
    return with_flags([f for f in files if f not in gl], *flags) + with_flags(
        gl, *flags, "-DGL_GLEXT_PROTOTYPES", "-DEGL_EGLEXT_PROTOTYPES", "-DCOM_ANDROID_GRAPHICS_LIBGUI_FLAGS(x)=1", "-include", "utils/Timers.h"
    ) + etc + libinput(made) + fmt


def plat_support():
    """The platform half of WebView: functors into hwui, and the buffers Chromium draws into. A phone keeps this library in /system."""
    folder = BASE / "native/webview/plat_support"
    names = ("draw_functor.cpp", "draw_gl_functor.cpp", "functor_utils.cpp", "jni_entry_point.cpp", "graphics_utils.cpp", "graphic_buffer_impl.cpp")
    return with_flags([folder / n for n in names], "-Wno-unused-parameter",
                      *inc(*HWUI_INCLUDES, "frameworks/base/native/webview/plat_support", "frameworks/base/core/jni"))


def app():
    """The engine's own part: surfaces, which end in the scene of crates/surface."""
    files = [f for f in sorted((HERE.parent / "app/native").glob("*.cpp")) if f.name != "webview_loader.cpp"]
    return with_flags(files, *inc(*HWUI_INCLUDES, "frameworks/base/libs/hostgraphics", "frameworks/base/core/jni"), "-idirafter", str(NATIVE / "include"))


def javacrypto():
    """Conscrypt, which is Android's TLS and most of its encryption, with BoringSSL's TLS inside. The encryption itself is in libcrypto.so."""
    ssl = SRC / "external/boringssl"
    flags = ["-DBORINGSSL_SHARED_LIBRARY", "-DOPENSSL_SMALL", "-fvisibility=hidden", *inc("external/boringssl/src/include", "external/boringssl/src")]
    return with_flags([ssl / s for s in Blueprint(ssl / "sources.bp").modules["libssl_sources"]["srcs"]], *flags) + with_flags(
        sorted((SRC / "external/conscrypt/common/src/jni/main/cpp").rglob("*.cc")), "-DANDROID", "-DJNI_JARJAR_PREFIX=com/android/", *flags,
        *inc("external/conscrypt/common/src/jni/main/include"))


def libraries(made):
    return {"libcutils.so": (cutils(), []),
            "libutils.so": (utils(), ["libcutils.so"]),
            "libbinder.so": (binder(made), ["libutils.so", "libcutils.so"]),
            "libbinder_ndk.so": (binder_ndk(), ["libbinder.so", "libutils.so", "libcutils.so", "libnativehelper.so"]),
            "libandroidfw.so": (androidfw() + third_party_png(), ["libbinder.so", "libutils.so", "libcutils.so"]),
            "libsqlite.so": (sqlite(), ["libicu.so"]),
            "libhwui.so": (skia() + third_party() + hwui(), ["libandroidfw.so", "libbinder_ndk.so", "libutils.so", "libcutils.so", "libicu.so",
                                                    "libnativehelper.so"]),
            "libandroid_runtime.so": (runtime(made), ["libhwui.so", "libsqlite.so", "libbinder.so", "libandroidfw.so", "libutils.so",
                                                      "libcutils.so", "libicu.so", "libnativehelper.so", "libangle.so"]),
            "libjavacrypto.so": (javacrypto(), ["libcrypto.so", "libnativehelper.so"]),
            "libcapdroid_app.so": (app(), ["libandroid_runtime.so", "libhwui.so", "libutils.so", "libcutils.so", "libnativehelper.so"]),
            "libwebviewchromium_loader.so": (with_flags([HERE.parent / "app/native/webview_loader.cpp"]), ["libnativehelper.so"]),
            "libwebviewchromium_plat_support.so": (plat_support(), ["libhwui.so", "libandroid_runtime.so", "libutils.so", "libcutils.so", "libnativehelper.so"])}


def third_party_png():
    """libandroidfw reads nine-patches, so it has a libpng of its own, hidden inside."""
    png = [f for f in bp("external/libpng", "libpng") if f.name not in ("example.c", "pngtest.c")]
    return with_flags(png, "-DPNG_ARM_NEON_IMPLEMENTATION=1", "-fvisibility=hidden", *inc("external/libpng"))


FRAMEWORKS = {"libsqlite.so": [], "libhwui.so": ["AppKit"], "libandroid_runtime.so": ["AudioToolbox", "CoreFoundation"]}
# Names that a library takes from one that loads after it
LATER = {"libbinder_ndk.so": ["__ZN7android19parcelForJavaObjectEP7_JNIEnvP8_jobject"]}


def link(name, objs, needs):
    frameworks = [w for f in FRAMEWORKS.get(name, []) for w in ("-framework", f)]
    rust = OUT / "cargo/release/libcapdroid_linux.a"
    if name == "libcapdroid_app.so":
        run = subprocess.run(["cargo", "build", "--release", "--offline", "--quiet", "--manifest-path", str(Path(__file__).resolve().parents[1] / "crates/surface/Cargo.toml")],
                             env={**os.environ, "CARGO_TARGET_DIR": str(OUT / "cargo"), "MACOSX_DEPLOYMENT_TARGET": "14.4"}, capture_output=True, text=True)
        if run.returncode:
            return run
    args = ["clang++", "-arch", "arm64", "-mmacosx-version-min=14.4", "-dynamiclib", "-install_name", f"@rpath/{name}",
            "-Wl,-rpath,@loader_path", "-Wl,-dead_strip_dylibs", *objs, *[str(OUT / n) for n in needs], str(OUT / "libart.so"),
            str(rust), *(f"-Wl,-U,{n}" for n in LATER.get(name, [])), *([str(OUT / "cargo/release/libsurface.a")] if name == "libcapdroid_app.so" else []), "-lz", *frameworks, "-o", str(OUT / f"{name}.new")]
    run = subprocess.run(args, capture_output=True, text=True)
    if not run.returncode:  # in one step: a process that has the old one keeps it, and a failed link leaves it there
        os.replace(OUT / f"{name}.new", OUT / name)
    return run


# The system's fonts

FONTS = {"Roboto-Regular.ttf": "external/roboto-fonts/font/3.015/Roboto-Regular.ttf",
         "DroidSansMono.ttf": "frameworks/base/data/fonts/DroidSansMono.ttf",
         "DroidSansFallbackFull.ttf": "frameworks/base/data/fonts/DroidSansFallbackFull.ttf"}


def fonts():
    """run/system/fonts and the two lists of them that Android reads. Only what comes with these sources: no serif, no emoji,
    and of the scripts beyond Roboto's those of DroidSansFallback (mostly Chinese, Japanese, Korean)."""
    system = OUT.parent / "run/system"
    (system / "fonts").mkdir(parents=True, exist_ok=True)
    for name, source in FONTS.items():
        if not (system / "fonts" / name).exists():
            shutil.copy(SRC / source, system / "fonts" / name)
    xml = """<?xml version="1.0" encoding="utf-8"?>
<familyset version="23">
    <family name="sans-serif">
        <font supportedAxes="wght,ital">Roboto-Regular.ttf</font>
    </family>
    <family name="monospace">
        <font weight="400" style="normal">DroidSansMono.ttf</font>
    </family>
    <family>
        <font weight="400" style="normal">DroidSansFallbackFull.ttf</font>
    </family>
</familyset>
"""
    for name in ("font_fallback.xml", "fonts.xml"):
        write(system / "etc" / name, xml)


def main():
    flags_headers()
    hidl()
    fonts()
    made = aidl()
    overlay = patch_native.overlay(SRC, GEN / "patched")
    wanted = libraries(made)
    targets = sys.argv[3:] or list(wanted)
    if "libandroid_runtime.so" in targets:  # which links EGL and OpenGL ES, ANGLE's
        subprocess.run([sys.executable, str(HERE / "angle.py"), str(SRC), str(OUT)], check=True)
    failed = 0
    with open(OUT / "errors-framework.txt", "w") as log:
        for name in targets:
            entries, needs = wanted[name]
            objs, bad = [], 0
            with concurrent.futures.ThreadPoolExecutor(JOBS) as pool:
                for (source, _), (obj, error) in zip(entries, pool.map(lambda e: compile_one(name, *e, overlay), entries)):
                    objs.append(str(obj))
                    if error:
                        bad += 1
                        log.write(f"=== {source}\n{error}\n")
                        log.flush()
            print(f"{name}: {len(objs) - bad} of {len(objs)} compiled", flush=True)
            if bad:
                failed = 1
                continue
            run = link(name, list(dict.fromkeys(objs)), needs)  # two modules may list one source
            if run.returncode:
                failed = 1
                log.write(f"=== link {name}\n{run.stderr}\n")
                print(f"{name}: does not link, see {OUT}/errors-framework.txt")
    return failed


if __name__ == "__main__":
    sys.exit(main())
