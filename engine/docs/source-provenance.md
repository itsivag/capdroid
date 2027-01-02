# Source provenance and local metadata audit

> A record from before the engine was written. The sources that it is built from today, each with its commit, are in
> [`engine/source-lock.tsv`](../source-lock.tsv).

This document records Task 0 evidence and proposed inputs to the independent
CapDroid engine. It is not a grant of rights, a completed SBOM, or proof that
ART builds on Darwin. No Google pack executable was run, disassembled, copied,
or included in the new engine. Public documentation was consulted; no local
binary or phone data was sent to a service.

## Reference pack (dependency metadata only)

Locally installed reference: Android CLI pack version `1.1.17205650`, below
`~/.android/cli/packs/1.1.17205650/apksim/lib/apksim`. This is a reference
installation, not an independent engine build input.

| Observation | Result |
| --- | --- |
| ART alias | `host/lib64/libart.so` → `libart.dylib` |
| Canonical ART library | `host/lib64/libart.dylib`, arm64, Mach-O 64-bit dynamic library |
| ART apparent file length | 15,553,616 bytes |
| Host entry point | `host/bin/apksim_engine`, arm64 Mach-O executable |
| Pack disk usage | 602,656 KiB (~589 MiB) |
| Host components | 115,396 KiB (~113 MiB) |
| Sysroot | 263,928 KiB (~258 MiB) |
| WebView | 221,128 KiB (~216 MiB) |
| Other | tools 2,164 KiB; config 28 KiB; licenses 4 KiB |

`otool -L` shows ART's direct imports cover ART support/palette, DEX, profiles,
signal chains, base/logging, native loading and bridge, compression, C++ runtime
and the macOS system library. The engine entry point additionally imports
platform-property, native-loader and libc compatibility libraries. The bounded
static walk of the two roots found 20 Mach-O arm64 files, zero unresolved
non-system load names under its conservative pack-local candidate rules, and no
truncation. It does **not** emulate dyld's runpath search, verify the
dyld shared cache, inspect dynamically loaded libraries, or establish the
runtime dependency closure. A host Mach-O name ending in `.so` is not an Android
guest ELF library; the latter needs a separate ABI implementation.

The sysroot contains framework and resource jars, core Android support,
providers/conscrypt and a simulator-specific bootstrap jar. WebView is a separate
large component. These are not replaced by building ART alone. The visible
`licenses/` directory lists an SDL2 notice only; that is not evidence of the
license or authorization for the exact adapted ART or bootstrap artifacts.

Reproduce locally, storing output outside source control:

```sh
python3 -B -m unittest discover -s engine/tests -p test_audit_pack.py -v
umask 077
report="$(mktemp /tmp/capdroid-pack-audit.XXXXXX)"
python3 -B engine/tools/audit_pack.py \
  "$HOME/.android/cli/packs/1.1.17205650/apksim/lib/apksim" > "$report"
```

The script accepts an explicit pack root, invokes only system `file -b`,
`otool -L` and `du -sk` with per-command timeouts, refuses escaping symlink
targets, and bounds the binary metadata walk at 128 nodes. The automated
fixtures cover the symlink, cycle, relative report, disk use, unresolved
dependencies, escape rejection, and truncation. All five tests passed. The
installed reference report was created privately; neither it nor binaries go
into the project.

## Public-source candidates

A pre-existing set of 14 shallow source checkouts was inspected through Git's
local revision, remote URL, status and object-integrity metadata. All had empty
`git status --short`, expected `android.googlesource.com/platform/<component>`
origin URLs and successful `git fsck --full --no-dangling --no-reflogs`. Their
combined checkout disk usage was about 615 MiB. The candidate pins below
are **locally verified**; remote commit retrieval was not successfully
validated, so do not yet treat the inherited shallow checkouts as authenticated
upstream source or as a mutually compatible manifest. Re-fetch/verify the exact
public commits in a dedicated reviewed source-build directory. No inherited
files or session logs are copied into this project.

For each component, the upstream reference is
`https://android.googlesource.com/platform/<component>/+/<revision>`. License
observations below refer to visible root notices/markers and, where unavailable,
sampled file headers. They are not exhaustive file-level determinations.

| Component | Local candidate revision | License evidence to review |
| --- | --- | --- |
| [art](https://android.googlesource.com/platform/art/) | `b753cf97923c3695338d21466fa14c57b480a59a` | Apache-2.0 marker, NOTICE |
| [external/cpu_features](https://android.googlesource.com/platform/external/cpu_features/) | `76df2471cbea083fd15823ef051bbd85a7cddabb` | Apache-2.0 LICENSE/marker |
| [external/dlmalloc](https://android.googlesource.com/platform/external/dlmalloc/) | `01a95ac67e502c00c9d546c3ccee2a00313f90ee` | Public-domain NOTICE/marker |
| [external/fmtlib](https://android.googlesource.com/platform/external/fmtlib/) | `e3bef0ad2e9d4ea38ba3b4b2b59e0514f7025fed` | MIT-text LICENSE, BSD NOTICE/marker; review both |
| [external/googletest](https://android.googlesource.com/platform/external/googletest/) | `9bcfc87429e9a9e02ccf2b8424b748f05c4842a5` | BSD LICENSE |
| [external/lz4](https://android.googlesource.com/platform/external/lz4/) | `734e07032602e9a72fcc9701028b0aee45147fcd` | Mixed BSD-2-Clause (lib) and GPL-2.0-or-later (other code) LICENSE; isolate selected files and obligations |
| [external/lzma](https://android.googlesource.com/platform/external/lzma/) | `ff4977aa409384e7622a53230323981a785e621d` | Public-domain NOTICE/marker |
| [external/tinyxml2](https://android.googlesource.com/platform/external/tinyxml2/) | `33ba115074c80a720826efffab1937d5b355c3b8` | zlib-style LICENSE.txt, BSD-like marker |
| [external/vixl](https://android.googlesource.com/platform/external/vixl/) | `ce11d32c9cc395fd0fd961e30b1ab56e06fd30dc` | BSD-style sampled source headers, no root LICENSE found locally |
| [libnativehelper](https://android.googlesource.com/platform/libnativehelper/) | `5b63a7e308ca88c5c4a2a74dfda9c73ed17cfebb` | Apache-2.0 NOTICE |
| [system/core](https://android.googlesource.com/platform/system/core/) | `545d2487e38192a2ce25040897ced877cf6b4f53` | Apache-2.0 marker; subcomponents may differ |
| [system/libbase](https://android.googlesource.com/platform/system/libbase/) | `fef4173e19d97cd4b4fc09a06bccbf800d0d3937` | Apache-2.0 NOTICE |
| [system/libziparchive](https://android.googlesource.com/platform/system/libziparchive/) | `bdd41f9c99400f241363b035eb64ad3d5f063c82` | Apache-2.0 sampled headers |
| [system/logging](https://android.googlesource.com/platform/system/logging/) | `d35ba620451b28512f46ebb5421f783fd77968d5` | Apache-2.0 sampled liblog headers and subdirectory notices |

Next source-build gate: select compatible publicly verified revisions, enumerate
file licenses and transitive inputs (including build tools, libcore, Android
framework, native ABI dependencies, fonts, media and WebView), capture SHA-256
of resulting artifacts, record reproducible toolchain/version/patches, and
preserve applicable LICENSE and NOTICE material. Do not use the reference
pack's jars or native libraries as build or runtime inputs. The separate
[aglose/apksim](https://github.com/aglose/apksim) repository is an Apache-2.0
project with a different JVM-based execution architecture, not the Google CLI
pack; evaluate its ideas only under the appropriate licenses and do not
substitute it silently for ART.

## Build readiness and REA

Local read-only tool checks: arm64 macOS 26.6.2, rustc 1.94.0, cargo 1.94.0,
Apple Clang 21.0.0, Python 3.9 (system command), Node.js 24.10.0, npm 11.6.2;
Java 21.0.8 arm64 is the newest registered JDK; an additional Homebrew
OpenJDK 26.0.1 arm64 was located and both `java -version` and
`javac -version` verified. Use its `/opt/homebrew/opt/openjdk/libexec/openjdk.jdk/Contents/Home`
for the initial provider readiness check. REA and Ghidra
`analyzeHeadless` were not detected on PATH, and provider readiness has not
been proven. Free disk was 34 GiB. The [AOSP build requirements](https://source.android.com/docs/setup/start/requirements)
call for a 64-bit Linux host and 400 GB of free space for a full current Android
checkout/build. Do not attempt that on this Mac. A targeted and separately
approved public-source Darwin build is a necessary design step, not a known
working recipe.

The [REA supported-targets reference](https://github.com/morluto/rea/blob/main/docs/reference/supported-targets.md)
supports Apple Silicon with a matching native decompiler. The
[REA Ghidra guide](https://rea.tools/guides/ghidra-ida-ai-agent/) specifies
Ghidra 12.2+ and 64-bit JDK 25+; Ghidra was not found and the existing
Homebrew JDK 26 satisfies REA's stated minimum, but actual Ghidra startup
with that JDK is still untested. REA's package
manifest requires Node 22.23.4+ in the 22 series, 24.22.1+ in the 24 series,
or 26.12.1+ in the newer series. The existing Node 24.10.0 does not meet the
24-series requirement. The other detected local Node executable reports
22.22.3, below the 22-series requirement; neither local Node qualifies.

Proposed approval scope (development-only tools, **not** runtime dependencies):

| Input | Pin and trusted source | Transfer/storage information |
| --- | --- | --- |
| Node.js arm64 (MIT + dependency notices) | [24.22.1 macOS tar.gz](https://nodejs.org/download/release/v24.22.1/), verify vendor signed SHASUMS | Official index: 53 MB compressed |
| REA (MIT) | [rea-agents@7.2.0](https://registry.npmjs.org/rea-agents/7.2.0), [source/release](https://github.com/morluto/rea/releases/tag/rea-agents-7.2.0) | Registry manifest: 209,872,602 bytes unpacked (~200 MiB); compressed size and optional dependencies need approval check |
| Ghidra (Apache-2.0 + dependency notices) | [12.2 public release](https://github.com/NationalSecurityAgency/ghidra/releases/tag/Ghidra_12.2_build), `ghidra_12.2_PUBLIC_20261016.zip` | [Mirror listing](https://sourceforge.net/projects/ghidra.mirror/files/): ~569.7 MB compressed; [official getting started](https://github.com/NationalSecurityAgency/ghidra/blob/Ghidra_12.2_build/GhidraDocs/GettingStarted.md): at least 1 GB installed |
| JDK arm64 (optional, GPL-2.0 with Classpath Exception + notices) | [Temurin 25.0.5.1+2](https://github.com/adoptium/temurin25-binaries/releases/tag/jdk-25.0.5.1+2), `OpenJDK25U-jdk_aarch64_mac_hotspot_25.0.5.1_2.tar.gz`; verify vendor checksum and signature | [Mirror listing](https://mirrors.nju.edu.cn/gentoo/distfiles/f3/): ~130.1 MiB compressed; verify current vendor release/security status and actual size first |

Node.js 24.22.1 arm64 [official checksum listing](https://nodejs.org/download/release/v24.22.1/SHASUMS256.txt)
SHA-256 for the [.tar.gz](https://nodejs.org/download/release/v24.22.1/node-v24.22.1-darwin-arm64.tar.gz):
`89c682593d76cd44233fa53b1563264e7de9cbb189cad169135c5b4fadfbc0a7`.
Smaller [.tar.xz](https://nodejs.org/download/release/v24.22.1/node-v24.22.1-darwin-arm64.tar.xz)
(~28 MB) SHA-256:
`654ba79de6155647e22321932b45f2a1ccb705976cc337c9b8e278beb085a628`.
REA 7.2.0 [registry tarball](https://registry.npmjs.org/rea-agents/-/rea-agents-7.2.0.tgz) integrity:
`sha512-cI5q3PhNHIhvpKtY3tqkIDcdfo79S2gcM3xtzzkkz1YYqEyfk7uvu20niLCqvMqyS4Eel03cEfxzg3xj8Ku4pg==`.
Ghidra [official ZIP](https://github.com/NationalSecurityAgency/ghidra/releases/download/Ghidra_12.2_build/ghidra_12.2_PUBLIC_20261016.zip) SHA-256:
`2c2cd776db3c1f6a097ba418922378ac3649cadd5e844a6f5f088ae628a7be67`.
These are published values, not checksums of any locally downloaded archives.
A metadata-only HEAD request to the official archives could not resolve the
hostnames in the sandbox. Compressed REA size and exact archive byte lengths
therefore remain unverified. JDK acquisition is not requested initially: use
the existing JDK 26 first and ask for a separate JDK 25 download only if needed.

Use a separately approved temporary directory created by
`mktemp -d "${TMPDIR:-/tmp}/capdroid-rea.XXXXXXXX"` (private Node/Ghidra folders, optional JDK folder,
npm prefix and cache). Budget an initial 3 GiB working space provisionally;
confirm archive/expanded sizes, exact dependencies, local write permissions,
and vendor checksums before acquisition. Do not replace system tools or add a
global REA configuration silently. The proposed workflow, after approval, is
to put the isolated Node on PATH, export `GHIDRA_INSTALL_DIR` and
`JAVA_HOME` for the private provider, inspect the pinned package and setup
plan before any registration, then run the pinned REA setup and doctor for
Ghidra. Confirm actual syntax with `--help`; do not invoke unpinned
`@latest`. No install, package download, setup change, or readiness test
was performed during this metadata audit. Temporary acquisition/setup was
subsequently authorized for the bounded validation, but is separate from this
record. Attempts to fetch Node release metadata and npm registry metadata then failed at
DNS resolution (`curl` exit 6, unable to resolve nodejs.org and registry.npmjs.org).
No archives were acquired, no software was installed, and neither the provider nor
REA decompilation has been run.

Validate against an owned fixture first:

```c
int capdroid_probe(int x) { return x * 2 + 1; }
int main(void) { return capdroid_probe(4) != 9; }
```

Compile `clang -arch arm64 -O0 -g -o fixture fixture.c` in isolated scratch,
run it and require exit 0. Only once provider readiness is verified and
versions approved, compare the REA output from
`npx -y rea-agents@7.2.0 function /absolute/path/to/fixture capdroid_probe --provider ghidra --json`
with the known fixture behavior; never use its decomposition as source.
This procedure is proposed, not executed.

## Authorization and clean-room boundary

The public [Android SDK terms](https://developer.android.com/studio/terms)
§3.4 restrict reverse engineering and other uses except where applicable
third-party licensing requires otherwise; §3.5 treats open-source components
under their own licenses. The terms' applicability and specific license of
the installed modified ART artifact were not independently established by
metadata inspection. The requester subsequently confirmed applicable
permission for local analysis of the installed binary. That confirmation is
not a determination that it may be redistributed or used as implementation
source. AOSP's source license
does not by itself establish rights to every simulator-specific adaptation.
This audit is not legal advice.

Any permitted REA analysis of the reference binary must remain bounded, local,
and separate from implementation. With separate authorization now reported,
validate the owned fixture and provider first. If artifact-specific authority
cannot be established for any proposed additional use, use the independently built, licensed AOSP Mach-O
library for REA validation instead. Preserve a separation between reference
observations (private, read-only metadata and CapDroid-owned client contract)
and implementation (public upstream source, documented interfaces, and
CapDroid-owned code/tests). No decompiled code, symbol inventories extracted
from protected binaries, or proprietary framework behavior recovered from
implementation details belongs in the new engine. The CapDroid-owned legacy
bridge may be reused where it uses public interfaces; review its private
engine hooks and replace those with explicit owned APIs. Do not claim a
working ART port, REA provider, or APK compatibility until measured.

Relevant public source documentation: [ART runtime overview](https://source.android.com/docs/core/runtime),
[AOSP licenses](https://source.android.com/docs/setup/about/licenses), and
[ART upstream](https://android.googlesource.com/platform/art/).

## Bundled WebView

`engine/app/webview.py` fetches `145.0.7632.218/arm64/webview.apk` from
[external/chromium-webview](https://android.googlesource.com/platform/external/chromium-webview/)
at commit `04e0e02c9aac0d05b99d2c20c19b74b5b3577728` (SHA-256
`15061a7c42ec4a84aedf8c091b9bb6b9ef32b2dab3b2e95ef3282f366681753b`). AOSP marks it
as a NOTICE license, and it is built from Chromium sources. The Chromium BSD-3-Clause
license in `engine/app/webview-LICENSE` ships beside the APK.
