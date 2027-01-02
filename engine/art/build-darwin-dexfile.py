"""Compile only the native DEX-file component and the required ART base sources.

Invoke via verify-darwin-dexfile.sh, which checks the pinned source trees.
The full libartbase target needs generated flags; flags.cc is deliberately omitted
from this experimental library rather than providing fake implementations.
"""
import concurrent.futures
import hashlib
import json
import shutil
import subprocess
import sys
from pathlib import Path


def output(*args):
    return subprocess.check_output(args, text=True).strip()


def main():
    if len(sys.argv) != 4:
        raise SystemExit("usage: build-darwin-dexfile.py SOURCE OUTPUT VERIFIED_ZIP_BUILD")
    src, build, zip_build = map(Path, sys.argv[1:])
    cxx = output("xcrun", "--find", "clang++")
    sdk = output("xcrun", "--show-sdk-path")
    # The host defaults in the pinned art/build/art.go. These settings are
    # used for the file loader, not validated settings for a Darwin VM.
    flags = [
        "-arch", "arm64", "-isysroot", sdk, "-std=c++23", "-O1", "-g", "-pthread",
        "-DART_PAGE_SIZE_AGNOSTIC", "-DART_STATIC_LIBARTBASE",
        "-DART_FRAME_SIZE_LIMIT=1744", "-Wno-invalid-offsetof",
        "-DZLIB_CONST",
    ]
    for arch in ("arm", "arm64", "riscv64", "x86", "x86_64"):
        flags.append(f"-DART_STACK_OVERFLOW_GAP_{arch}=8192")
    for directory in (
        "art/libartbase", "art/libdexfile", "art/libdexfile/external/include",
        "art/libartpalette/include", "system/libbase/include",
        "system/logging/liblog/include", "system/core/libcutils/include",
        "external/fmtlib/include", "system/libziparchive/include",
        "libnativehelper/include_jni", "libnativehelper/header_only_include",
        "external/tinyxml2", "external/googletest/googletest/include",
    ):
        flags.extend(("-I", str(src / directory)))

    # Apply the narrowly scoped Darwin native page-size patch to a temporary
    # copy using Clang's VFS overlay. Pinned candidate source is never modified.
    header = src / "art/libartbase/base/globals.h"
    expected = "e829275e7990d9be05f283435e5fef57f1dd67717c84a17dd94c20ce92ab5524"
    if hashlib.sha256(header.read_bytes()).hexdigest() != expected:
        raise SystemExit("unexpected globals.h contents: review/update Darwin patch")
    patched = build / "globals-darwin.h"
    shutil.copyfile(header, patched)
    patch = Path(__file__).resolve().parent / "patches/0001-darwin-native-page-size.patch"
    subprocess.run(
        ["patch", "--batch", str(patched), str(patch)], cwd=build, check=True,
    )
    overlay = build / "darwin-overlay.json"
    overlay.write_text(json.dumps({
        "version": 0,
        "use-external-names": False,
        "roots": [{
            "type": "file", "name": str(header), "external-contents": str(patched),
        }],
    }))
    flags.extend(("-ivfsoverlay", str(overlay)))

    # All Darwin libartbase sources from Android.bp except flags.cc.
    base = (
        "arch/instruction_set", "base/allocator", "base/arena_allocator",
        "base/arena_bit_vector", "base/bit_vector", "base/compiler_filter",
        "base/file_magic", "base/file_utils", "base/hex_dump", "base/logging",
        "base/calloc_arena_pool", "base/membarrier", "base/memfd",
        "base/memory_region", "base/mem_map", "base/metrics/metrics_common",
        "base/os_linux", "base/pointer_size", "base/runtime_debug",
        "base/scoped_arena_allocator", "base/scoped_flock",
        "base/socket_peer_is_trusted", "base/time_utils", "base/unix_file/fd_file",
        "base/unix_file/random_access_file_utils", "base/utils", "base/zip_archive",
        "base/globals_unix", "base/mem_map_unix",
    )
    dex = (
        "art_dex_file_loader", "descriptors_names", "dex_file",
        "dex_file_exception_helpers", "dex_file_loader", "dex_file_tracking_registrar",
        "dex_file_verifier", "dex_instruction", "modifiers", "primitive",
        "signature", "standard_dex_file", "type_lookup_table", "utf",
    )
    paths = [src / "art/libartbase" / (f + ".cc") for f in base]
    paths += [src / "art/libdexfile/dex" / (f + ".cc") for f in dex]
    # Upstream Darwin palette target (palette_fake.cc) is sufficient for this
    # isolated DEX loader only. Its test-priority behavior is not a production
    # runtime system-service implementation.
    paths += [
        src / "art/libdexfile/external/dex_file_ext.cc",
        src / "art/libartpalette/system/palette_fake.cc",
        src / "external/tinyxml2/tinyxml2.cpp",
        src / "system/libbase/properties.cpp",
        src / "system/libbase/parsebool.cpp",
    ]
    for folder, headers in (
        ("libartbase", ("arch/instruction_set.h", "base/allocator.h", "base/unix_file/fd_file.h")),
        ("libdexfile", ("dex/dex_file.h", "dex/dex_instruction.h",
                        "dex/dex_instruction_utils.h", "dex/invoke_type.h")),
    ):
        for header in headers:
            generated = build / (Path(header).stem + "-operator.cc")
            with generated.open("w") as stream:
                subprocess.run(
                    [sys.executable, str(src / "art/tools/generate_operator_out.py"),
                     str(src / "art" / folder), str(src / "art" / folder / header)],
                    stdout=stream, check=True, cwd=src,
                )
            paths.append(generated)

    def compile_one(item):
        index, source = item
        obj = build / f"{index:02d}-{source.stem}.o"
        result = subprocess.run(
            [cxx, *flags, "-c", str(source), "-o", str(obj)],
            text=True, capture_output=True,
        )
        return source, obj, result

    objects = []
    failed = False
    with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
        for source, obj, result in pool.map(compile_one, enumerate(paths)):
            print(f"{source.name}: {'OK' if result.returncode == 0 else 'FAILED'}", flush=True)
            if result.stderr:
                print(result.stderr, file=sys.stderr, end="")
            if result.returncode:
                failed = True
            else:
                objects.append(str(obj))
    if failed:
        raise SystemExit("native DEX-file component compilation failed")
    ziplib = build / "libcapdroid-ziparchive.dylib"
    shutil.copyfile(zip_build / ziplib.name, ziplib)
    lib = build / "libcapdroid-art-dexfile.dylib"
    subprocess.run(
        [cxx, *flags, "-dynamiclib",
         "-Wl,-install_name,@rpath/libcapdroid-art-dexfile.dylib", "-Wl,-rpath,@loader_path",
         *objects, str(ziplib), "-lz", "-o", str(lib)], check=True,
    )
    tests = Path(__file__).resolve().parent / "tests"
    smoke = tests / "dexfile_smoke.cc"
    subprocess.run(
        [cxx, *flags, str(smoke), str(lib), str(ziplib), "-Wl,-rpath,@loader_path",
         "-o", str(build / "dexfile-smoke")], check=True,
    )

    subprocess.run(
        [cxx, *flags, str(tests / "memmap_smoke.cc"), str(lib), str(ziplib),
         "-Wl,-rpath,@loader_path", "-o", str(build / "memmap-smoke")], check=True,
    )

    subprocess.run(
        [cxx, *flags, str(tests / "low4gb_probe.cc"), str(lib), str(ziplib),
         "-Wl,-rpath,@loader_path", "-o", str(build / "low4gb-probe")], check=True,
    )

    subprocess.run(
        [cxx, *flags, str(tests / "memmap_aperture_smoke.cc"), str(lib), str(ziplib),
         "-Wl,-rpath,@loader_path", "-o", str(build / "memmap-aperture-smoke")],
        check=True,
    )

    # Ten unmodified upstream test units from art_libdexfile_tests_defaults
    # do not depend on CommonArtTest / the unbuilt managed runtime. Keep the
    # three remaining units explicitly outside this checkpoint.
    gtest = src / "external/googletest/googletest"
    test_flags = [*flags, "-I", str(gtest)]
    names = (
        "code_item_accessors", "descriptors_names", "dex_file_loader",
        "dex_file_verifier", "dex_instruction", "primitive", "proto_reference",
        "string_reference", "test_dex_file_builder", "utf",
    )
    test_sources = [
        src / "art/libdexfile/dex" / f"{name}_test.cc" for name in names
    ]
    test_sources += [gtest / "src/gtest-all.cc", tests / "dexfile_gtest_main.cc"]

    def compile_test(item):
        index, source = item
        obj = build / f"test-{index:02d}-{source.stem}.o"
        result = subprocess.run(
            [cxx, *test_flags, "-c", str(source), "-o", str(obj)],
            text=True, capture_output=True,
        )
        return source, obj, result

    test_objects = []
    failed = False
    with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
        for source, obj, result in pool.map(compile_test, enumerate(test_sources)):
            print(f"{source.name}: {'OK' if result.returncode == 0 else 'FAILED'}", flush=True)
            if result.stderr:
                print(result.stderr, file=sys.stderr, end="")
            if result.returncode:
                failed = True
            else:
                test_objects.append(str(obj))
    if failed:
        raise SystemExit("upstream DEX-file test compilation failed")
    # Upstream tests reference private/internal symbols. Link the same native
    # ART objects rather than exposing or fabricating those symbols.
    subprocess.run(
        [cxx, *test_flags, *test_objects, *objects, str(ziplib), "-lz",
         "-Wl,-rpath,@loader_path", "-o", str(build / "dexfile-gtests")],
        check=True,
    )


if __name__ == "__main__":
    main()
