"""The host tools that the framework's sources need: protoc with Android's own plugins (javanano, javastream)
from external/protobuf and abseil, flatc, and Conscrypt's generator of constants."""
import re, subprocess
from concurrent.futures import ThreadPoolExecutor

from soong import Selecting

# Only the Java generator: the others would need more of protobuf than is checked out.
MAIN = """#include "absl/log/initialize.h"
#include "google/protobuf/compiler/command_line_interface.h"
#include "google/protobuf/compiler/java/generator.h"
int main(int argc, char** argv) {
  absl::InitializeLog();
  google::protobuf::compiler::CommandLineInterface cli;
  cli.AllowPlugins("protoc-");
  google::protobuf::compiler::java::JavaGenerator java;
  cli.RegisterGenerator("--java_out", "--java_opt", &java, "Generate Java.");
  return cli.Run(argc, argv);
}
"""


def build(src, out):
    """out/aprotoc, out/protoc-gen-javanano and out/protoc-gen-javastream, unless they are there."""
    names = ["aprotoc", "protoc-gen-javanano", "protoc-gen-javastream"]
    if all((out / n).exists() for n in names):
        return
    protobuf, absl = src / "external/protobuf", src / "external/abseil-cpp"
    stream = src / "frameworks/base/tools/streaming_proto"
    (out / "obj").mkdir(parents=True, exist_ok=True)
    blueprint = Selecting(protobuf / "Android.bp")
    library = [protobuf / s for n in ("libprotoc", "libprotobuf-cpp-full") for s in blueprint.sources(n)
               if s.endswith(".cc") and "/compiler/rust/" not in s and not s.startswith("upb")]
    library += [f for f in sorted(protobuf.glob("third_party/utf8_range/utf8_*.c*")) if "_test" not in f.name]
    library += [f for f in absl.glob("absl/**/*.cc") if not re.search(
        r"_test|_testing|benchmark|_mock|mock_|test_|matchers|print_hash_of|gentables", f.name)]
    include = [f"-I{protobuf}/src", f"-I{protobuf}/third_party/utf8_range", f"-I{absl}", f"-I{stream}"]

    def compile_one(source):
        obj = out / "obj" / (re.sub(r"\W", "_", str(source.relative_to(src))) + ".o")
        if not obj.exists():
            tool = ["clang"] if source.suffix == ".c" else ["clang++", "-std=c++17"]
            run = subprocess.run([*tool, "-O1", "-w", "-DHAVE_ZLIB=1", *include, "-c", source, "-o", obj], capture_output=True, text=True)
            if run.returncode:
                raise SystemExit(f"protoc.py: {source}\n{run.stderr[:2000]}")
        return obj

    with ThreadPoolExecutor(6) as pool:
        objects = list(pool.map(compile_one, dict.fromkeys(library)))
    lib = out / "libprotoc.a"
    lib.unlink(missing_ok=True)
    subprocess.run(["ar", "rcs", lib, *objects], check=True)
    main = out / "main.cc"
    main.write_text(MAIN)
    nano = protobuf / "src/google/protobuf/compiler/javanano"
    mains = {"aprotoc": [main], "protoc-gen-javanano": sorted(nano.glob("*.cc")),
             "protoc-gen-javastream": [stream / f for f in ("Errors.cpp", "stream_proto_utils.cpp", "string_utils.cpp",
                                                          "java/java_proto_stream_code_generator.cpp", "java/main.cpp")]}
    for name, sources in mains.items():
        subprocess.run(["clang++", "-std=c++17", "-O1", "-w", *include, *sources, lib, "-lz", "-framework", "CoreFoundation",
                        "-Wl,-dead_strip", "-o", out / name], check=True)


def build_conscrypt_tools(src, out):
    """out/flatc and out/conscrypt-constants."""
    flatbuffers, conscrypt = src / "external/flatbuffers", src / "external/conscrypt"
    out.mkdir(parents=True, exist_ok=True)
    if not (out / "flatc").exists():
        sources = [f for pattern in ("src/*.cpp", "grpc/src/compiler/*.cc", "include/codegen/python.cc")
                   for f in sorted(flatbuffers.glob(pattern)) if f.name != "flathash.cpp"]
        subprocess.run(["clang++", "-std=c++17", "-O1", "-w", "-fsigned-char", f"-I{flatbuffers}/include", f"-I{flatbuffers}/grpc",
                        *sources, "-o", out / "flatc"], check=True)
    if not (out / "conscrypt-constants").exists():
        subprocess.run(["clang++", "-std=c++17", "-w", f"-I{src}/external/boringssl/include", f"-I{src}/external/boringssl/src/include",
                        conscrypt / "constants/src/gen/cpp/generate_constants.cc", "-o", out / "conscrypt-constants"], check=True)
