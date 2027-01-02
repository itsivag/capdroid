# ART Darwin arm64 source port — checkpoints 1 and 2

> A record of the first steps, from December 2026. Since then the whole runtime has been built and runs apps: `engine/build.sh` builds it, see
> [the engine's README](../README.md).

This is a reproducible source-port starting point, not an independently runnable Android VM.
It uses locally clean, pinned AOSP-origin candidate Git checkouts and native Darwin/arm64
tools; no installed Android VM, reverse-engineered binary, Android device, VM guest, or
binary compatibility layer is involved. The 14 candidate checkouts declare the expected AOSP repository URLs
as their origins and matched the recorded local revision hashes. Network access was
blocked, so the revisions and contents could not be independently authenticated against
the remote AOSP repositories. A matching local Git hash and clean working tree establish
reproducibility of the tested inputs, not their remote authenticity.

## Checkpoint 2: native DEX loading and structural verification (2026-12-27)

A real native DEX-file library has now been linked and exercised using the same
locally pinned AOSP-origin candidate checkouts. It includes all 15
`libdexfile` implementation translation units selected by the upstream Darwin
source lists, the seven upstream-generated enum operator sources for DEX/base,
and 29 ART base translation units. The unavailable `flags.cc` is deliberately
excluded; this is **not** a complete `libartbase` or `libart.dylib`. The
build uses the published host compiler constants and upstream Darwin palette
selection (`palette_fake.cc`); this is only appropriate for the file-loader
checkpoint, not a claim of real runtime priority/service implementation.

Reproduce the two connected builds (the first script prints its build directory):

```sh
engine/art/verify-darwin-ziparchive.sh /path/to/aosp-source-root
engine/art/verify-darwin-dexfile.sh /path/to/aosp-source-root /path/printed/by/zip-verifier
```

The scripts validate local clean revision pins, use installed Apple Clang and
macOS SDK, run without Android CLI or downloaded runtime files, and leave source
checkouts untouched. JDK/D8 are fixture-build inputs only. The ZIP dependency
builds all five normal upstream ZIP sources and the necessary upstream
libbase/liblog/fmt code. The ART build calls ART's own
`generate_operator_out.py`; it neither invents generated flag values nor stubs
missing runtime functionality.

Observed verification on this Mac:

| Check | Result |
| --- | --- |
| Real upstream ZIP archive sources, native ARM64 dylib | Linked |
| Upstream ZIP tests, linked against native objects | 77 passed; one huge-file extraction test deliberately excluded |
| Separately dynamically linked ZIP client | Extracted owned D8-produced DEX bytes from stored and deflated entries; missing entry and truncated archive rejected |
| ART DEX and base compilation | 55 translation units compiled |
| Real ART DEX loader and file verifier, native ARM64 dylib | Linked and called by separately linked smoke client |
| Raw owned DEX with checksum/structural verification enabled | One DEX loaded; class `LProbe;` and method `answer` found |
| ZIP with stored and deflated DEX entries | Both DEX files loaded and verified; unaligned stored entry used upstream extraction fallback |
| Malformed DEX checksum | Rejected with Bad checksum |
| Out-of-bounds string-ID table with repaired SHA-1 and Adler-32 | Rejected by the structural verifier |

The new dylibs are `libcapdroid-ziparchive.dylib` and
`libcapdroid-art-dexfile.dylib`. The first links only system zlib, libc++ and
libSystem; the second depends on the first plus those same macOS libraries.
They were copied with the smoke clients and owned fixtures to the git-ignored
`engine/target/art-checkpoint/` directory, where the smoke tests were repeated.
`SHA256SUMS` records the binary hashes. These are development artifacts from
locally verified candidate inputs, not release artifacts. The remaining runtime-dependent DEX
tests, aligned ZIP mmap path coverage, managed bytecode verification
beyond DEX file structure, VM startup, JNI, GC, JIT and app execution remain open.

Remote verification and full runtime build prerequisites remain blocked:
the AOSP hostname still cannot be resolved. The actual next work is bringing
in release-matched aconfig/libcore inputs and making a full ART base/runtime
build configuration; the DEX-file dependency no longer needs to be built from
scratch. The current library must not be passed off as a production ART VM.

## Checkpoint 3: upstream DEX regression tests and Darwin memory mappings

The DEX-file build now compiles and executes ten unchanged upstream test units
from `art_libdexfile_tests_defaults` using a small CapDroid-owned GoogleTest
main that initializes the real upstream MemMap. **100 tests in 12 suites
passed**, including the real DEX file loader, file verifier, instruction
decoding, reference comparisons, DEX builder, primitive and UTF tests. The
three `CommonArtTest`-dependent units (`art_dex_file_loader_test.cc`,
`class_accessor_test.cc`, `type_lookup_table_test.cc`) remain unbuilt pending
their compatible managed-runtime/test infrastructure. This is not a claim
that the complete upstream ART or CapDroid app test suites pass.

The runtime's upstream `GetPageSizeSlow()` incorrectly returned 4096 for
Darwin in the pinned source even on this 16384-byte-page Mac. The build applies
`patches/0001-darwin-native-page-size.patch` to a hash-checked temporary copy
of `globals.h` via Clang's VFS overlay, without modifying the candidate
checkout. The patch uses Darwin's real `sysconf(_SC_PAGE_SIZE)` rather than
a fixed 4096. Fresh verification after rebuilding the library passed:

- ART page size = 16384; actual host page size = 16384.
- Anonymous page rounding and read-only protection transitions.
- Real file-backed mapping with an offset of 4096 (not a host page boundary).
- All 100 selected upstream DEX tests and the dynamic loader smoke tests.

Generated binaries/fixtures and test XML remain in the git-ignored
`engine/target/art-checkpoint/` directory. Reproduce using the checkpoint 2
build commands; the expanded verifier runs the selected upstream tests and
memory-mapping smoke test as part of the build.

### Runtime gate: low-address compressed references (not passed)

The pinned `runtime/mirror/object_reference.h` uses 32-bit absolute pointer
compression and `runtime/gc/heap.cc` reserves memory below 4 GiB. Normal
native ARM64 macOS binaries have a Mach-O `__PAGEZERO` segment spanning
0–4 GiB. With corrected native page-size handling, the real upstream
`MemMap::MapAnonymous` was asked for a single non-fixed address hint below
4 GiB. The OS instead mapped above 4 GiB and ART rejected the mapping.
The separate `low4gb-probe` returns exit 3 (blocked); it is not included
in the passing DEX regression tests. A one-off diagnostic executable linked
with a reduced page-zero size was killed before its main function ran
(exit 137); no production linker configuration or host protections were
changed, and no further attempts to bypass the platform restriction are
appropriate.

The port must now design and verify a platform-compliant managed heap and
reference representation. One candidate to investigate is base-relative
32-bit compressed references, but this is **not** a validated solution:
object reference encoding, GC/card tables, image/OAT layout, JNI,
interpreter/assembly and compiler codegen all require a coordinated audit.
Do not truncate 64-bit pointers, relax safety checks, or silently allocate
a low-4-GiB-required ART object above the permitted range. Full runtime
build prerequisites (generated aconfig/libcore flags, compatible
boot classpath, and native GC/signal handling) remain open. Remote
source authentication/acquisition is still blocked by DNS.

## Reproduce checkpoint 1 (ART DEX leaf subset)

Use a local directory containing separate pinned AOSP-origin candidate Git checkouts at paths in
`source-lock.tsv`. The recorded AOSP repository URL convention for each row is
`https://android.googlesource.com/platform/<repository-path>`. Six repositories marked
`1` are required for the leaf checkpoint; the remaining pins are available inputs for
future porting work, not a claim of a complete or mutually validated release manifest.
Sources are intentionally not copied into this repository. Read their upstream Apache
2.0 and other applicable license/NOTICE files; preserve required notices if redistributing
any source or binary later.

On an Apple Silicon Mac with working Apple Command Line Tools and Git:

```sh
engine/art/verify-darwin-leaf.sh /path/to/aosp-source-root
# Optional second argument: path to a new build directory outside the source root.
```

The script checks native architecture, locally clean checkouts and exact local revisions
before building; it does not authenticate remote origin.
It creates a temporary or new output directory and does not download or install anything.
It produces `libcapdroid-art-dex-leaf.a` (a deliberately differently named leaf archive)
and the native static-linked GoogleTest executable `art-dex-leaf-test`. It also
produces a genuine native `libcapdroid-art-dex-leaf.dylib` and a separately linked
native executable `art-dex-leaf-dynamic-test`; architecture, dependency report,
exported symbol list, static archive member list and test results are preserved in the
build directory.

**Observed on this machine:** Apple Clang 21.0.0, Darwin 25.6.0 arm64, macOS SDK from
Command Line Tools. Actual archive members: `art-utf.o`, `art-descriptors_names.o`,
`art-primitive.o`. Both test executables identify as **Mach-O 64-bit executable arm64** and the dylib as
**Mach-O 64-bit dynamically linked shared library arm64**;
`lipo -archs` = `arm64` for both native executables, the dylib, and the static archive. The dylib install name is
`@rpath/libcapdroid-art-dex-leaf.dylib`; apart from that install name, `otool -L`
shows only `/usr/lib/libc++.1.dylib` and `/usr/lib/libSystem.B.dylib`. The
dynamic test executable links to the leaf dylib through its install name and
`@loader_path` runpath; the dynamic test executable depends only on the leaf dylib and
these system libraries, while the leaf dylib has only the two system dependencies.
The static test executable has no additional dylib dependency.

All 31 locally unchanged tests from the pinned source candidates passed: 10 UTF tests
(including exhaustive bidirectional code-point checks), 11 descriptor/name tests (including JNI mangling and validity), and
10 primitive conversion/widening tests. The same 31 tests passed both statically
and dynamically linked (62 successful test executions in the final run);
the verifier returned exit 0. Dynamic linking proves that a native client can call
the exported ART leaf functions from a separately built dylib. The compiler emitted two upstream
`-Wvla-cxx-extension` warnings from libbase's `logging_splitters.h`; no errors.
The three ART implementation files and their tests live in upstream
`art/libdexfile/dex/`. The pinned local libbase and liblog implementations are linked
from source (limited to the functions needed by this subset). This is not a reimplementation
or fabricated symbol stub.

### Verified native build graph

```
external/fmtlib (headers)           system/core (libcutils headers)
          |                                      |
          |             system/logging (liblog: logger_write, properties)
          |                                      |
          +-------- system/libbase (logging, strings, stringprintf,
          |                         threads, posix_strerror_r)
          |                                      |
          +---- ART libartbase headers ----------+
                          |
             ART libdexfile subset:
             utf.cc, descriptors_names.cc, primitive.cc
                          |
             libcapdroid-art-dex-leaf.a
             libcapdroid-art-dex-leaf.dylib (+ real support)
                          |
          unchanged *_test.cc + upstream GoogleTest main
                          |
             native static-linked and dynamic-linked test clients
```

Checkpoint 1 alone only built a portable portion of the candidate ART source.
Checkpoint 2 above has since verified real DEX-file loading; neither checkpoint
executes managed DEX code or builds the full libart runtime.

## Next native source-build DAG

The authoritative starting definitions are
`art/{build,libartbase,libdexfile,libprofile,libelffile,runtime,compiler,dalvikvm}/Android.bp`
and `art/build/art.go` at the pinned ART commit. `art/build/Android.bp:art_defaults`
disables Darwin by default; libartbase, libdexfile and libprofile explicitly enable
Darwin. Do not assume the Linux host libart target builds on Darwin.

1. **Public code generation and full base library.** Pin the matching AOSP release
   revisions for the aconfig generator and its storage-read API, and libcore's aconfig
   declarations. Generate `com_android_art_flags.h`, `com_android_art_rw_flags.h`,
   libcore native flag code, and their corresponding implementations from the original
   declarations and release settings; this needs the proper aconfig tooling and flag
   value inputs, not handwritten constants. Compile the full set of libartbase sources,
   with operator code generated by ART's own `tools/generate_operator_out.py` and its
   pinned dependencies. Bring in libbase, liblog, native palette implementation as
   applicable, libziparchive, tinyxml2 and zlib. Inspect existing Darwin host selections,
   including memory mapping and the upstream palette host implementation. Do not replace
   missing behavior with dummy implementations to get a link.
2. **Production DEX loading/verification** follows the verified checkpoint 2 and still requires full libartbase integration and full upstream tests. It depends on libziparchive,
   zlib, libnativehelper JNI headers and generated DEX operator sources. Build all real
   libdexfile source lists and tests, then prove that a locally owned DEX fixture is
   parsed and verified on native Darwin arm64. This is a distinct checkpoint, not VM
   execution.
3. **Runtime support libraries and emitted layout constants.** Build libprofile
   (libdexfile/base/ziparchive/zlib), libelffile (base/lzma), libnativebridge, libnativeloader,
   libnativehelper, libsigchain, lz4, lzma, dlmalloc and CPU support. Add matching public
   sources and pin any unpinned/missing targets, including `libunwindstack` from AOSP
   system/unwinding and its dependencies, `libodrstatslog` if required by the selected
   upstream variant, and actual `libart_generated_headers`. Generate runtime assembly
   constants using the upstream cpp-define-generator and native ABI/layout rather than
   copying offsets from a different runtime. The Soong definitions provide the source
   graph; if rebuilding its generators locally, matching build/Soong/aconfig toolchain
   source revisions and their language dependencies are needed. A complete AOSP tree
   is not required by the verified leaf script and must not be assumed available.
4. **Native runtime and OS port.** Compile and link the actual interpreter, verifier,
   class linker, JNI, allocator, GC and runtime-support implementations. The upstream
   Linux GC's userfaultfd backend cannot function on Darwin; implement supported
   semantics or select an existing alternate ART collector and remove the dependency
   through an honest upstream-compatible configuration. Audit memory page sizes and
   low-address layout, POSIX locks/condition variables and Linux futex fallback paths,
   Darwin pthread/TLS, Mach thread/register contexts, fault/signal handling, Mach-O
   assembly symbol naming/sections/relocations (ARM64 assembly uses ELF
   `.type`, `.size`, `.hidden`), native calling convention, executable-memory and
   JIT W^X constraints, and ELF/OAT loading assumptions. Start with an interpreter-only
   configuration of real ART where available; do not fake JIT or GC APIs or assume an
   untested fallback.
5. **Boot class path and end-to-end proof.** Add a release-compatible public libcore
   (core-oj and core-libart), Java/DEX build tooling and required boot classpath/native
   libraries. DEX/boot-image artifacts need source provenance and suitable checksums,
   not a proprietary or pre-built runtime. Generate boot classpath/boot image as
   needed by the actual configuration. Then prove the true VM starts through
   `JNI_CreateJavaVM` or the upstream dalvikvm launcher, executes an owned DEX
   method (including managed control flow and a result checked by a harness), and
   exercises exception handling, class loading and garbage collection. A JIT-capable
   libart additionally needs the real libart-compiler and its VIXL/compiler graph to
   be compiled, tested and mapped with Darwin's executable-memory requirements.

Stages 3–5 are a port plan, not a validated build recipe. They require release-compatible
additional pins that are **not** present in the input set. The verified native build DAG now includes the ZIP and DEX-file library
checkpoint above. Full ART base (including flags) and runtime remain unbuilt.

## Current actual compiler blockers

Run the diagnostic separately (exit 1 is expected with these incomplete dependencies).
It first checks native Darwin/arm64, exact local pins and clean state of the seven
repositories it uses, required local source/header files and include directories, and
compiler/SDK availability. Input or environment failure exits 2 with a
PRECONDITION FAILED diagnostic; only the subsequent actual compiler errors exit 1.
Exit 0 means all syntax probes passed, not that a runtime was linked or executed:

```sh
engine/art/probe-runtime.sh /path/to/aosp-source-root
```

With the observed input sources and Apple Clang, syntax-only results were:

| Upstream translation unit | Result |
|---|---|
| `art/libartbase/base/mem_map.cc` | syntax OK, not linked |
| `art/libdexfile/dex/dex_file.cc` | syntax OK, not linked |
| `art/libdexfile/dex/dex_file_loader.cc` | syntax OK, not linked |
| `art/libdexfile/dex/dex_file_verifier.cc` | syntax OK, not linked |
| `art/libartbase/base/flags.cc:27` | fatal error: 'com_android_art_rw_flags.h' file not found |
| `art/runtime/runtime.cc` via `mirror/dex_cache.h:26` | fatal error: 'com_android_art_flags.h' file not found |
| `art/runtime/gc/collector/mark_compact.cc:18` | fatal error: 'linux/userfaultfd.h' file not found |
| `art/runtime/arch/arm64/fault_handler_arm64.cc` via `thread.h:42` | fatal error: 'com_android_art_flags.h' file not found |

An earlier direct runtime probe without upstream Soong-generated compile definitions
also reports `libartbase/arch/instruction_set.h:247: error: "Missing defines for stack
overflow gap"`. The diagnostic script passes the published non-sanitized defaults
from the pinned `art/build/art.go` only to advance the compiler; these are not
validated Darwin runtime stack/guard settings.

The build's next blocking work is generation of release-matched ART/native libcore
flag implementations, followed by the native collector/OS port, not simply adding
Linux include paths. The Linux userfaultfd kernel API does not become implemented
on macOS by supplying its header. Likewise, the upstream ARM64 fault handler assumes
Linux `mcontext_t` SP/PC fields and Linux MTE signal codes; a genuine Darwin context
adapter and tests are necessary.

No complete native runtime build, JNI startup, or independent DEX execution has
been attempted past these initial source/compile blockers.

### Local dependency inventory

A read-only search for an aconfig executable or generator under the available pinned
AOSP-origin candidate source checkouts found only the upstream ART flag declaration files,
`art/build/flags/art-flags.aconfig` and `art-rw-flags.aconfig`, and related flag test
files; no generated `com_android_art_flags.h` or `com_android_art_rw_flags.h`.
No `libcore`, `build/make` or `build/soong` repository is present in that source set.
`command -v aconfig`, `command -v soong_ui`, the installed Android SDK's build-tools,
cmdline-tools, platform-tools and tools directories, and `xcrun --find aconfig` yielded
no generator/tool (the latter returned "unable to find utility"). Therefore the
local source/tool inventory does not suffice to generate the missing native flag
implementations. The next step requires the release-matched public aconfig tooling,
its storage-read API/dependencies, native libcore declarations and matching
release-settings input; pin and validate those before attempting a full native build.
