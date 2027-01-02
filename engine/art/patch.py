#!/usr/bin/env python3
"""Changes Android's runtime so that it runs on an Apple Silicon Mac:  patch.py SOURCE

Every change names the text it replaces and fails when that is not there exactly once, so a newer Android version cannot be patched
half. Running it again changes nothing."""
import subprocess, sys
from pathlib import Path

ROOT = Path(sys.argv[1])
seen = set()


def change(name, *pairs):
    path = ROOT / name
    if name in seen:
        text = made[name]
    else:
        repo = path.parent
        while not (repo / ".git").exists():
            repo = repo.parent
        text = subprocess.run(["git", "-C", str(repo), "show", f"HEAD:{path.relative_to(repo)}"], capture_output=True, text=True, check=True).stdout
        seen.add(name)
    for old, new in pairs:
        n = text.count(old)
        if n != 1:
            wrong.append(f"{name}: found {n} times, not once:\n{old}")
        text = text.replace(old, new)
    made[name] = text


def every(name, old, new):
    change(name)
    if old not in made[name]:
        wrong.append(f"{name}: not found:\n{old}")
    made[name] = made[name].replace(old, new)


made, wrong = {}, []

# --- references -----------------------------------------------------------------------------------------------------------------
# ART keeps a reference to a Java object as the low 32 bits of its address, as it only uses memory below 4 GB. A Mac program has none
# there. So a reference is the distance from ART_HEAP_BASE, and 0 is still null. All of ART's conversions go through these two.
change("art/libartbase/base/casts.h",
       ("  return reinterpret_cast<Dest>(static_cast<uintptr_t>(static_cast<uint32_t>(source)));",
        "  uintptr_t bits = static_cast<uint32_t>(source);\n"
        "  return reinterpret_cast<Dest>(bits == 0u ? bits : bits + ART_HEAP_BASE);"),
       ("  return static_cast<Dest>(dchecked_integral_cast<uint32_t>(reinterpret_cast<uintptr_t>(ptr)));",
        "  uintptr_t bits = reinterpret_cast<uintptr_t>(ptr);\n"
        "  return static_cast<Dest>(dchecked_integral_cast<uint32_t>(bits == 0u ? bits : bits - ART_HEAP_BASE));"))
change("art/libartbase/base/utils.h",
       ("  uintptr_t intp = reinterpret_cast<uintptr_t>(p);\n  DCHECK_LE(intp, 0xFFFFFFFFU);", "  uintptr_t intp = reinterpret_cast<uintptr_t>(p);\n  if (intp != 0u) intp -= ART_HEAP_BASE;\n  DCHECK_LE(intp, 0xFFFFFFFFU);"))
# SmallPatternMatcher installs C++ functions as quick entry points. Object arguments
# and results use the managed ABI (32-bit heap offsets), even on a 64-bit Mac.
PATTERNS = "art/runtime/jit/small_pattern_matcher.cc"
every(PATTERNS, "mirror::Object* obj", "uint32_t obj")
every(PATTERNS, "mirror::Object* value", "uint32_t value")
every(PATTERNS, "obj->", "reinterpret_cast32<mirror::Object*>(obj)->")
every(PATTERNS, "static mirror::Object* Return", "static uint32_t Return")
every(PATTERNS, """->SetFieldObject</* kTransactionActive */ false>(
      MemberOffset(offset + sizeof(mirror::Object)), value);""",
      """->SetFieldObject</* kTransactionActive */ false>(
      MemberOffset(offset + sizeof(mirror::Object)), reinterpret_cast32<mirror::Object*>(value));""")
change(PATTERNS,
       ("return reinterpret_cast32<mirror::Object*>(obj)->GetFieldObject<mirror::Object>(MemberOffset(offset + sizeof(mirror::Object)));",
        "return reinterpret_cast32<uint32_t>(reinterpret_cast32<mirror::Object*>(obj)->GetFieldObject<mirror::Object>(MemberOffset(offset + sizeof(mirror::Object))));"),
       ("return cls->GetFieldObject<mirror::Object>(\n      MemberOffset(offset + first_field_offset.Int32Value()));",
        "return reinterpret_cast32<uint32_t>(cls->GetFieldObject<mirror::Object>(\n      MemberOffset(offset + first_field_offset.Int32Value())));"))

change("art/runtime/gc/heap.cc",
       ("static constexpr size_t kMinHeapAddress = 4 * KB;", "static constexpr size_t kMinHeapAddress = ART_HEAP_BASE + 4 * KB;"),
       ("4 * GB - kMinHeapAddress));", "4 * GB - 4 * KB));"))
change("art/runtime/interpreter/interpreter_common.h",
       ("reinterpret_cast<mirror::Class*>(tls_value >> 32)", "reinterpret_cast32<mirror::Class*>(static_cast<uint32_t>(tls_value >> 32))"))
# A method's data is an address or, for dex2oat's images, an offset in its dex file: that one is no reference
change("art/runtime/art_method-inl.h",
       ("GetCodeItem(reinterpret_cast32<uint32_t>(GetDataPtrSize(pointer_size)))", "GetCodeItem(static_cast<uint32_t>(reinterpret_cast<uintptr_t>(GetDataPtrSize(pointer_size))))"))
change("art/runtime/class_linker.cc",
       ("reinterpret_cast32<uint32_t>(method.GetDataPtrSize(image_pointer_size_))", "static_cast<uint32_t>(reinterpret_cast<uintptr_t>(method.GetDataPtrSize(image_pointer_size_)))"),
       ("data = reinterpret_cast32<void*>(code_item_offset);", "data = reinterpret_cast<void*>(static_cast<uintptr_t>(code_item_offset));"))
every("art/runtime/stack.cc", "*val = static_cast<uint32_t>(reinterpret_cast<uintptr_t>(", "*val = reinterpret_cast32<uint32_t>((")
change("art/runtime/native/java_lang_Class.cc",
       ("static_cast<uint32_t>(reinterpret_cast<uintptr_t>(receiver.Get()))", "reinterpret_cast32<uint32_t>(receiver.Get())"))

# --- memory ---------------------------------------------------------------------------------------------------------------------
# "Below 4 GB" becomes "in the 4 GB from ART_HEAP_BASE". macOS puts nothing there by itself. The first pages stay without access, so
# that reading a field of null, which is the base plus the field's place, faults as it does on Android.
change("art/libartbase/base/mem_map.h",
       ("#define MAP_FIXED_NOREPLACE 0x100000", "#define MAP_FIXED_NOREPLACE 0"))
change("art/libartbase/base/mem_map.cc",
       # an address that was chosen with 4 GB in mind is meant from where they start
       ("  UNUSED(low_4gb);\n#endif\n  if (byte_count == 0) {", "  UNUSED(low_4gb);\n#endif\n  if (low_4gb && addr != nullptr && reinterpret_cast<uintptr_t>(addr) < 4 * GB) {\n    addr += ART_HEAP_BASE;\n  }\n  if (byte_count == 0) {"),
       ("LOW_MEM_START = 64 * KB;", "LOW_MEM_START = ART_HEAP_BASE + 64 * KB;\nstatic constexpr uintptr_t LOW_MEM_END = ART_HEAP_BASE + 4 * GB;"),
       ("page_aligned_byte_count >= 4 * GB)", "page_aligned_byte_count >= LOW_MEM_END ||\n        reinterpret_cast<uintptr_t>(actual) < LOW_MEM_START)"),
       ("ptr < 4 * GB; ptr", "ptr < LOW_MEM_END; ptr"),
       ("if (4U * GB - ptr <= length)", "if (LOW_MEM_END - ptr <= length)"),
       ("(reinterpret_cast<uintptr_t>(addr) >> 32) != 0 ||", "(addr != nullptr && reinterpret_cast<uintptr_t>(addr) < LOW_MEM_START) ||"),
       ("((reinterpret_cast<uintptr_t>(addr) + length) >> 32) != 0))", "reinterpret_cast<uintptr_t>(addr) + length > LOW_MEM_END))"),
       # MADV_DONTNEED does not empty the pages here, as it does on Linux: new pages in their place do
       ("  bool res = madvise(page_begin, page_end - page_begin, MADV_DONTNEED);\n  CHECK_NE(res, -1) << \"madvise failed\";\n#endif  // _WIN32",
        "  RawClearMemory(page_begin, page_end);\n  madvise(page_begin, page_end - page_begin, MADV_FREE_REUSABLE);\n#endif  // _WIN32"))
change("art/libartbase/base/globals.h",
       ("#ifdef __linux__\n  static const size_t page_size = sysconf", "#if defined(__linux__) || defined(__APPLE__)\n  static const size_t page_size = sysconf"))

# --- locks and threads ----------------------------------------------------------------------------------------------------------
change("art/runtime/base/mutex.h", ("#if defined(__linux__)\n#define ART_USE_FUTEXES 1", "#if defined(__linux__) || defined(__APPLE__)\n#define ART_USE_FUTEXES 1"),
       ("#if !defined(__APPLE__)\n#define HAVE_TIMED_RWLOCK", "#if 1\n#define HAVE_TIMED_RWLOCK"))
change("art/runtime/base/mutex-inl.h",
       ("  return syscall(SYS_futex, uaddr, op, val, timeout, uaddr2, val3);", "  UNUSED(uaddr2, val3);\n  return capdroid_futex(uaddr, op, val, timeout);"))
change("art/libartbase/base/pidfd.h",
       ("  return android::base::unique_fd(syscall(SYS_pidfd_open, pid, flags));", "  UNUSED(pid, flags);\n  errno = ENOSYS;\n  return android::base::unique_fd();"))

# --- signals --------------------------------------------------------------------------------------------------------------------
MAC_CONTEXT = """
// What macOS hands a signal handler, by the names that Linux has for it
struct MacContext {
  uint64_t fault_address;
  uint32_t esr, exception;
  uint64_t regs[31];
  uint64_t sp, pc;
};
static_assert(offsetof(__darwin_mcontext64, __ss) == offsetof(MacContext, regs));
"""
FAULT = "art/runtime/arch/arm64/fault_handler_arm64.cc"
change(FAULT, ("namespace art HIDDEN {\n", "namespace art HIDDEN {\n" + MAC_CONTEXT))
every(FAULT, "mcontext_t* mc = reinterpret_cast<mcontext_t*>(&uc->uc_mcontext);", "MacContext* mc = reinterpret_cast<MacContext*>(uc->uc_mcontext);")
change("art/runtime/fault_handler.cc",
       ("      case SYS_SECCOMP:\n        return \"SYS_SECCOMP\";\n", ""),
       ("<< \" si_syscall: \" << info->si_syscall", "<< \" si_code: \" << info->si_code"),
       # a page without access gives SIGBUS on macOS, one that is not there SIGSEGV
       ("    AddSpecialSignalHandlerFn(SIGSEGV, &sa);\n", "    AddSpecialSignalHandlerFn(SIGSEGV, &sa);\n    AddSpecialSignalHandlerFn(SIGBUS, &sa);\n"),
       ("    RemoveSpecialSignalHandlerFn(SIGSEGV, art_sigsegv_handler);\n", "    RemoveSpecialSignalHandlerFn(SIGSEGV, art_sigsegv_handler);\n    RemoveSpecialSignalHandlerFn(SIGBUS, art_sigsegv_handler);\n"))
change("art/runtime/fault_handler.h",
       ("    return CanDoImplicitNullCheckOn(fault_address);", "    return CanDoImplicitNullCheckOn(fault_address >= ART_HEAP_BASE ? fault_address - ART_HEAP_BASE : fault_address);"))
change("art/runtime/arch/arm64/context_arm64.cc")
every("art/runtime/arch/arm64/context_arm64.cc", "uint64_t", "uintptr_t")
change("art/runtime/arch/arm64/context_arm64.h", ("  uint64_t * fprs_[", "  uintptr_t* fprs_["))

# --- calls into native code -----------------------------------------------------------------------------------------------------
# On a Mac an argument that goes on the stack takes as many bytes as its type has, where Linux gives each one eight.
JNI = "art/runtime/entrypoints/quick/quick_trampoline_entrypoints.cc"
change(JNI,
       ("  void AdvanceInt(uint32_t val) {\n    if (HaveIntGpr()) {", "  void AdvanceInt(uint32_t val, size_t size = 4u) {\n    if (HaveIntGpr()) {"),
       ("      stack_entries_++;\n      if (kMultiGPRegistersWidened) {\n        DCHECK_EQ(sizeof(uintptr_t), sizeof(int64_t));\n        PushStack(static_cast<int64_t>(bit_cast<int32_t, uint32_t>(val)));\n      } else {\n        PushStack(val);\n      }",
        "      PushStack(val, size);"),
       ("      stack_entries_++;  // TODO: have a field for pointer length as multiple of 32b\n", ""),
       ("        PushStack(static_cast<uintptr_t>(val));\n        stack_entries_++;\n      } else {\n        PushStack(static_cast<uintptr_t>(val & 0xFFFFFFFF));\n        PushStack(static_cast<uintptr_t>((val >> 32) & 0xFFFFFFFF));\n        stack_entries_ += 2;\n      }\n      gpr_index_ = 0;",
        "        PushStack(static_cast<uintptr_t>(val));\n      }\n      gpr_index_ = 0;"),
       ("        PushStack(static_cast<uintptr_t>(val));\n        stack_entries_++;\n      } else {\n        PushStack(static_cast<uintptr_t>(val & 0xFFFFFFFF));\n        PushStack(static_cast<uintptr_t>((val >> 32) & 0xFFFFFFFF));\n        stack_entries_ += 2;\n      }\n      fpr_index_ = 0;",
        "        PushStack(static_cast<uintptr_t>(val));\n      }\n      fpr_index_ = 0;"),
       ("      stack_entries_++;\n      PushStack(static_cast<uintptr_t>(val));\n      fpr_index_ = 0;", "      PushStack(static_cast<uintptr_t>(val), 4u);\n      fpr_index_ = 0;"),
       ("    return stack_entries_;\n", "    return RoundUp(stack_bytes_, sizeof(uintptr_t)) / sizeof(uintptr_t);\n"),
       ("  void PushStack(uintptr_t val) {\n    delegate_->PushStack(val);\n  }", "  void PushStack(uintptr_t val, size_t size = sizeof(uintptr_t)) {\n    stack_bytes_ = RoundUp(stack_bytes_, size);\n    delegate_->PushStack(stack_bytes_, val, size);\n    stack_bytes_ += size;\n  }\n\n  size_t stack_bytes_ = 0u;"),
       ("  void PushStack(uintptr_t /* val */) {", "  void PushStack(size_t, uintptr_t, size_t) {"),
       ("  void PushStack(uintptr_t val) {\n    *cur_stack_arg_ = val;\n    cur_stack_arg_++;\n  }", "  void PushStack(size_t offset, uintptr_t val, size_t size) {\n    memcpy(reinterpret_cast<uint8_t*>(cur_stack_arg_) + offset, &val, size);\n  }"),
       ("        case Primitive::kPrimInt:\n          sm.AdvanceInt(0);", "        case Primitive::kPrimInt:\n          sm.AdvanceInt(0, Primitive::ComponentSize(cur_type_));"),
       ("      sm_.AdvanceInt(*reinterpret_cast<jint*>(GetParamAddress()));", "      sm_.AdvanceInt(*reinterpret_cast<jint*>(GetParamAddress()), Primitive::ComponentSize(type));"))

# --- assembly -------------------------------------------------------------------------------------------------------------------
# A reference in a register is the whole address, or 0. Storing one takes the low half, which is the reference. After loading one,
# ART_HEAP_BASE has to be put into the high half: machasm.py makes that of the two markers here.
#   UNPOISON_HEAP_REF  always puts it in. ART has this at the places that load from an object, as it can keep references negated.
#                      A null becomes ART_HEAP_BASE, for which "cbz w" still holds, and which faults when read.
#   DECODE_REF         leaves null 0, for where the runtime's C++ gets it.
# Between compiled methods only the low half of an argument counts, and the one called makes the address of it. What a method returns
# is whole.
change("art/runtime/arch/arm64/asm_support_arm64.S",
       (".macro UNPOISON_HEAP_REF rRef\n#ifdef USE_HEAP_POISONING\n    neg \\rRef, \\rRef\n#endif  // USE_HEAP_POISONING\n.endm",
        ".macro UNPOISON_HEAP_REF rRef\n    eor \\rRef, \\rRef, \\rRef, ror #28\n.endm\n\n.macro DECODE_REF rRef\n    eor \\rRef, \\rRef, \\rRef, ror #29\n.endm"),
       (".macro POISON_HEAP_REF rRef\n#ifdef USE_HEAP_POISONING\n    neg \\rRef, \\rRef\n#endif  // USE_HEAP_POISONING", ".macro POISON_HEAP_REF rRef"))
change("art/runtime/arch/arm64/quick_entrypoints_arm64.S", ("ENTRY art_quick_aput_obj\n    cbz x2,", "ENTRY art_quick_aput_obj\n    cbz w2,"))

MAIN, OBJECT, ARRAY, INVOKE = (f"art/runtime/interpreter/mterp/arm64ng/{n}.S" for n in ("main", "object", "array", "invoke"))
HEAP, DECODE = "; UNPOISON_HEAP_REF {}\n", "; DECODE_REF {}\n"  # on the same line, as gen_mterp.py minds the indentation
change(MAIN,
       ("      ldp wDEXFILE, \\access_flags, [x0, #ART_METHOD_DECLARING_CLASS_OFFSET]\n    .else\n      ldr wDEXFILE, [x0, #ART_METHOD_DECLARING_CLASS_OFFSET]\n    .endif\n",
        "      ldp wDEXFILE, \\access_flags, [x0, #ART_METHOD_DECLARING_CLASS_OFFSET]\n    .else\n      ldr wDEXFILE, [x0, #ART_METHOD_DECLARING_CLASS_OFFSET]\n    .endif\n    UNPOISON_HEAP_REF wDEXFILE\n"),
       ("   lsr     wip2, \\holder, #CARD_TABLE_CARD_SHIFT\n", "   lsr     ip2, \\holder, #CARD_TABLE_CARD_SHIFT\n"),
       ("    ldr wip, [x0, #ART_METHOD_DECLARING_CLASS_OFFSET]\n", "    ldr wip, [x0, #ART_METHOD_DECLARING_CLASS_OFFSET]\n    UNPOISON_HEAP_REF wip\n"))
# The instructions have to start at a multiple of 16 KB. Android has four copies, of which one does wherever the library is loaded. Here a
# page has 16 KB, so one is enough.
change(MAIN,
       ('%   return ["nterp0_", "nterp1_", "nterp2_", "nterp3_"]', '%   return ["nterp3_"]'),
       ("%   if prefix_number == 0:", "%   if prefix_number == 3:"),
       ("artNterpAsmInstructionStart = nterp0_op_nop", "artNterpAsmInstructionStart = nterp3_op_nop"),
       ("      .balign 4096\n", "      .balign 16384\n"))
every(OBJECT, "WRITE_BARRIER_NOT_NULL w", "WRITE_BARRIER_NOT_NULL x")
every(OBJECT, "   ldr     w0, [x0, ART_METHOD_DECLARING_CLASS_OFFSET]\n", "   ldr     w0, [x0, ART_METHOD_DECLARING_CLASS_OFFSET]" + HEAP.format("w0"))
every(OBJECT, "     UNPOISON_HEAP_REF w0\n", "")          # these go straight into a register of the method's, as they are
for text, reg in (("// w0<- vA (object)", "w0"), ("// w0<- vB (object)", "w0"), ("// w3<- object we're operating on", "w3"), ("// vB (object we're operating on)", "w2")):
    every(OBJECT, text, HEAP.format(reg)[:-1] + "  " + text)
every(OBJECT, "   lsr     x0, x0, #32\n", "   lsr     x0, x0, #32" + HEAP.format("w0"))
change(ARRAY,
       ("      UNPOISON_HEAP_REF w0\n", ""),
       ("    GET_VREG w0, w9                     // w0<- vBB (array object)\n", "    GET_VREG w0, w9" + HEAP.format("w0")),
       ("    GET_VREG w0, w2                     // w0<- vBB (array object)\n", "    GET_VREG w0, w2" + HEAP.format("w0")),
       ("      GET_VREG w2, w9                   // w2<- vAA\n", "      GET_VREG w2, w9\n%   if is_object:\n      UNPOISON_HEAP_REF w2\n%   pass\n"),
       ("    GET_VREG w0, w1                     // w0<- vB (object ref)\n", "    GET_VREG w0, w1" + HEAP.format("w0")),
       ("    GET_VREG w1, w3                     // w1<- vAA (array object)\n", "    GET_VREG w1, w3" + DECODE.format("w1")))
change(INVOKE,
       ("%def get_receiver(dest, args, range):\n%  if range:\n     GET_VREG ${dest}, ${args}\n%  else:\n     and ${dest}, ${args}, #0xf\n     GET_VREG ${dest}, ${dest}\n",
        "%def get_receiver(dest, args, range):\n%  if range:\n     GET_VREG ${dest}, ${args}; UNPOISON_HEAP_REF ${dest}\n%  else:\n     and ${dest}, ${args}, #0xf\n     GET_VREG ${dest}, ${dest}; UNPOISON_HEAP_REF ${dest}\n"),
       ("   add w0, w0, #MIRROR_CLASS_VTABLE_OFFSET_64", "   add x0, x0, #MIRROR_CLASS_VTABLE_OFFSET_64"),
       ("   add w2, w2, #MIRROR_CLASS_VTABLE_OFFSET_64", "   add x2, x2, #MIRROR_CLASS_VTABLE_OFFSET_64"))
change("art/runtime/interpreter/mterp/arm64ng/control_flow.S",
       ("%       if is_object:\n.L${opcode}_restore", "%       if is_object:\n          DECODE_REF w0\n.L${opcode}_restore"),
       ("  GET_VREG w0, w2                      // r0<- vAA (exception object)\n", "  GET_VREG w0, w2" + DECODE.format("w0")))
every("art/runtime/interpreter/mterp/arm64ng/other.S", "    GET_VREG w0, w2\n    bl art_quick_", "    GET_VREG w0, w2" + DECODE.format("w0") + "    bl art_quick_")

# --- the rest that is Linux's ---------------------------------------------------------------------------------------------------
change("art/libartbase/base/utils.h",
       ("bool IsKernelVersionAtLeast(int reqd_major, int reqd_minor);\n#endif", "bool IsKernelVersionAtLeast(int reqd_major, int reqd_minor);\n#else\ninline bool IsKernelVersionAtLeast(int, int) { return false; }  // of Linux\n#endif"))
change("art/libelffile/elf/elf_utils.h", ("#ifndef __BIONIC__\n#define ELF_ST_BIND", "#if 0  // elf.h here is bionic's\n#define ELF_ST_BIND"))
change("art/libartbase/base/globals_unix.cc", ("#ifndef ART_STATIC_LIBARTBASE", "#if 0  // it is a part of libart here"))
change("art/runtime/interpreter/mterp/nterp.cc",
       ("(kRuntimeISA == InstructionSet::kArm64 || kRuntimeISA == InstructionSet::kArm) ? 4 : 1;", "1;  // see patch.py, main.S"))
change("art/sigchainlib/sigchain.cc",
       ("#if !defined(__BIONIC__)\n#define SA_RESTORER", "#if !defined(__BIONIC__) && !defined(__APPLE__)\n#define SA_RESTORER"),
       ("#elif defined(ANDROID_HOST_MUSL)\n  constexpr", "#elif defined(__APPLE__)\n  constexpr const char* libc_name = \"/usr/lib/libSystem.B.dylib\";\n#elif defined(ANDROID_HOST_MUSL)\n  constexpr"))
# --- what is switched off for macOS, where nothing of this ever ran --------------------------------------------------------------
every("art/runtime/entrypoints/quick/quick_alloc_entrypoints.cc", "#if !defined(__APPLE__) || !defined(__LP64__)", "#if 1  // macOS too")
change("art/runtime/runtime.cc",
       ("RoundDown(static_cast<uintptr_t>(Context::kBadGprBase), gPageSize);", "ART_HEAP_BASE + RoundDown(static_cast<uintptr_t>(Context::kBadGprBase), gPageSize);"))
change("art/runtime/thread.cc",
       ("  return Thread::GetCpuNanoTime() / 1000;\n#else  // __APPLE__\n  UNIMPLEMENTED(WARNING);\n  return -1;", "  return Thread::GetCpuNanoTime() / 1000;\n#else  // __APPLE__\n  return Thread::GetCpuNanoTime() / 1000;"),
       ("         static_cast<uint64_t>(now.tv_nsec);\n#else  // __APPLE__\n  UNIMPLEMENTED(WARNING);\n  return -1;",
        "         static_cast<uint64_t>(now.tv_nsec);\n#else  // __APPLE__\n  thread_basic_info info;\n  mach_msg_type_number_t count = THREAD_BASIC_INFO_COUNT;\n"
        "  if (thread_info(pthread_mach_thread_np(tlsPtr_.pthread_self), THREAD_BASIC_INFO, reinterpret_cast<thread_info_t>(&info), &count) != 0) {\n    return 0;\n  }\n"
        "  return (info.user_time.seconds + info.system_time.seconds) * UINT64_C(1000000000) +\n         (info.user_time.microseconds + info.system_time.microseconds) * UINT64_C(1000);"),
       ("namespace art HIDDEN {\n", "#include <mach/mach.h>\n#undef PAGE_SIZE\n\nnamespace art HIDDEN {\n"))
change("art/runtime/oat/oat_quick_method_header.cc",
       ("#ifndef __APPLE__\n#include <link.h>  // for dl_iterate_phdr.\n#endif", "#include <dlfcn.h>\n#include <mach-o/getsect.h>"),
       ("#ifndef __APPLE__\n  auto callback", "#ifdef __APPLE__\n  Dl_info info;\n  unsigned long size = 0;\n  CHECK_NE(dladdr(reinterpret_cast<void*>(Runtime::Current), &info), 0);\n"
        "  const uint8_t* text = getsegmentdata(reinterpret_cast<const mach_header_64*>(info.dli_fbase), \"__TEXT\", &size);\n  result = ArrayRef<const uint8_t>(text, size);\n#else\n  auto callback"),
       ("#ifndef __APPLE__\n  static ArrayRef", "#if 1  // macOS too\n  static ArrayRef"))
change("art/libartbase/base/utils.cc",
       ("  uint64_t owner;\n  CHECK_PTHREAD_CALL(pthread_threadid_np, (nullptr, &owner), __FUNCTION__);  // Requires Mac OS 10.6\n  return owner;", "  return capdroid_gettid();"),
       ("namespace art {\n\nusing android::base::ReadFileToString;", "extern \"C\" int capdroid_gettid();\n\nnamespace art {\n\nusing android::base::ReadFileToString;"))
change("art/runtime/lock_word-inl.h", ("return value_ << kForwardingAddressShift;", "return ART_HEAP_BASE + (value_ << kForwardingAddressShift);"))
change("art/libartbase/base/time_utils.cc", ("  UNIMPLEMENTED(WARNING);\n  return -1;", "  return clock_gettime_nsec_np(CLOCK_THREAD_CPUTIME_ID);"))
every("art/runtime/gc/space/space.cc", "objects\", nullptr, capacity);", "objects\", reinterpret_cast<uint8_t*>(ART_HEAP_BASE), capacity);")
# macOS drops an ignored signal even when a thread waits for it, and what a shell starts in the background ignores this one
change("art/runtime/signal_catcher.cc", ("  SetHaltFlag(false);\n", "  SetHaltFlag(false);\n  signal(SIGQUIT, SIG_DFL);\n"))
change("libcore/ojluni/src/main/native/jvm_md.h", ('#define JNI_LIB_SUFFIX ".dylib"', '#define JNI_LIB_SUFFIX ".so"  // as apps expect'))
change("art/runtime/common_throws.cc",
       ("  uint32_t throw_dex_pc;\n  ArtMethod* method = Thread::Current()->GetCurrentMethod(&throw_dex_pc);\n  CodeItemInstructionAccessor accessor(method->DexInstructions());\n  CHECK_LT(throw_dex_pc, accessor.InsnsSizeInCodeUnits());\n  const Instruction& instr = accessor.InstructionAt(throw_dex_pc);\n  if (check",
        "  addr = addr >= ART_HEAP_BASE ? addr - ART_HEAP_BASE : addr;  // null may have been made an address\n  uint32_t throw_dex_pc;\n  ArtMethod* method = Thread::Current()->GetCurrentMethod(&throw_dex_pc);\n  CodeItemInstructionAccessor accessor(method->DexInstructions());\n  CHECK_LT(throw_dex_pc, accessor.InsnsSizeInCodeUnits());\n  const Instruction& instr = accessor.InstructionAt(throw_dex_pc);\n  if (check"))
change("art/libartbase/base/macros.h", ('#define HIDDEN __attribute__((visibility("hidden")))', "#define HIDDEN  // dex2oat uses more of libart than Android's exports"))
# --- compiled code --------------------------------------------------------------------------------------------------------------
# A register that holds a reference counts by its lower half only; the upper one may be 0 or the base. What uses it as an address puts
# the base there first (HeapBase), which leaves the reference as it is, and what hands it to C++ makes null 0 (HeapPointer).
change("art/compiler/optimizing/common_arm64.h",
       ("inline vixl::aarch64::MemOperand HeapOperand(const vixl::aarch64::Register& base,\n                                                    size_t offset = 0) {",
        """// The assembler that this thread generates code with
inline thread_local vixl::aarch64::MacroAssembler* heap_masm = nullptr;

// Makes the reference in `ref`, which is not null or about to be found out to be, an address.
inline vixl::aarch64::Register HeapBase(const vixl::aarch64::Register& ref) {
  heap_masm->Orr(ref.X(), ref.X(), ART_HEAP_BASE);
  return ref.X();
}

// Makes the reference in `ref` a pointer: an address or 0.
inline vixl::aarch64::Register HeapPointer(const vixl::aarch64::Register& ref) {
  vixl::aarch64::Label null;
  heap_masm->Mov(ref.W(), ref.W(), vixl::aarch64::kDontDiscardForSameWReg);
  heap_masm->Cbz(ref.X(), &null);
  heap_masm->Orr(ref.X(), ref.X(), ART_HEAP_BASE);
  heap_masm->Bind(&null);
  return ref.X();
}

inline vixl::aarch64::MemOperand HeapOperand(const vixl::aarch64::Register& base,
                                                    size_t offset = 0) {"""),
       ("  return vixl::aarch64::MemOperand(base.X(), offset);", "  return vixl::aarch64::MemOperand(HeapBase(base), offset);"),
       ("  return vixl::aarch64::MemOperand(base.X(), regoffset, shift, shift_amount);", "  return vixl::aarch64::MemOperand(HeapBase(base), regoffset, shift, shift_amount);"))
CODE, INTRINSICS = "art/compiler/optimizing/code_generator_arm64.cc", "art/compiler/optimizing/intrinsics_arm64.cc"
change(CODE,
       ("  blocked_registers_ = ComputeBlockedRegisters(graph);\n", "  helpers::heap_masm = GetVIXLAssembler();\n  blocked_registers_ = ComputeBlockedRegisters(graph);\n"),
       ("  __ Lsr(temp, object, gc::accounting::CardTable::kCardShift);\n  // Write", "  __ Lsr(temp.X(), helpers::HeapBase(object), gc::accounting::CardTable::kCardShift);\n  // Write"),
       ("  __ Lsr(temp, object, gc::accounting::CardTable::kCardShift);\n  // assert", "  __ Lsr(temp.X(), helpers::HeapBase(object), gc::accounting::CardTable::kCardShift);\n  // assert"),
       ("  ValidateInvokeRuntime(entrypoint, instruction, slow_path);\n",
        "  ValidateInvokeRuntime(entrypoint, instruction, slow_path);\n  for (uint32_t refs = ReferenceArguments(entrypoint), i = 0; (refs >> i) != 0u; ++i) {\n    if ((refs >> i) & 1u) {\n      helpers::HeapPointer(InvokeRuntimeCallingConvention().GetRegisterAt(i));\n    }\n  }\n"),
       ("void CodeGeneratorARM64::InvokeRuntime(QuickEntrypointEnum entrypoint,",
        """// Which of the first registers hold references to objects, as a mask
static uint32_t ReferenceArguments(QuickEntrypointEnum entrypoint) {
  switch (entrypoint) {
    case kQuickAllocArrayResolved: case kQuickAllocArrayResolved8: case kQuickAllocArrayResolved16: case kQuickAllocArrayResolved32:
    case kQuickAllocArrayResolved64: case kQuickAllocObjectResolved: case kQuickAllocObjectInitialized: case kQuickAllocObjectWithChecks:
    case kQuickAllocStringObject: case kQuickAllocStringFromBytes: case kQuickAllocStringFromString: case kQuickInitializeStaticStorage:
    case kQuickLockObject: case kQuickUnlockObject: case kQuickJniLockObject: case kQuickJniUnlockObject: case kQuickDeliverException:
    case kQuickIndexOf:
      return 0b1;
    case kQuickInstanceofNonTrivial: case kQuickCheckInstanceOf: case kQuickStringCompareTo:
      return 0b11;
    case kQuickAllocStringFromChars:
      return 0b100;
    case kQuickSet8Instance: case kQuickSet16Instance: case kQuickSet32Instance: case kQuickSet64Instance: case kQuickSetObjStatic:
    case kQuickGetByteInstance: case kQuickGetBooleanInstance: case kQuickGetShortInstance: case kQuickGetCharInstance:
    case kQuickGet32Instance: case kQuickGet64Instance: case kQuickGetObjInstance:
      return 0b10;
    case kQuickSetObjInstance:
      return 0b110;
    case kQuickAputObject:
      return 0b101;
    default:
      return 0;
  }
}

void CodeGeneratorARM64::InvokeRuntime(QuickEntrypointEnum entrypoint,"""),
       ("          __ Ldr(length, MemOperand(obj.X(), adjusted_offset));", "          __ Ldr(length, MemOperand(helpers::HeapBase(obj), adjusted_offset));"),
       ("  __ Ldr(temp, MemOperand(temp, mirror::Class::ImtPtrOffset(kArm64PointerSize).Uint32Value()));", "  __ Ldr(temp, MemOperand(helpers::HeapBase(temp), mirror::Class::ImtPtrOffset(kArm64PointerSize).Uint32Value()));"),
       ("  // temp = temp->GetMethodAt(method_offset);\n  __ Ldr(temp, MemOperand(temp, method_offset));", "  // temp = temp->GetMethodAt(method_offset);\n  __ Ldr(temp, MemOperand(helpers::HeapBase(temp), method_offset));"),
       ("           MemOperand(XRegisterFrom(locations->InAt(0)), method_offset));", "           MemOperand(helpers::HeapBase(XRegisterFrom(locations->InAt(0))), method_offset));"),
       ("MemOperand(XRegisterFrom(locations->InAt(0)),\n        mirror::Class::ImtPtrOffset", "MemOperand(helpers::HeapBase(XRegisterFrom(locations->InAt(0))),\n        mirror::Class::ImtPtrOffset"),
       ("    return MemOperand(base.X(), InputRegisterAt(instruction, 1).X());", "    return MemOperand(helpers::HeapBase(base), InputRegisterAt(instruction, 1).X());"),
       ("    return SVEMemOperand(base.X(), XRegisterFrom(index), LSL, shift);", "    return SVEMemOperand(helpers::HeapBase(base), XRegisterFrom(index), LSL, shift);"),
       ("  return SVEMemOperand(scratch->X(), XRegisterFrom(index), LSL, shift);", "  return SVEMemOperand(helpers::HeapBase(*scratch), XRegisterFrom(index), LSL, shift);"),
       ("      default:\n        break;\n    }\n  }\n  codegen_->GenerateFrameExit();", "      default:\n        break;\n    }\n  }\n  if (ret->InputAt(0)->GetType() == DataType::Type::kReference) {\n    helpers::HeapPointer(x0);\n  }\n  codegen_->GenerateFrameExit();"))
every(INTRINSICS, "      mem_op = MemOperand(base.X(), ", "      mem_op = MemOperand(helpers::HeapPointer(base), ")   # sun.misc.Unsafe: with null the offset is an address
every(INTRINSICS, "    mem_op = MemOperand(base.X(), ", "    mem_op = MemOperand(helpers::HeapPointer(base), ")
every(INTRINSICS, "  __ Add(tmp_ptr, base.X(), Operand(offset));", "  __ Add(tmp_ptr, helpers::HeapPointer(base), Operand(offset));")
every(INTRINSICS, "    __ Add(tmp_ptr, base_.X(), Operand(offset_));", "    __ Add(tmp_ptr, helpers::HeapPointer(base_), Operand(offset_));")
every(INTRINSICS, "MemOperand(str.X(), ", "MemOperand(helpers::HeapBase(str), ")
every(INTRINSICS, "MemOperand(arg.X(), ", "MemOperand(helpers::HeapBase(arg), ")
every(INTRINSICS, "MemOperand(array, length_offset)", "MemOperand(helpers::HeapBase(array), length_offset)")
every(INTRINSICS, "    __ Add(dest, base, D", "    __ Add(dest, helpers::HeapBase(base), D")
every(INTRINSICS, "      __ Add(dest, base, data_offset);", "      __ Add(dest, helpers::HeapBase(base), data_offset);")
every(INTRINSICS, "MemOperand(dest, class_offset)", "MemOperand(helpers::HeapBase(dest), class_offset)")
every(INTRINSICS, "MemOperand(src, class_offset)", "MemOperand(helpers::HeapBase(src), class_offset)")
every(INTRINSICS, "__ Add(ptr, array, array_data_offset", "__ Add(ptr, helpers::HeapBase(array), array_data_offset")
every(INTRINSICS, "target.object.X(), target.offset.X()", "helpers::HeapBase(target.object), target.offset.X()")
change(INTRINSICS,
       ("  __ Add(dst_ptr, dstObj, Operand(data_offset));", "  __ Add(dst_ptr, helpers::HeapBase(dstObj), Operand(data_offset));"),
       ("  __ Add(src_ptr, srcObj, Operand(value_offset));", "  __ Add(src_ptr, helpers::HeapBase(srcObj), Operand(value_offset));"),
       ("    __ Add(receiver_class.X(), receiver_class.X(), vtable_offset);", "    __ Add(receiver_class.X(), helpers::HeapBase(receiver_class), vtable_offset);"),
       ("    __ Ldr(method, MemOperand(method, mirror::Class::ImtPtrOffset", "    __ Ldr(method, MemOperand(helpers::HeapBase(method), mirror::Class::ImtPtrOffset"))
change("art/compiler/utils/arm64/jni_macro_assembler_arm64.cc",
       ("  ___ Ldr(reg, MEM_OP(reg.X()));\n}\n\nvoid Arm64JNIMacroAssembler::TryToTransitionFromRunnableToNative(",
        "  ___ Ldr(reg, MEM_OP(reg.X()));\n  ___ Cbz(reg, Arm64JNIMacroLabel::Cast(resume)->AsArm64());\n  ___ Orr(reg.X(), reg.X(), ART_HEAP_BASE);\n}\n\nvoid Arm64JNIMacroAssembler::TryToTransitionFromRunnableToNative("))
change("art/runtime/thread.cc",
       ("          if (*ref_addr != nullptr) {\n            vreg_info.VisitRegister(ref_addr, i, this);",
        "          *ref_addr = reinterpret_cast32<mirror::Object*>(static_cast<uint32_t>(reinterpret_cast<uintptr_t>(*ref_addr)));  // see common_arm64.h\n          if (*ref_addr != nullptr) {\n            vreg_info.VisitRegister(ref_addr, i, this);"))
change("art/compiler/optimizing/optimizing_compiler.cc", ("      if (compiler_options.IsFast()) {", "      if (false && compiler_options.IsFast()) {  // it has a code generator of its own, which knows nothing of ART_HEAP_BASE"))
every("art/runtime/arch/arm64/jni_entrypoints_arm64.S", "    LOCK_OBJECT_FAST_PATH x15", "    UNPOISON_HEAP_REF w15\n    LOCK_OBJECT_FAST_PATH x15")
every("art/runtime/arch/arm64/jni_entrypoints_arm64.S", "    UNLOCK_OBJECT_FAST_PATH x15", "    UNPOISON_HEAP_REF w15\n    UNLOCK_OBJECT_FAST_PATH x15")
every(CODE, "                                        out.X(),\n", "                                        helpers::HeapBase(out),\n")  # the address of a JIT's root, of which the literal has the lower half
# macOS wants its own kind of memory for generated code: writable for the one thread that asks for it, executable for the others. It takes
# a wished address, but no forced one.
change("art/runtime/jit/jit_memory_region.cc",
       ("    exec_pages = data_pages.RemapAtEnd(divider,\n                                       exec_cache_name.c_str(),\n                                       kProtRX,\n                                       base_flags | MAP_FIXED,\n                                       mem_fd.get(),\n                                       (mem_fd.get() >= 0) ? data_capacity : 0,\n                                       &error_str);",
        "    data_pages.SetSize(data_capacity);\n    void* code = mmap(divider, exec_capacity, kProtRWX, MAP_PRIVATE | MAP_ANON | MAP_JIT, -1, 0);\n    if (code == divider) {\n      exec_pages = MemMap::MapPlaceholder(exec_cache_name.c_str(), divider, exec_capacity);\n    }"))
change("art/runtime/jit/jit_scoped_code_cache_write.h",
       ("    if (kIsDebugBuild || !region.HasDualCodeMapping()) {\n      ScopedTrace trace(\"mprotect all\");\n      const MemMap* const updatable_pages = region.GetUpdatableCodeMapping();\n      if (updatable_pages != nullptr) {\n        int prot = region.HasDualCodeMapping() ? kProtRW : kProtRWX;\n        CheckedCall(mprotect, \"Cache +W\", updatable_pages->Begin(), updatable_pages->Size(), prot);\n      }\n    }",
        "    if (depth_++ == 0) {\n      pthread_jit_write_protect_np(0);\n    }"),
       ("    if (kIsDebugBuild || !region_.HasDualCodeMapping()) {\n      ScopedTrace trace(\"mprotect code\");\n      const MemMap* const updatable_pages = region_.GetUpdatableCodeMapping();\n      if (updatable_pages != nullptr) {\n        int prot = region_.HasDualCodeMapping() ? kProtR : kProtRX;\n        CheckedCall(mprotect, \"Cache -W\", updatable_pages->Begin(), updatable_pages->Size(), prot);\n      }\n    }",
        "    if (--depth_ == 0) {\n      pthread_jit_write_protect_np(1);\n    }"),
       (" private:\n  const JitMemoryRegion& region_;", " private:\n  static inline thread_local int depth_ = 0;\n  const JitMemoryRegion& region_;"))
change("art/libartbase/base/mem_map.h", ("static constexpr bool kMadviseZeroes = false;", "static constexpr bool kMadviseZeroes = true;  // see capdroid_madvise"))
change("art/libartbase/base/mem_map.cc", ("  RawClearMemory(page_begin, page_end);\n  madvise(page_begin, page_end - page_begin, MADV_FREE_REUSABLE);", "  madvise(page_begin, page_end - page_begin, MADV_DONTNEED);"))
change(CODE, ("  __ Str(wzr, GetExceptionTlsAddress());", "  __ Str(xzr, GetExceptionTlsAddress());"))
change("art/compiler/optimizing/optimizing_compiler.cc", ("  if (compilation_kind == CompilationKind::kFast) {\n    if (!compiler_options.GetDebuggable()) {", "  if (compilation_kind == CompilationKind::kFast) {\n    if (false && !compiler_options.GetDebuggable()) {"))
# A register of a frame holds a reference as the heap does
change("art/runtime/stack.cc", ("      return reinterpret_cast<mirror::Object*>(value);", "      return reinterpret_cast32<mirror::Object*>(value);"))
change("art/runtime/monitor.cc", ("mirror::Object* mp = reinterpret_cast<mirror::Object*>(value);", "mirror::Object* mp = reinterpret_cast32<mirror::Object*>(value);"))
change("art/openjdkjvmti/ti_method.cc", ("obj(reinterpret_cast<art::mirror::Object*>(ptr_val))", "obj(art::reinterpret_cast32<art::mirror::Object*>(ptr_val))"))
# There is no dlopen of Android's compiled files here: they are always read by ART's own loader
change("art/runtime/oat/oat_file.cc", ("  UNUSED(shared_objects_before_);\n  LOG(FATAL) << \"Should not reach here.\";\n  UNREACHABLE();\n", "  UNUSED(shared_objects_before_);\n"))
# The collector used here does not move objects, but compacting the heap now and then does
# macOS gives the flags that one asks with back as if they were what happened
change("system/libbase/cmsg.cpp", ("  int flags = MSG_TRUNC | MSG_CTRUNC;\n", "  int flags = 0;\n"))
# A crash is told from the start, not only once the runtime is half there
change("art/runtime/runtime.cc", ("  RuntimeArgumentMap runtime_options;\n  return ParseOptions(raw_options,", "  InitPlatformSignalHandlers();\n  RuntimeArgumentMap runtime_options;\n  return ParseOptions(raw_options,"))
change("art/runtime/runtime.cc", ("if (GetJit() != nullptr && GetHeap()->IsMovingGc()) {", "if (GetJit() != nullptr) {"))
for kind in ("ByteArray", "Class", "IntArray"):
    every("art/runtime/interpreter/unstarted_runtime.cc", f"reinterpret_cast<mirror::{kind}*>(args[", f"reinterpret_cast32<mirror::{kind}*>(args[")
change("art/runtime/quick_exception_handler.cc", ("SetVRegReference(vreg, reinterpret_cast<mirror::Object*>(value))", "SetVRegReference(vreg, reinterpret_cast32<mirror::Object*>(value))"))
change("art/runtime/interpreter/interpreter.cc", ("  return reinterpret_cast<mirror::Object*>(arg);", "  return reinterpret_cast32<mirror::Object*>(arg);"))
# An image writes addresses down with 32 bits
every("art/runtime/oat/image.h", "return reinterpret_cast<uint8_t*>(", "return reinterpret_cast32<uint8_t*>(")
change("art/runtime/oat/image.h", ('#include "base/file_utils.h"', '#include "base/casts.h"\n#include "base/file_utils.h"'))
change("art/runtime/oat/image-inl.h", ("reinterpret_cast<mirror::ObjectArray<mirror::Object>*>(image_roots_)", "reinterpret_cast32<mirror::ObjectArray<mirror::Object>*>(image_roots_)"))
every("art/runtime/gc/space/image_space.cc", " begin_(begin)", " begin_(ART_HEAP_BASE + begin)")
change("art/runtime/gc/space/image_space.cc", (" bound_(bound)", " bound_(ART_HEAP_BASE + bound)"))
change("art/dex2oat/linker/image_writer.cc", ("reinterpret_cast<void**>(&image_header->image_methods_[i]), method, PointerSize::k32)", "reinterpret_cast<void**>(&image_header->image_methods_[i]), method, PointerSize::k64)"))
change("art/dex2oat/linker/image_writer.h", ("reinterpret_cast<uintptr_t>(obj) - boot_image_begin_ < boot_image_size_", "reinterpret_cast<uintptr_t>(obj) - ART_HEAP_BASE - boot_image_begin_ < boot_image_size_"))
change("art/dex2oat/dex2oat.cc", ("image_base_ = heap->GetBootImagesStartAddress() +", "image_base_ = ART_HEAP_BASE + heap->GetBootImagesStartAddress() +"))
change("art/runtime/gc/heap.h", ("return reinterpret_cast<uintptr_t>(p) - boot_images_start_address_ < boot_images_size_;", "return reinterpret_cast<uintptr_t>(p) - ART_HEAP_BASE - boot_images_start_address_ < boot_images_size_;"))
every("art/runtime/fault_handler.cc", "heap->GetBootImagesStartAddress()", "(ART_HEAP_BASE + heap->GetBootImagesStartAddress())")
every("art/runtime/runtime_image.cc", "reinterpret_cast<uint8_t*>(image_begin_", "reinterpret_cast<uint8_t*>(ART_HEAP_BASE + image_begin_")
every("art/runtime/runtime_image.cc", "reinterpret_cast<mirror::Object*>(image_begin_", "reinterpret_cast<mirror::Object*>(ART_HEAP_BASE + image_begin_")
every("art/runtime/runtime_image.cc", "reinterpret_cast<T*>(image_begin_", "reinterpret_cast<T*>(ART_HEAP_BASE + image_begin_")
change("art/runtime/runtime_image.cc", ("return reinterpret_cast<uintptr_t>(obj) - boot_image_begin_ < boot_image_size_;", "return reinterpret_cast<uintptr_t>(obj) - ART_HEAP_BASE - boot_image_begin_ < boot_image_size_;"))
change("art/runtime/fault_handler.cc", ("!IsUint<32>(fault_pc)", "!IsUint<32>(fault_pc - ART_HEAP_BASE)"))
# A compiled app finds the core's methods in a table of 32-bit addresses
change("art/compiler/optimizing/code_generator_arm64.cc",
       ("      LoadBootImageRelRoEntry(WRegisterFrom(temp), boot_image_offset);\n", "      LoadBootImageRelRoEntry(WRegisterFrom(temp), boot_image_offset);\n      helpers::HeapBase(WRegisterFrom(temp));\n"),
       ("          NewAppImageMethodPatch(invoke->GetResolvedMethodReference(), adrp_label);\n      EmitLdrOffsetPlaceholder(ldr_label, WRegisterFrom(temp), XRegisterFrom(temp));\n",
        "          NewAppImageMethodPatch(invoke->GetResolvedMethodReference(), adrp_label);\n      EmitLdrOffsetPlaceholder(ldr_label, WRegisterFrom(temp), XRegisterFrom(temp));\n      helpers::HeapBase(WRegisterFrom(temp));\n"))
change("art/compiler/optimizing/intrinsics_arm64.cc",
       ("    vixl::aarch64::Label different_compression_loop;\n", "    helpers::HeapBase(temp1);\n    helpers::HeapBase(temp2);\n    vixl::aarch64::Label different_compression_loop;\n"))
# The object that compiled code calls a method of counts by its lower half
change(JNI, ("  ScopedQuickEntrypointChecks sqec(self);\n  DCHECK_EQ(*sp, Runtime::Current()->GetCalleeSaveMethod(CalleeSaveType::kSaveRefsAndArgs));\n  uint32_t dex_pc;\n  ArtMethod* caller_method = QuickArgumentVisitor::GetCallingMethodAndDexPc(sp, &dex_pc);\n  CodeItem",
              "  this_object = reinterpret_cast32<mirror::Object*>(static_cast<uint32_t>(reinterpret_cast<uintptr_t>(this_object.Ptr())));\n  ScopedQuickEntrypointChecks sqec(self);\n  DCHECK_EQ(*sp, Runtime::Current()->GetCalleeSaveMethod(CalleeSaveType::kSaveRefsAndArgs));\n  uint32_t dex_pc;\n  ArtMethod* caller_method = QuickArgumentVisitor::GetCallingMethodAndDexPc(sp, &dex_pc);\n  CodeItem"))
# macOS maps no file as code that nobody signed, but it lets a private mapping become code afterwards; its pages stay shared between processes
change("art/libartbase/base/mem_map_unix.cc", ("  return mmap(start, len, prot, flags, fd, fd_off);", """  if (fd >= 0 && (prot & PROT_EXEC) != 0) {
    void* at = mmap(start, len, PROT_READ | PROT_WRITE, flags, fd, fd_off);
    if (at != MAP_FAILED && mprotect(at, len, prot & ~PROT_WRITE) != 0) {
      munmap(at, len);
      return MAP_FAILED;
    }
    return at;
  }
  return mmap(start, len, prot, flags, fd, fd_off);"""))
# Android's tests of the runtime
every("art/test/454-get-vreg/get_vreg_jni.cc", "reinterpret_cast<mirror::Object*>(value", "reinterpret_cast32<mirror::Object*>(value")
every("art/test/461-get-reference-vreg/get_reference_vreg_jni.cc", "reinterpret_cast<mirror::Object*>(value)", "reinterpret_cast32<mirror::Object*>(value)")
every("art/test/543-env-long-ref/env_long_ref.cc", "reinterpret_cast<mirror::Object*>(stack_value)", "reinterpret_cast32<mirror::Object*>(stack_value)")
change("art/test/004-SignalTest/signaltest.cc",
       ("#elif defined(__aarch64__)\n  ucontext_t* uc = reinterpret_cast<ucontext_t*>(context);\n  mcontext_t* mc = reinterpret_cast<mcontext_t*>(&uc->uc_mcontext);\n  mc->pc += 4;",
        "#elif defined(__aarch64__)\n  reinterpret_cast<ucontext_t*>(context)->uc_mcontext->__ss.__pc += 4;"))
change("art/test/2037-thread-name-inherit/thread_name_inherit.cc", ("pthread_setname_np(self, ", "pthread_setname_np("))
# Java's core library
change("libcore/ojluni/src/main/native/net_util_md.h",
       ("#if defined(__linux__) || defined(MACOSX) || defined(__Fuchsia__)\nextern int NET_Timeout", "#if 1  // macOS too\nextern int NET_Timeout"))
LINUX = "libcore/luni/src/main/native/libcore_io_Linux.cpp"
change(LINUX, ("syscall(__NR_gettid)", "capdroid_gettid()"), ("syscall(__NR_memfd_create, ", "memfd_create("),
       ("mincore(ptr, byteCount, vec)", "mincore(ptr, byteCount, reinterpret_cast<char*>(vec))"), ("#ifdef ANDROID_HOST_MUSL", "#if 1  // POSIX's strerror_r"))
change("libcore/luni/src/main/native/org_apache_harmony_xml_ExpatParser.cpp",
       ("icu::Char16Ptr dest(chars.get());", "struct { char16_t* p; char16_t* get() { return p; } } dest{reinterpret_cast<char16_t*>(chars.get())};"))
STACK = "art/runtime/native_stack_dump.cc"
every(STACK, "                     [[maybe_unused]] ArtMethod* current_method,\n", "")
change(STACK, ("#elif defined(__APPLE__)\n\nvoid DumpNativeStack([[maybe_unused]] std::ostream& os,\n                     [[maybe_unused]] pid_t tid,\n                     [[maybe_unused]] const char* prefix,\n"
               "                     [[maybe_unused]] void* ucontext_ptr,\n                     [[maybe_unused]] bool skip_frames) {}", """#elif defined(__APPLE__)

}  // namespace art
#include <cxxabi.h>
#include "base/utils.h"
#include <dlfcn.h>
#include <mach/mach.h>
#include <mach/mach_vm.h>
#undef PAGE_SIZE
namespace art HIDDEN {

// Follows the frame pointers, which all native code on this Mac keeps.
void DumpNativeStack(std::ostream& os, pid_t tid, const char* prefix, void* ucontext_ptr, [[maybe_unused]] bool skip_frames) {
  if (tid != GetTid()) {
    return;
  }
  uint64_t pc = 0, lr = 0, fp = reinterpret_cast<uint64_t>(__builtin_frame_address(0));
  if (ucontext_ptr != nullptr) {
    const uint64_t* mc = reinterpret_cast<uint64_t* const*>(reinterpret_cast<char*>(ucontext_ptr) + 48)[0] + 2;
    pc = mc[32];
    lr = mc[30];
    fp = mc[29];
  }
  auto line = [&](int n, uint64_t at) {
    Dl_info info = {};
    os << prefix << "#" << (n < 10 ? "0" : "") << n << " pc " << std::hex << at << std::dec;
    if (dladdr(reinterpret_cast<void*>(at), &info) != 0 && info.dli_fname != nullptr) {
      const char* file = strrchr(info.dli_fname, '/');
      os << " " << (file != nullptr ? file + 1 : info.dli_fname) << "+" << std::hex << at - reinterpret_cast<uint64_t>(info.dli_fbase) << std::dec;
      if (info.dli_sname != nullptr) {
        int status = 0;
        char* name = abi::__cxa_demangle(info.dli_sname, nullptr, nullptr, &status);
        os << " " << (status == 0 ? name : info.dli_sname) << "+" << at - reinterpret_cast<uint64_t>(info.dli_saddr);
        free(name);
      }
    }
    os << "\\n";
  };
  int n = 0;
  if (pc != 0) {
    line(n++, pc);
    line(n++, lr);
  }
  for (uint64_t frame[2]; n < 64 && fp != 0; fp = frame[0]) {
    mach_vm_size_t got = 0;
    if (mach_vm_read_overwrite(mach_task_self(), fp, 16, reinterpret_cast<mach_vm_address_t>(frame), &got) != 0 || frame[1] == 0) {
      break;
    }
    if (frame[1] != lr) {
      line(n++, frame[1]);
    }
    if (frame[0] <= fp) {
      break;
    }
  }
}"""))
change("art/runtime/runtime_common.cc", ("#else\n  os << \"Unknown architecture/word size/OS in ucontext dump\";", """#elif defined(__APPLE__)
  const uint64_t* regs = reinterpret_cast<const uint64_t*>(context) + 2;  // see MacContext in fault_handler_arm64.cc
  for (int i = 0; i < 33; ++i) {
    DumpRegister64(os, (i < 31 ? "x" + std::to_string(i) : i == 31 ? "sp" : "pc").c_str(), regs[i]);
    if (i % 4 == 3) {
      os << '\\n';
    }
  }
#else
  os << "Unknown architecture/word size/OS in ucontext dump";"""))
change("art/runtime/oat/oat_file.cc", ("sdm_st.st_mtim)", "sdm_st.st_mtimespec)"))
change("art/runtime/gc/collector/mark_compact.cc",
       ("info->si_syscall == __NR_ioctl", "false"))
every("art/runtime/gc/collector/mark_compact.cc", "uc_mcontext.regs[", "uc_mcontext->__ss.__x[")
change("system/libbase/file.cpp",
       ("content->resize_and_overwrite(sb.st_size, [&n, &fd](char* buf, size_t size) noexcept {", "content->resize(sb.st_size);\n    content->resize([&n, &fd](char* buf, size_t size) noexcept {"),
       ("      return bytes_read;\n    });", "      return bytes_read;\n    }(content->data(), content->size()));"))

# --- stack arguments in compiled JNI code ----------------------------------------------------------------------------------------
# The same layout as above ("calls into native code"), for the stubs that the compiler makes. Compiled Java code that calls a
# @CriticalNative method itself can only place 8-byte and 4-byte slots, so methods with arguments on the stack go through their stub.
change("art/compiler/jni/quick/arm64/calling_convention_arm64.cc",
       ("  size_t offset = displacement_.Int32Value() - OutFrameSize() + (args_on_stack * kFramePointerSize);",
        """  UNUSED(args_on_stack);
  std::string_view shorty = GetShorty();
  const size_t extra = NumberOfExtraArgumentsForJni();                    // JNIEnv* and jclass, always in registers
  const size_t receiver = (IsCriticalNative() || IsStatic()) ? 0u : 1u;    // `this` is not in the shorty
  size_t ints = extra + receiver, fps = 0u, at = 0u, packed = 0u;
  for (size_t i = 1u; i < shorty.length(); ++i) {
    const char t = shorty[i];
    const size_t size = (t == 'Z' || t == 'B') ? 1u : (t == 'C' || t == 'S') ? 2u : (t == 'I' || t == 'F') ? 4u : 8u;
    const bool fp = t == 'F' || t == 'D';
    if (fp && fps < kMaxFloatOrDoubleRegisterArguments) {
      ++fps;
    } else if (!fp && ints < kMaxIntLikeRegisterArguments) {
      ++ints;
    } else {
      at = RoundUp(at, size);
      if (i == itr_args_ - extra - receiver + 1u) {
        packed = at;
      }
      at += size;
    }
  }
  size_t offset = displacement_.Int32Value() - OutFrameSize() + packed;"""))
change("art/compiler/optimizing/sharpening.cc",
       ("  if (method_load_kind != MethodLoadKind::kRuntimeCall && callee->IsCriticalNative()) {",
        "  if (method_load_kind != MethodLoadKind::kRuntimeCall && callee->IsCriticalNative() &&\n"
        "      arm64::GetCriticalNativeCallArgsSize(callee->GetShortyView()) == 0u) {"),
       ('#include "sharpening.h"\n', '#include "sharpening.h"\n\n#include "arch/arm64/jni_frame_arm64.h"\n'))

# --- what Android's tests of the runtime find missing ----------------------------------------------------------------------------
# libcore opens files and follows links through engine/crates/linux (proc.rs), which has Linux's /proc/self/maps and smaps
change(LINUX, ("TEMP_FAILURE_RETRY(open(path.c_str(), flags, mode))", "TEMP_FAILURE_RETRY(capdroid_open_java(path.c_str(), flags, mode))"))
change("libcore/ojluni/src/main/native/UnixNativeDispatcher.c", ("#define open64 open\n", ""),  # compat.h's is the one
       ("RESTARTABLE(open64(path, (int)oflags, (mode_t)mode), fd);", "RESTARTABLE(capdroid_open_java(path, (int)oflags, (mode_t)mode), fd);"),
       ("RESTARTABLE((*my_openat64_func)(dfd, path, (int)oflags, (mode_t)mode), fd);",
        "RESTARTABLE(capdroid_openat_java(dfd, path, (int)oflags, (mode_t)mode), fd);"))
change("libcore/ojluni/src/main/native/io_util_md.h", ("#define open64 open\n", ""))
# thread names are cut to 15 characters as on Linux, and another thread's can be set (darwin/threads.cc)
change("art/libartbase/base/utils.cc",
       ("#if defined(__linux__) || defined(_WIN32)\n  // pthread_setname_np fails", "#if 1\n  // pthread_setname_np fails"),
       ("  errno = pthread_setname_np(thr, buf);\n",
        "#if defined(__APPLE__)\n  errno = 0;\n  if (pthread_equal(thr, pthread_self())) {\n    errno = pthread_setname_np(buf);\n"
        "  } else {\n    capdroid_name_thread(thr, buf);\n  }\n#else\n  errno = pthread_setname_np(thr, buf);\n#endif\n"),
       ('extern "C" int capdroid_gettid();', 'extern "C" int capdroid_gettid();\nextern "C" void capdroid_name_thread(pthread_t thread, const char* name);'))

# what Linux calls SIGSEGV is SIGBUS on macOS when the page is there and may not be used, so handlers are told the former
# (si_code says "alignment" for those too, so the processor's own word decides which are real alignment faults)
change("art/runtime/fault_handler.cc",
       ("static bool art_sigsegv_handler(int sig, siginfo_t* info, void* context) {\n",
        "static bool art_sigsegv_handler(int sig, siginfo_t* info, void* context) {\n  if (sig == SIGBUS && (static_cast<ucontext_t*>(context)->uc_mcontext->__es.__esr & 0x3f) != 0x21) {\n    sig = SIGSEGV;\n  }\n"))

# Java is told the system that Android runs on: apps look at os.name and os.arch, and jvmti has "Linux" written into it
change(LINUX, ("    if (TEMP_FAILURE_RETRY(uname(&buf)) == -1) {\n        return NULL; // Can't happen.\n    }\n",
               "    if (TEMP_FAILURE_RETRY(uname(&buf)) == -1) {\n        return NULL; // Can't happen.\n    }\n"
               "    strcpy(buf.sysname, \"Linux\");\n    strcpy(buf.machine, \"aarch64\");\n"))

# clocks that only go forward, as on Linux: System.nanoTime() and jvmti's timer have to agree
TIME = "art/libartbase/base/time_utils.cc"
change(TIME, *((f"uint64_t {name}Time() {{\n#if defined(__linux__)", f"uint64_t {name}Time() {{\n#if 1  // macOS too") for name in ("Milli", "Micro", "Nano")))
change("art/openjdkjvmti/ti_timers.cc",
       ("#ifndef __APPLE__\n  // Use the same implementation", "#if 1  // macOS too\n  // Use the same implementation"),
       ("#ifndef __APPLE__\n#include <time.h>\n#else\n#include <sys/time.h>\n#endif", "#include <time.h>"))

# macOS has no /proc/self/fd to name a file in memory by: the classes jvmti adds from memory go through a file that is removed once read
change("art/openjdkjvmti/ti_search.cc",
       ('art::File file(art::memfd_create("JVMTI InMemory Added dex file", 0), /*check-usage*/true);',
        'const char* tmp = getenv("TMPDIR");\n  std::string made = std::string(tmp != nullptr ? tmp : "/tmp") + "/jvmti-dex.XXXXXX";\n'
        '  art::File file(mkstemp(made.data()), /*check-usage*/true);'),
       ('oss << "/proc/self/fd/" << file.Fd();', 'oss << made;'),
       ('  jvmtiError result = AddToDexClassLoader(jvmti_env, classloader, seg.c_str());\n  // We have either',
        '  jvmtiError result = AddToDexClassLoader(jvmti_env, classloader, seg.c_str());\n  unlink(made.c_str());\n  // We have either'))
# the text of the last error, which names what went wrong in Java's IOExceptions
change("art/openjdkjvm/OpenjdkJvm.cc",
       ("  return strlen(buf);\n#else\n  UNUSED(buf);",
        "  return strlen(buf);\n#elif defined(__APPLE__)\n  if (len == 0 || errno == 0 || strerror_r(errno, buf, len) != 0) {\n    return 0;\n  }\n"
        "  return strlen(buf);\n#else\n  UNUSED(buf);"))

# how much malloc holds, which starts collections when native memory grows
change("art/runtime/gc/heap.cc",
       ("#include <malloc.h>  // For mallinfo()\n#endif\n", "#include <malloc.h>  // For mallinfo()\n#else\n#include <malloc/malloc.h>\n#endif\n"),
       ("  malloc_bytes = 1000;\n", "  malloc_statistics_t statistics;\n  malloc_zone_statistics(nullptr, &statistics);\n  malloc_bytes = statistics.size_in_use;\n"))

change("art/openjdkjvmti/ti_allocator.cc",
       ("// Apple doesn't have malloc.h. Just give this function a non-functional definition.\n#define malloc_usable_size(P) 0\n",
        "#include <malloc/malloc.h>\n#define malloc_usable_size(P) malloc_size(P)\n"))

# low memory mode picks a copying collector for the background, which ART cannot change to from CMS, its collector here
change("art/runtime/parsed_options.cc",
       ("      background_collector_type_ = low_memory_mode_ ?\n",
        "      background_collector_type_ = low_memory_mode_ && gc::kCollectorTypeDefault != gc::kCollectorTypeCMS ?\n"))

# method tracing records each thread's own time too, as on Linux (ThreadCpuNanoTime works here)
change("art/runtime/runtime_globals.h",
       ("#if defined(__linux__)\nstatic constexpr TraceClockSource", "#if defined(__linux__) || defined(__APPLE__)\nstatic constexpr TraceClockSource"))

# --- libraries of Android's -----------------------------------------------------------------------------------------------------
# An app's own native libraries are ELF, made for Android: darwin/guest.cc hands them to engine/crates/bionic. ART's way for libraries
# that another kind of processor made (the "native bridge") is the one that fits: they are marked as such and asked differently.
LOADER, VM = "art/libnativeloader/native_loader.cpp", "art/runtime/jni/java_vm_ext.cc"
change(LOADER,
       ('#include "public_libraries.h"\n', '#include "public_libraries.h"\n#include "capdroid_guest.h"\n'),
       ("    void* handle = dlopen(path_arg, RTLD_NOW);\n    if (handle != nullptr) {\n      return handle;\n    }\n    if (NativeBridgeIsSupported",
        "    if (capdroid::guest::IsElf(path_arg)) {\n"
        "      // the libraries that it needs may be where the class loader looks\n"
        "      std::string search = library_path_j == nullptr ? \"\" : ScopedUtfChars(env, library_path_j).c_str();\n"
        "      void* guest = capdroid::guest::Open(path_arg, search.c_str(), error_msg);\n"
        "      if (guest != nullptr) {\n        *needs_native_bridge = true;\n        return guest;\n      }\n      continue;\n    }\n"
        "    void* handle = dlopen(path_arg, RTLD_NOW);\n    if (handle != nullptr) {\n      return handle;\n    }\n    if (NativeBridgeIsSupported"),
       ("  if (needs_native_bridge) {\n    success = (NativeBridgeUnloadLibrary(handle) == 0);\n    if (!success) {\n      *error_msg = strdup(NativeBridgeGetError());\n    }\n  } else {",
        "  if (needs_native_bridge) {\n    success = true;  // a library of Android's stays\n  } else {"))
change(VM,
       ('#include "java_vm_ext-inl.h"\n', '#include "java_vm_ext-inl.h"\n#include "capdroid_guest.h"\n'),
       # Whoever waits for the runtime from another thread is not to find one that is half there
       ("  if (runtime == nullptr || buf_len == 0) {\n    *vm_count = 0;", "  if (runtime == nullptr || buf_len == 0 || !runtime->IsFinishedStarting()) {\n    *vm_count = 0;"),
       ("    uint32_t len = 0;\n    return android::NativeBridgeGetTrampoline2(\n        handle_, symbol_name.c_str(), shorty, len, jni_call_type);",
        "    UNUSED(shorty, jni_call_type);  // a method is made ready when it is registered\n    return capdroid::guest::Symbol(handle_, symbol_name.c_str());"))
change("art/runtime/class_linker.cc",
       ('#include "class_linker.h"\n', '#include "class_linker.h"\n#include "capdroid_guest.h"\n'),
       ("                                                       /*out*/&new_native_method);\n  if (method->IsCriticalNative()) {",
        "                                                       /*out*/&new_native_method);\n"
        "  new_native_method = const_cast<void*>(\n"
        "      capdroid::guest::Method(new_native_method, method->GetShorty(), method->IsCriticalNative()));\n"
        "  if (method->IsCriticalNative()) {"))
change("art/runtime/fault_handler.cc",
       ('#include "fault_handler.h"\n', '#include "fault_handler.h"\n#include "capdroid_guest.h"\n'),
       ("static bool art_sigsegv_handler(int sig, siginfo_t* info, void* context) {\n",
        "static bool art_sigsegv_handler(int sig, siginfo_t* info, void* context) {\n"
        "  if (capdroid::guest::Fault(info, context)) {\n    return true;\n  }\n"),
       ("static bool art_sigbus_handler(int sig, siginfo_t* info, void* context) {\n",
        "static bool art_sigbus_handler(int sig, siginfo_t* info, void* context) {\n"
        "  if (capdroid::guest::Fault(info, context)) {\n    return true;\n  }\n"))
change("art/runtime/jni/jni_env_ext.cc",
       ('#include "jni_env_ext.h"\n', '#include "jni_env_ext.h"\n#include "capdroid_guest.h"\n'),
       ("  if (override != nullptr) {\n    return override;\n  }\n  return check_jni ? GetCheckJniNativeInterface() : GetJniNativeInterface();",
        "  if (override != nullptr) {\n    return capdroid::guest::Table(override);\n  }\n"
        "  return capdroid::guest::Table(check_jni ? GetCheckJniNativeInterface() : GetJniNativeInterface());"))

# a register that holds a reference holds the same 32 bits as the reference array, or a method handle loses it as an argument
change("art/runtime/method_handles.cc",
       ("if (src_value == reinterpret_cast<uintptr_t>(o.Ptr())) {", "if (src_value == reinterpret_cast32<uint32_t>(o.Ptr())) {"))

# The collector here (CMS) does not mark what is allocated while it works, so "not marked" does not mean "about to be cleared".
# get() on a new reference to a new object gave null between the two marks below (test 2043). It waits for the second instead.
change("art/runtime/gc/reference_processor.cc",
       ("    if (started_trace) {\n      finish_trace(start_millis);\n    }\n    return forwarded_ref;\n",
        """    if (forwarded_ref.IsNull() && !referent.IsNull()) {
      self->CheckEmptyCheckpointFromWeakRefAccess(Locks::reference_processor_lock_);
      condition_.WaitHoldingLocks(self);
      continue;
    }
    if (started_trace) {
      finish_trace(start_millis);
    }
    return forwarded_ref;
"""),
       ("    rp_state_ = RpState::kInitClearingDone;\n", "    rp_state_ = RpState::kInitClearingDone;\n    condition_.Broadcast(self);\n"))
# Java's numbers (OsConstants) are Linux's. Every one that passes between Java and macOS goes through engine/crates/linux (numbers.rs).
NATIVE = "libcore/luni/src/main/native/"
change(LINUX,
       ('static jobject Linux_accept(JNIEnv* env', """// The calls below take Java's numbers. An error's message still names the call as Linux does.
#undef socket
#define socket(domain, type, protocol) capdroid_java_socket(domain, type, protocol)
#undef socketpair
#define socketpair(domain, type, protocol, fds) capdroid_java_socketpair(domain, type, protocol, fds)
#define setsockopt(fd, level, name, value, length) capdroid_java_setsockopt(fd, level, name, value, length)
#define getsockopt(fd, level, name, value, length) capdroid_java_getsockopt(fd, level, name, value, length)
#define bind(fd, to, length) capdroid_java_bind(fd, to, length)
#define accept(fd, from, length) accept4(fd, from, length, 0)  // macOS's hands on "do not block"
#define connect(fd, to, length) capdroid_java_connect(fd, to, length)
#define sendto(fd, from, n, flags, to, length) capdroid_java_sendto(fd, from, n, flags, to, length)
#define recvfrom(fd, to, n, flags, from, length) capdroid_java_recvfrom(fd, to, n, flags, from, length)
#define sendmsg(fd, message, flags) sendmsg(fd, message, capdroid_message_flags_from_linux(flags))
#define recvmsg(fd, message, flags) recvmsg(fd, message, capdroid_message_flags_from_linux(flags))
#define poll(fds, n, milliseconds) capdroid_java_poll(fds, n, milliseconds)
#define fcntl(fd, command, ...) capdroid_java_fcntl(fd, command, (0, ##__VA_ARGS__))
#define mmap(at, length, protection, flags, fd, offset) capdroid_java_mmap(at, length, protection, flags, fd, offset)
#define msync(at, length, flags) capdroid_java_msync(at, length, flags)
#define madvise(at, length, advice) capdroid_java_madvise(at, length, advice)
#define kill(pid, signal) kill(pid, capdroid_signal_from_linux(signal))
#define getrlimit(resource, limits) getrlimit(capdroid_resource_from_linux(resource), limits)

static jobject Linux_accept(JNIEnv* env"""),
       ("    hints.ai_family = env->GetIntField(javaHints, familyFid);", "    hints.ai_family = capdroid_family_from_linux(env->GetIntField(javaHints, familyFid));"),
       ("ioctl(fd, cmd, &req)", "capdroid_java_ioctl(fd, cmd, &req)"),
       ("ioctl(fd, cmd, &arg)", "capdroid_java_ioctl(fd, cmd, &arg)"),
       ("ioctl(fd, cmd, 0)", "capdroid_java_ioctl(fd, cmd, 0)"),
       ("     return req.ifr_flags;", "     return capdroid_interface_flags_to_linux(req.ifr_flags);"),
       ("        jint flags = ifa->ifa_flags;", "        jint flags = capdroid_interface_flags_to_linux(ifa->ifa_flags);"),
       ("strerror_r(errnum, buffer, sizeof(buffer));\n    if (ret", "strerror_r(capdroid_errno_from_linux(errnum), buffer, sizeof(buffer));\n    if (ret"),
       ("strsignal(signal))", "strsignal(capdroid_signal_from_linux(signal)))"),
       ("    long result = sysconf(name);", "    long result = capdroid_java_sysconf(name);"),
       ("valueLength, flags);", "valueLength, capdroid_xattr_flags_from_linux(flags));"),
       ("waitpid(pid, &status, options)", "waitpid(pid, &status, capdroid_wait_options_from_linux(options))"),
       ("env->SetIntField(javaStatus, int32RefValueFid, status);", "env->SetIntField(javaStatus, int32RefValueFid, capdroid_wait_status_to_linux(status));"),
       ("""    size_t pathLength = sa_len - offsetof(struct sockaddr_un, sun_path);
""", """    char name[sizeof(sockaddr_storage)];
    size_t pathLength = capdroid_unix_name(un_addr->sun_path, sa_len - offsetof(struct sockaddr_un, sun_path), name, sizeof(name));
"""),
       ("reinterpret_cast<const jbyte*>(&un_addr->sun_path));", "reinterpret_cast<const jbyte*>(name));"))
change(LINUX,
       ("static_cast<jint>(sb.st_uid), static_cast<jint>(sb.st_gid),", "static_cast<jint>(capdroid_owner(sb.st_uid)), static_cast<jint>(capdroid_group(sb.st_gid, sb.st_uid)),"),
       ("TEMP_FAILURE_RETRY(chown(path.c_str(), uid, gid))", "access(path.c_str(), F_OK) ? -1 : capdroid_chown_checked(uid, gid)"),
       ("TEMP_FAILURE_RETRY(fchown(fd, uid, gid))", "fcntl(fd, F_GETFD) == -1 ? -1 : capdroid_chown_checked(uid, gid)"),
       ("TEMP_FAILURE_RETRY(lchown(path.c_str(), uid, gid))", "faccessat(AT_FDCWD, path.c_str(), F_OK, AT_SYMLINK_NOFOLLOW) ? -1 : capdroid_chown_checked(uid, gid)"))
every(LINUX, "return -errno;", "return -capdroid_errno_to_linux(errno);")
change(NATIVE + "NetworkUtilities.cpp",
       ("    ss.ss_family = env->GetIntField(holder.get(), familyFid);", "    ss.ss_family = capdroid_family_from_linux(env->GetIntField(holder.get(), familyFid));"),
       ("        cm->cmsg_level = env->GetIntField(cmsg.get(), cmsgLevelFid);", "        cm->cmsg_level = env->GetIntField(cmsg.get(), cmsgLevelFid);\n        if (cm->cmsg_level == 1) cm->cmsg_level = SOL_SOCKET;  // Linux's number"),
       ("cmsgInitMid, cm->cmsg_level, cm->cmsg_type", "cmsgInitMid, cm->cmsg_level == SOL_SOCKET ? 1 : cm->cmsg_level, cm->cmsg_type"),
       ("        mhdr.msg_flags = env->GetIntField(structMsghdr, msgFlagsFid);", "        mhdr.msg_flags = capdroid_message_flags_from_linux(env->GetIntField(structMsghdr, msgFlagsFid));"),
       ("env->SetIntField(structMsghdr, msgFlagsFid, mhdr.msg_flags);", "env->SetIntField(structMsghdr, msgFlagsFid, capdroid_message_flags_to_linux(mhdr.msg_flags));"))
change(NATIVE + "android_system_OsConstantsHolder.cpp", ("env->SetStaticIntField(c, field, value);", "env->SetStaticIntField(c, field, capdroid_linux_constant(fieldName, value));"))
change("libnativehelper/JNIHelp.c",
       ("__attribute__((cold)) int jniThrowErrnoException(JNIEnv* env,", "int capdroid_errno_to_linux(int error);  // engine/crates/linux: Java's numbers are Linux's\n\n__attribute__((cold)) int jniThrowErrnoException(JNIEnv* env,"),
       ('"(Ljava/lang/String;I)V", functionName, errno_value);\n}', '"(Ljava/lang/String;I)V", functionName, capdroid_errno_to_linux(errno_value));\n}'))
OJ = "libcore/ojluni/src/main/native/"
for name in ["UnixNativeDispatcher.c", "LinuxNativeDispatcher.c", "LinuxWatchService.c", "UnixCopyFile.c"]:
    every(OJ + name, '"(I)V", errnum);', '"(I)V", capdroid_errno_to_linux(errnum));')
change(OJ + "UNIXProcess_md.c", ("        return 0x80 + WTERMSIG(status);", "        return 0x80 + capdroid_signal_to_linux(WTERMSIG(status));"))
change(OJ + "UnixNativeDispatcher.c", ("    getErrorString((int)errno, tmpbuf, sizeof(tmpbuf));", "    getErrorString(capdroid_errno_from_linux(error), tmpbuf, sizeof(tmpbuf));"))
change(OJ + "Net.c",
       ("    arg = (void *)&result;\n    arglen = sizeof(result);\n", """    if (capdroid_socket_option(&level, &opt) != 0) {
        JNU_ThrowByNameWithLastError(env, JNU_JAVANETPKG "SocketException", "sun.nio.ch.Net.getIntOption");
        return -1;
    }
    arg = (void *)&result;
    arglen = sizeof(result);
"""),
       ("    parg = (void*)&arg;\n    arglen = sizeof(arg);\n", """    if (capdroid_socket_option(&level, &opt) != 0) {
        JNU_ThrowByNameWithLastError(env, JNU_JAVANETPKG "SocketException", "sun.nio.ch.Net.setIntOption");
        return;
    }
    parg = (void*)&arg;
    arglen = sizeof(arg);
"""))
change("libnativehelper/include/nativehelper/JNIHelp.h",   # the same function, as C++ has it
       ('[[gnu::cold, maybe_unused]] static int jniThrowErrnoException(JNIEnv* env,', 'extern "C" int capdroid_errno_to_linux(int error);  // engine/crates/linux\n\n[[gnu::cold, maybe_unused]] static int jniThrowErrnoException(JNIEnv* env,'),
       ('"(Ljava/lang/String;I)V", _detailMessage, errnum);', '"(Ljava/lang/String;I)V", _detailMessage, capdroid_errno_to_linux(errnum));'))
change(OJ + "net_util.c",   # here IPv4 and IPv6 are AF_INET and AF_INET6 of macOS, and InetAddress holds Linux's
       ("    (*env)->SetIntField(env, holder, iac_familyID, family);", "    (*env)->SetIntField(env, holder, iac_familyID, family == AF_INET6 ? 10 : family);"),
       ("    return (*env)->GetIntField(env, holder, iac_familyID);", "    return capdroid_family_from_linux((*env)->GetIntField(env, holder, iac_familyID));"))
# A write to a connection that the other end has closed, a debugger's for one, must only fail. Blocking the signal is enough on Linux;
# macOS hands it to any thread that does not block it, and the app ends.
change("art/runtime/runtime_common.cc", ("  rc += sigaction(SIGPIPE, &action, oldact);\n", "  signal(SIGPIPE, SIG_IGN);\n"))
# --- what apps share ------------------------------------------------------------------------------------------------------------
# A method in the boot image has the offset of its code in the dex file, which the runtime makes an address, and a counter that it sets.
# On a phone the zygote does so once, for all apps. Here each app has a process that starts anew, and would get 14 MB of its own by it.
# So the dex files have a place of their own, always the same distance after the machine code. After making the image, CAPDROID_FINISH_IMAGE
# has the runtime write the methods back as it uses them, and an image with that mark is taken as it is. finish_image() of app/build.py does.
change("art/runtime/vdex_file.cc",
       ("                                         const std::string& vdex_filename,\n                                         bool low_4gb,\n                                         std::string* error_msg) {\n  // Start as PROT_WRITE",
        "                                         const std::string& vdex_filename,\n                                         bool low_4gb,\n                                         std::string* error_msg,\n                                         uint8_t* place) {\n  // Start as PROT_WRITE"),
       ("  MemMap mmap = MemMap::MapFile(vdex_length,\n                                PROT_READ | PROT_WRITE,\n                                MAP_PRIVATE,\n                                file_fd,\n                                start,\n                                low_4gb,\n                                vdex_filename.c_str(),\n                                error_msg);\n",
        "  MemMap mmap;\n  if (place != nullptr) {\n    std::string taken;\n    mmap = MemMap::MapFileAtAddress(place, vdex_length, PROT_READ | PROT_WRITE, MAP_PRIVATE, file_fd, start, /*low_4gb=*/false,\n                                    vdex_filename.c_str(), /*reuse=*/false, /*reservation=*/nullptr, &taken);\n  }\n"
        "  if (!mmap.IsValid()) {\n    mmap = MemMap::MapFile(vdex_length, PROT_READ | PROT_WRITE, MAP_PRIVATE, file_fd, start, low_4gb, vdex_filename.c_str(), error_msg);\n  }\n"),
       ("                                         bool low_4gb,\n                                         std::string* error_msg) {\n  ScopedTrace trace", "                                         bool low_4gb,\n                                         std::string* error_msg,\n                                         uint8_t* place) {\n  ScopedTrace trace"),
       ("              vdex_filename,\n              low_4gb,\n              error_msg);", "              vdex_filename,\n              low_4gb,\n              error_msg,\n              place);"))
change("art/runtime/vdex_file.h",
       ("  EXPORT static std::unique_ptr<VdexFile> Open(const std::string& vdex_filename,\n                                               bool low_4gb,\n                                               std::string* error_msg);",
        "  // `place`: where it goes, if nothing is there.\n  EXPORT static std::unique_ptr<VdexFile> Open(const std::string& vdex_filename,\n                                               bool low_4gb,\n                                               std::string* error_msg,\n                                               uint8_t* place = nullptr);"),
       ("                                               const std::string& vdex_filename,\n                                               bool low_4gb,\n                                               std::string* error_msg);",
        "                                               const std::string& vdex_filename,\n                                               bool low_4gb,\n                                               std::string* error_msg,\n                                               uint8_t* place = nullptr);"))
change("art/runtime/oat/oat_file.h", ("  VdexFile* GetVdexFile() const {", "  // Where its dex files go, if they can\n  uint8_t* VdexPlace() const { return AlignDown(const_cast<uint8_t*>(Begin()), 16 * KB) + 8 * GB; }\n\n  VdexFile* GetVdexFile() const {"))
change("art/runtime/oat/oat_file.cc", ("vdex_ = VdexFile::Open(vdex_filename, low_4gb, error_msg);", "vdex_ = VdexFile::Open(vdex_filename, low_4gb, error_msg, VdexPlace());"))
change("art/runtime/oat/image.h",
       ("  uint32_t GetBlockCount() const {", "  // Whether the methods are as the runtime uses them. Only compressed images have blocks, and this is none.\n  static constexpr uint32_t kFinished = 0xf1415ed;\n"
        "  bool IsFinished() const { return blocks_count_ == 0u && blocks_offset_ == kFinished; }\n  static constexpr size_t FinishedOffset() { return OFFSETOF_MEMBER(ImageHeader, blocks_offset_); }\n\n  uint32_t GetBlockCount() const {"))
change("art/runtime/class_linker.h",
       ("    return entry_point == interpreter::GetNterpEntryPoint() ||\n", "    return entry_point == interpreter::GetNterpEntryPoint() ||\n        (entry_point != nullptr && IsNterpTrampoline(entry_point)) ||  // methods of the boot image keep it\n"))
change("art/runtime/art_method.cc",
       ("      !class_linker->IsQuickToInterpreterBridge(existing_entry_point) &&\n      !OatQuickMethodHeader::IsStub(", "      !class_linker->IsQuickToInterpreterBridge(existing_entry_point) &&\n      !class_linker->IsNterpTrampoline(existing_entry_point) &&\n      !OatQuickMethodHeader::IsStub("))
change("art/runtime/class_linker.cc",
       ('#include "class_linker.h"\n#include "capdroid_guest.h"\n', '#include "class_linker.h"\n#include "capdroid_guest.h"\n\n#include <fcntl.h>\n'),
       ("  // Set entry point to interpreter if in InterpretOnly mode.\n  if (!runtime->IsAotCompiler() &&", """  // Whether the methods have been made ready when the image was made
  bool finished = !app_image && header.IsFinished();
  const bool in_place = !app_image && oat_file->GetVdexFile()->Begin() == oat_file->VdexPlace();
  if (finished && (runtime->IsAotCompiler() || !in_place)) {
    finished = false;
    const ptrdiff_t moved = oat_file->GetVdexFile()->Begin() - oat_file->VdexPlace();
    header.VisitPackedArtMethods([&](ArtMethod& method) REQUIRES_SHARED(Locks::mutator_lock_) {
      if (method.HasCodeItem()) {
        const uint8_t* code = reinterpret_cast<const uint8_t*>(method.GetDataPtrSize(image_pointer_size_)) + moved;
        method.SetDataPtrSize(reinterpret_cast<const void*>(code - method.GetDexFile()->DataBegin()), image_pointer_size_);
      }
    }, space->Begin(), image_pointer_size_);
  }

  // Set entry point to interpreter if in InterpretOnly mode.
  if (!runtime->IsAotCompiler() &&"""),
       ("    if (!runtime->IsZygote() ||\n        runtime->GetJITOptions()", "    if (finished) {\n      // It is done.\n    } else if (!runtime->IsZygote() ||\n        runtime->GetJITOptions()"),
       ("    uint16_t hotness_threshold = jit::Jit::GetInitialHotnessThreshold();\n    header.VisitPackedArtMethods([&]", "    uint16_t hotness_threshold = jit::Jit::GetInitialHotnessThreshold();\n    constexpr uint16_t kFinishedThreshold = 0xffff;\n    if (!finished || !can_use_nterp || hotness_threshold != kFinishedThreshold) header.VisitPackedArtMethods([&]"),
       ("        method.SetCodeItem(code_item);\n        // The hotness", "        if (!finished) {\n          method.SetCodeItem(code_item);\n        }\n        // The hotness"),
       ("        if (can_use_nterp) {\n          // Set image methods'", "        if (can_use_nterp && !app_image) {\n          // The trampoline does, and each write here is a page that no other app shares.\n        } else if (can_use_nterp) {\n          // Set image methods'"),
       ("    }, space->Begin(), image_pointer_size_);\n  }\n\n  if (runtime->IsVerificationSoftFail()) {", """    }, space->Begin(), image_pointer_size_);

    if (!app_image && !finished && getenv("CAPDROID_FINISH_IMAGE") != nullptr) {
      CHECK(in_place && can_use_nterp && hotness_threshold == kFinishedThreshold && !runtime->IsJavaDebuggable() && !header.HasCompressedBlock())
          << "cannot finish " << space->GetImageFilename();
      const ImageSection& methods = header.GetMethodsSection();
      const uint32_t mark = ImageHeader::kFinished;
      int fd = open(space->GetImageFilename().c_str(), O_WRONLY | O_CLOEXEC);
      CHECK(fd >= 0 &&
            pwrite(fd, space->Begin() + methods.Offset(), methods.Size(), methods.Offset()) == static_cast<ssize_t>(methods.Size()) &&
            pwrite(fd, &mark, sizeof(mark), ImageHeader::FinishedOffset()) == sizeof(mark) && close(fd) == 0)
          << "cannot write " << space->GetImageFilename() << ": " << strerror(errno);
    }
  }

  if (runtime->IsVerificationSoftFail()) {"""))
# The platform SDK and this module both declare framework-ondeviceintelligence. The engine compiles the platform copy.
change("packages/modules/NeuralNetworks/framework/Android.bp",
       ('    name: "framework-ondeviceintelligence",', '    name: "framework-ondeviceintelligence-disabled",'))

if wrong:
    sys.exit("\n".join(wrong))
for name, text in made.items():
    if (ROOT / name).read_text() != text:
        (ROOT / name).write_text(text)
print(f"{len(made)} files patched")
