#!/usr/bin/env python3
"""Builds libangle.so, which is EGL and OpenGL ES for apps: ANGLE with only its Metal backend, as one library of macOS.

    angle.py SOURCE OUT      SOURCE holds external/angle and external/zlib of Android's public source

ANGLE's own build needs gn and a set of tools that are not here, so the lists of its sources are read from its .gni files.
ANGLE's internal Metal shaders are compiled from their source while an app runs: no Metal compiler is needed to build.
darwin/egl/window.cpp adds what draws into Android's windows. Only what changed is compiled again."""
import concurrent.futures, os, re, shlex, subprocess, sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
SRC, OUT = Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve()
ANGLE, GEN, OBJ = SRC / "external/angle", OUT / "anglegen", OUT / "angleobj"
JOBS = int(os.environ.get("JOBS", 6))


def lists():
    """Every list of sources in ANGLE's build files, by name. What is added under a condition is left out: see `sources`."""
    found = {}
    for file in ("BUILD.gn", "src/compiler.gni", "src/libGLESv2.gni", "src/libANGLE/renderer/metal/metal_backend.gni"):
        for name, first, body in re.findall(r"^(\w+) =\s+(?:(\w+) \+\s+)?\[(.*?)\]", (ANGLE / file).read_text(), re.M | re.S):
            found.setdefault(name, found.get(first, []) + re.findall(r'"([^"$]+)"', body))
    return found


def sources():
    names = """libangle_common_sources xxhash_sources libangle_image_util_sources libangle_gpu_info_util_sources
        libangle_gpu_info_util_mac_sources libangle_sources libangle_mac_sources libglesv2_sources libglesv2_entry_point_sources
        angle_translator_sources angle_translator_essl_symbol_table_sources angle_translator_lib_msl_sources angle_preprocessor_sources""".split()
    all_ = lists()
    found = [f for n in names for f in all_[n]]
    found += ["src/common/backtrace_utils_noop.cpp", "src/common/apple_platform_utils.mm", "src/common/system_utils_apple.cpp",
              "src/common/system_utils_posix.cpp", "src/common/system_utils_mac.cpp", "src/common/gl/cgl/FunctionsCGL.cpp",
              "src/image_util/AstcDecompressorNoOp.cpp", "src/common/angle_version_info.cpp", "src/common/CompiledShaderState.cpp",
              "src/common/gl_enum_utils.cpp", "src/common/gl_enum_utils_autogen.cpp",
              "src/libANGLE/capture/FrameCapture_mock.cpp", "src/libANGLE/capture/serialize_mock.cpp"]
    found += ["src/libANGLE/renderer/metal/" + f for f in all_["metal_backend_sources"]]
    files = [ANGLE / f for f in dict.fromkeys(found) if f.endswith((".cpp", ".c", ".mm"))]
    return files + [SRC / "external/zlib/google/compression_utils_portable.cc", HERE / "darwin/egl/window.cpp"]


FLAGS = ["-arch", "arm64", "-mmacosx-version-min=14.4", "-O2", "-fPIC", "-w", "-ferror-limit=10", "-DNDEBUG", "-ffixed-x18",
         "-DANGLE_ENABLE_METAL", "-DANGLE_CAPTURE_ENABLED=0", "-DANGLE_ENABLE_SHARE_CONTEXT_LOCK=1", "-DANGLE_ENABLE_CONTEXT_MUTEX=1",
         "-DANGLE_OUTSIDE_WEBKIT", "-DLIBANGLE_IMPLEMENTATION", "-DLIBGLESV2_IMPLEMENTATION", "-DLIBEGL_IMPLEMENTATION",
         "-DANGLE_PLATFORM_EXPORT=", '-DGL_APICALL=__attribute__((visibility("default")))', '-DGL_API=__attribute__((visibility("default")))',
         '-DEGLAPI=__attribute__((visibility("default")))', "-DGL_GLES_PROTOTYPES=1", "-DEGL_EGL_PROTOTYPES=1", "-DGL_GLEXT_PROTOTYPES",
         "-DEGL_EGLEXT_PROTOTYPES",
         f"-I{ANGLE / 'include'}", f"-I{ANGLE / 'src'}", f"-I{ANGLE / 'src/common/base'}", f"-I{ANGLE / 'src/common/third_party/xxhash'}",
         f"-I{GEN}", f"-I{SRC / 'external/zlib'}", f"-I{SRC / 'external/zlib/google'}"]


def generate():
    """The two headers that ANGLE's build makes of its own source: they only tell one build's cached shaders from another's."""
    GEN.mkdir(parents=True, exist_ok=True)
    for name, text in {"angle_commit.h": '#define ANGLE_COMMIT_HASH "capdroid"\n#define ANGLE_COMMIT_HASH_SIZE 8\n'
                                         '#define ANGLE_COMMIT_DATE "unknown date"\n#define ANGLE_COMMIT_POSITION 0\n',
                       "ANGLEShaderProgramVersion.h": '#define ANGLE_PROGRAM_VERSION "android-17.0.0_r1"\n#define ANGLE_PROGRAM_VERSION_HASH_SIZE 17\n'}.items():
        if not (GEN / name).exists() or (GEN / name).read_text() != text:
            (GEN / name).write_text(text)


# Android's phones also offer colours without alpha, and GLSurfaceView asks for exactly that: ANGLE's Metal backend does not
CHANGES = {"src/libANGLE/renderer/metal/DisplayMtl.mm": [(
    """    constexpr int samplesSupported[] = {0, 4};

    for (int samples : samplesSupported)
    {
""", """    constexpr int samplesSupported[] = {0, 4};
    constexpr struct { int red, green, blue, alpha; GLenum format; } colors[] = {
        {8, 8, 8, 8, GL_RGBA8}, {8, 8, 8, 0, GL_RGB8}, {5, 6, 5, 0, GL_RGB565}};

    for (auto color : colors)
    for (int samples : samplesSupported)
    {
        config.renderTargetFormat = color.format;
        config.bindToTextureRGB   = color.alpha == 0;
        config.bindToTextureRGBA  = color.alpha != 0;
"""), (
    """        config.redSize    = 8;
        config.greenSize  = 8;
        config.blueSize   = 8;
        config.alphaSize  = 8;
""", """        config.redSize    = color.red;
        config.greenSize  = color.green;
        config.blueSize   = color.blue;
        config.alphaSize  = color.alpha;
""")]}


def changed(source):
    """A source as CHANGES has it, in GEN: the clone stays untouched."""
    name = str(source.relative_to(ANGLE)) if source.is_relative_to(ANGLE) else ""
    if name not in CHANGES:
        return source
    text = source.read_text()
    for old, new in CHANGES[name]:
        if text.count(old) != 1:
            raise SystemExit(f"angle.py: {name} no longer says: {old}")
        text = text.replace(old, new)
    to = GEN / "patched" / name
    if not to.exists() or to.read_text() != text:
        to.parent.mkdir(parents=True, exist_ok=True)
        to.write_text(text)
    return to


def compile_one(source):
    root = SRC if source.is_relative_to(SRC) else HERE
    obj = OBJ / root.name / f"{source.relative_to(root)}.o"
    dep = obj.with_suffix(".d")
    kind = {".c": ["-x", "c"], ".mm": ["-x", "objective-c++", "-std=gnu++20", "-fno-objc-arc", "-fno-rtti"]}.get(source.suffix, ["-std=gnu++20", "-fno-rtti"])
    if source == HERE / "darwin/egl/window.cpp":
        kind = kind + [f"-I{SRC / f}" for f in ("frameworks/native/libs/nativewindow/include", "frameworks/native/libs/nativebase/include",
                                                "frameworks/native/libs/arect/include", "system/core/libcutils/include",
                                                "system/core/libsystem/include")]
    command = ["clang++", *kind, *FLAGS, f"-iquote{source.parent}", "-MMD", "-MF", str(dep), "-c", str(changed(source)), "-o", str(obj)]
    line = obj.with_suffix(".cmd")
    if obj.exists() and dep.exists() and line.exists() and line.read_text() == shlex.join(command):
        inputs = shlex.split(dep.read_text().replace("\\\n", " ").split(":", 1)[1])
        if all(os.path.exists(i) and os.path.getmtime(i) <= obj.stat().st_mtime for i in inputs):
            return obj, None
    obj.parent.mkdir(parents=True, exist_ok=True)
    run = subprocess.run(command, capture_output=True, text=True)
    if run.returncode:
        obj.unlink(missing_ok=True)
        return obj, run.stderr
    line.write_text(shlex.join(command))
    return obj, None


OES = """AlphaFuncx BlendEquationSeparate BlendFuncSeparate ClearColorx ClearDepthf ClearDepthx ClipPlanef ClipPlanex Color4x
    DepthRangef DepthRangex Fogx Fogxv Frustumf Frustumx GetClipPlanef GetClipPlanex GetFixedv GetLightxv GetMaterialxv GetTexEnvxv
    GetTexParameterxv LightModelx LightModelxv Lightx Lightxv LineWidthx LoadMatrixx Materialx Materialxv MultMatrixx MultiTexCoord4x
    Normal3x Orthof Orthox PointParameterx PointParameterxv PointSizex PolygonOffsetx Rotatex SampleCoveragex Scalex TexEnvx
    TexEnvxv TexParameterx TexParameterxv Translatex"""
BOUNDS = "ColorPointer NormalPointer TexCoordPointer VertexPointer"


def names(file, pattern):
    return set(re.findall(pattern, (ANGLE / file).read_text(), re.M))


def aliases():
    """The library's public names. libEGL and libGLESv1_CM of ANGLE only pass calls on to libGLESv2; here the linker gives those
    entry points their public names, except what window.cpp answers itself."""
    own = set(re.findall(r"^\w[\w ]*?\*? EGLAPIENTRY (egl\w+)\(", (HERE / "darwin/egl/window.cpp").read_text(), re.M))
    egl = names("src/libEGL/libEGL_autogen.cpp", r"EGLAPIENTRY (egl\w+)\(") - own
    es1 = names("src/libGLESv1_CM/libGLESv1_CM.cpp", r"GL_APIENTRY (gl\w+)\(") - names("src/libGLESv2/libGLESv2_autogen.cpp", r"GL_APIENTRY (gl\w+)\(")
    lines = [f"_EGL_{n[3:]} _{n}" for n in sorted(egl)] + [f"_GL_{n[2:]} _{n}" for n in sorted(es1)]
    # Android's libGLESv1_CM has these too: its own names for OpenGL ES 1.1's fixed point functions, and pointers with a count,
    # which it does not look at
    lines += [f"_GL_{n} _gl{n}OES" for n in OES.split()] + [f"_GL_{n} _gl{n}Bounds" for n in BOUNDS.split()]
    lines += [f"_GL_{n}OES _gl{n}OESBounds" for n in ("MatrixIndexPointer", "PointSizePointer", "WeightPointer")]
    (GEN / "aliases.txt").write_text("\n".join(lines) + "\n")
    return GEN / "aliases.txt"


def main():
    generate()
    with concurrent.futures.ThreadPoolExecutor(JOBS) as pool:
        made = list(pool.map(compile_one, sources()))
    errors = [e for _, e in made if e]
    print(f"libangle.so: {len(made) - len(errors)} of {len(made)} compiled", flush=True)
    if errors:
        (OUT / "errors-angle.txt").write_text("\n".join(errors))
        raise SystemExit(f"angle.py: see {OUT}/errors-angle.txt")
    frameworks = [w for f in ("Metal", "QuartzCore", "IOSurface", "Cocoa", "IOKit", "CoreFoundation", "CoreGraphics") for w in ("-framework", f)]
    run = subprocess.run(["clang++", "-arch", "arm64", "-mmacosx-version-min=14.4", "-dynamiclib", "-install_name", "@rpath/libangle.so",
                          f"-Wl,-alias_list,{aliases()}", *[str(o) for o, _ in made], *frameworks, "-lz", "-lobjc", "-o", str(OUT / "libangle.so.new")],
                         capture_output=True, text=True)
    if run.returncode:
        (OUT / "errors-angle.txt").write_text(run.stderr)
        raise SystemExit(f"angle.py: does not link, see {OUT}/errors-angle.txt")
    os.replace(OUT / "libangle.so.new", OUT / "libangle.so")


if __name__ == "__main__":
    main()
