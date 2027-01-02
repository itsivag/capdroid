#!/usr/bin/env python3
"""Builds the parts of Android's `libandroid.so` and `libjnigraphics.so` that apps' own libraries can have here, from Android's source.

    ndk.py SOURCE OUT       after art/build.py and framework/native.py, whose libraries in OUT these use

Both are for the guest's libraries, which ask for their functions by name (engine/crates/bionic, `loader`)."""
import subprocess, sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
SRC, OUT = Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve()
INCLUDES = [HERE.parent / "framework/darwin/include", HERE / "darwin/include", OUT / "fwgen", OUT / "fwgen/aidl"] + [SRC / p for p in """
 system/core/libutils/include system/core/libutils/binder/include system/core/libcutils/include system/core/libsystem/include
 system/libbase/include system/logging/liblog/include system/libziparchive/include system/incremental_delivery/incfs/util/include
 libnativehelper/include libnativehelper/include_jni libnativehelper/header_only_include libnativehelper/include_platform
 libnativehelper/include_platform_header_only external/fmtlib/include frameworks/native/include frameworks/native/libs/binder/include
 frameworks/native/libs/nativewindow/include frameworks/native/libs/nativebase/include frameworks/native/libs/math/include
 frameworks/native/libs/ui/include_types frameworks/native/libs/arect/include
 frameworks/base/libs/androidfw/include frameworks/base/core/jni frameworks/base/core/jni/include frameworks/base/native/android/include
 frameworks/base/native/graphics/jni frameworks/base/libs/hwui frameworks/base/libs/hwui/apex/include external/skia external/skia/mac external/skia/client_utils/android external/skia/include/private external/skia/include/core external/skia/include/effects external/skia/include/codec external/skia/include/encode external/skia/include/android external/skia/include/gpu external/skia/include/utils external/skia/include/config external/skia/include/docs external/skia/include/pathops external/skia/include/ports external/harfbuzz_ng/src external/freetype/include frameworks/minikin/include frameworks/native/libs/ui/include frameworks/native/libs/ftl/include frameworks/base/libs/hwui/platform/host frameworks/base/libs/hwui/jni frameworks/base/libs/hostgraphics/include""".split()] + [SRC / "frameworks/base/include"]

# as the drawing library is built here, no bitmap has a hardware buffer
CHANGES = {"android_bitmap.cpp": [("""    AHardwareBuffer* buffer = bitmap->hardwareBuffer();
    if (buffer) {
        AHardwareBuffer_acquire(buffer);
    }
    return buffer;""", """    (void)bitmap;
    return nullptr;""")]}

# library: (its files, the libraries it uses)
LIBRARIES = {
    "libandroid.so": (["frameworks/base/native/android/" + f for f in ("asset_manager.cpp", "looper.cpp", "trace.cpp", "configuration.cpp", "sharedmem.cpp")],
                      ["libandroid_runtime.so", "libandroidfw.so", "libbinder.so", "libutils.so", "libcutils.so", "libnativehelper.so", "libart.so"]),
    # what `bitmap.cpp` asks of the drawing library is not in the build of that one here, so it comes along
    "libjnigraphics.so": (["frameworks/base/native/graphics/jni/bitmap.cpp", "frameworks/base/libs/hwui/apex/android_bitmap.cpp"], ["libhwui.so", "libutils.so", "libcutils.so", "libart.so"]),
}

for name, (files, needs) in LIBRARIES.items():
    objects = []
    for f in files:
        objects.append(OUT / "obj/ndk" / (Path(f).stem + ".o"))
        objects[-1].parent.mkdir(parents=True, exist_ok=True)
        source, own = SRC / f, []
        if source.name in CHANGES:
            text = source.read_text()
            for old, new in CHANGES[source.name]:
                assert old in text, f"{f}: what is to be changed is not there"
                text = text.replace(old, new)
            own = [source.parent]
            source = objects[-1].with_suffix(".cpp")
            source.write_text(text)
        subprocess.run(["clang++", "-arch", "arm64", "-mmacosx-version-min=14.4", "-O2", "-fPIC", "-ffixed-x18", "-std=gnu++2b", "-fno-rtti", "-w",
                        "-DNDEBUG", "-D_DARWIN_C_SOURCE", "-DSK_R32_SHIFT=0", "-include", str(HERE / "darwin/include/capdroid_darwin.h"),
                        "-include", str(HERE.parent / "framework/darwin/include/capdroid_framework.h"), *[f"-I{i}" for i in own + INCLUDES],
                        "-c", str(source), "-o", str(objects[-1])], check=True)
    subprocess.run(["clang++", "-arch", "arm64", "-mmacosx-version-min=14.4", "-dynamiclib", "-install_name", f"@rpath/{name}",
                    "-Wl,-rpath,@loader_path", *objects, *[OUT / n for n in needs], "-o", OUT / name], check=True)
    print(name)
