// Libraries of Android's (ELF) in this program: see capdroid_guest.h. The library that does it (libbionic.so, from engine/crates/bionic)
// is only brought in when an app has such a library.
#include "capdroid_guest.h"

#include <dlfcn.h>
#include <fcntl.h>
#include <signal.h>
#include <string.h>
#include <sys/ucontext.h>
#include <unistd.h>

#include <atomic>
#include <mutex>
#include <string>

#include "jni/jni_env_ext.h"
#include "jni/jni_internal.h"
#include "scoped_thread_state_change-inl.h"
#include "art_method-inl.h"
#include "thread.h"

namespace capdroid {
namespace guest {
namespace {

struct Bionic {
  void (*setup)(const char*, void*, const char* (*)(uintptr_t));
  void* (*open)(const char*, const char*);
  const char* (*error)();
  void* (*symbol)(void*, const char*);
  bool (*fault)(uintptr_t, uintptr_t);
  const void* (*method)(const void*, const char*, bool);
  const JNINativeInterface* (*table)(const JNINativeInterface*, size_t);
};

std::atomic<const Bionic*> loaded{nullptr};
std::string failure;

const char* Shorty(uintptr_t method) {
  art::ScopedObjectAccess soa(art::Thread::Current());
  return art::jni::DecodeArtMethod(reinterpret_cast<jmethodID>(method))->GetShorty();
}

const Bionic* Load() {
  static std::once_flag once;
  std::call_once(once, [] {
    Dl_info self;
    dladdr(reinterpret_cast<void*>(&Load), &self);
    std::string folder(self.dli_fname);
    folder.resize(folder.rfind('/'));
    void* handle = dlopen((folder + "/libbionic.so").c_str(), RTLD_NOW);
    if (handle == nullptr) {
      failure = dlerror();
      return;
    }
    static Bionic b;
    auto find = [&](auto& to, const char* name) { to = reinterpret_cast<std::remove_reference_t<decltype(to)>>(dlsym(handle, name)); };
    find(b.setup, "capdroid_guest_setup");
    find(b.open, "capdroid_guest_open");
    find(b.error, "capdroid_guest_error");
    find(b.symbol, "capdroid_guest_symbol");
    find(b.fault, "capdroid_native_fault");
    find(b.method, "capdroid_guest_method");
    find(b.table, "capdroid_guest_table");
    // the runtime's own sigaction, which keeps its fault handler in front of the guest's
    b.setup(folder.c_str(), reinterpret_cast<void*>(&sigaction), Shorty);
    loaded.store(&b, std::memory_order_release);
    art::JNIEnvExt::ResetFunctionTable();
  });
  return loaded.load(std::memory_order_acquire);
}

}  // namespace

bool IsElf(const char* path) {
  if (path == nullptr) {
    return false;
  }
  if (strstr(path, "!/") != nullptr) {
    return true;
  }
  int fd = open(path, O_RDONLY | O_CLOEXEC);
  if (fd < 0) {
    return false;
  }
  char magic[4] = {};
  bool elf = read(fd, magic, 4) == 4 && memcmp(magic, "\x7f" "ELF", 4) == 0;
  close(fd);
  return elf;
}

void* Open(const char* path, const char* search_path, char** error) {
  const Bionic* b = Load();
  void* library = b == nullptr ? nullptr : b->open(path, search_path);
  if (library == nullptr) {
    *error = strdup(b == nullptr ? failure.c_str() : b->error());
  }
  return library;
}

void* Symbol(void* library, const char* name) {
  return loaded.load(std::memory_order_acquire)->symbol(library, name);
}

bool Fault(siginfo_t* info, void* context) {
  const Bionic* b = loaded.load(std::memory_order_acquire);
  if (b == nullptr) {
    return false;
  }
  auto* uc = static_cast<ucontext_t*>(context);
  return b->fault(reinterpret_cast<uintptr_t>(info->si_addr), uc->uc_mcontext->__ss.__pc);
}

const void* Method(const void* function, const char* shorty, bool critical) {
  const Bionic* b = loaded.load(std::memory_order_acquire);
  return b == nullptr ? function : b->method(function, shorty, critical);
}

const JNINativeInterface* Table(const JNINativeInterface* table) {
  const Bionic* b = loaded.load(std::memory_order_acquire);
  return b == nullptr ? table : b->table(table, sizeof(JNINativeInterface) / sizeof(void*));
}

}  // namespace guest
}  // namespace capdroid
