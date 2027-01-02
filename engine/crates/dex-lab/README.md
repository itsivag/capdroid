# Experimental CapDroid DEX Lab

This independent, dependency-free Rust crate reads conventional little-endian DEX
035/037–040 files, checks fixed table bounds and the DEX Adler-32 checksum,
locates static int-to-int methods, and interprets a small subset of register
bytecode (integer constants, moves, arithmetic, branches, returns) with bounded fuel.
It rejects unsupported opcodes rather than dispatching them to ART or a desktop JVM.
The DEX bytecode verifier, full MUTF-8, SHA-1, object model, class initialization,
exceptions, GC, method invocation, threads, native ABI, JIT and APK loading are
**not implemented**. This is a research milestone, not a replacement for libart.

Test it on an Apple Silicon Mac with an existing Rust toolchain, JDK, and D8:

```bash
cargo test --offline --manifest-path engine/crates/dex-lab/Cargo.toml
engine/crates/dex-lab/verify.sh
```

The second command compiles our Java fixture to DEX, then executes its integer
methods with the Rust interpreter in an isolated home without Google's apksim.
The plain cargo test ignores the DEX fixture by design; verify.sh requires it.
D8 is only a build-time tool. No runtime dependency on Java or Android CLI is
introduced by this crate. The tests include wrapping arithmetic, division by zero,
negative/non-negative branches, malformed headers/truncation, invalid registers,
and an instruction budget. The limited result is not a performance benchmark.

References:
- https://source.android.com/docs/core/runtime/dex-format
- https://source.android.com/docs/core/runtime/dalvik-bytecode
