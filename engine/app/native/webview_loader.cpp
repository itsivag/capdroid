// libwebviewchromium_loader.so: Android's WebView asks this to reserve address space and to load libwebviewchromium.so.
// The library is Android's own ELF, so it goes through the guest loader, as an app's libraries do.
#include <dlfcn.h>
#include <jni.h>
#include <stdlib.h>
#include <sys/mman.h>

#include <string>

// The runtime's loader for Android's libraries. Its first use tells the loader where the system's libraries are and how the runtime
// calls native code. Loading libwebviewchromium.so through libbionic alone skips that, and the library then cannot see libbinder_ndk.

namespace {
void* reserved;
size_t reserved_size;
jint load_ok, load_failed, jni_failed;

struct Guest {
  void* (*open)(const char*, const char*, char**);
  void* (*symbol)(void*, const char*);
};

const Guest* guest() {
  static Guest found{};
  static bool tried;
  if (!tried) {
    tried = true;
    Dl_info self{};
    dladdr(reinterpret_cast<void*>(&guest), &self);
    std::string folder(self.dli_fname ? self.dli_fname : "");
    folder.resize(folder.rfind('/'));
    void* handle = dlopen((folder + "/libart.so").c_str(), RTLD_NOW);
    if (handle) {
      found.open = reinterpret_cast<void* (*)(const char*, const char*, char**)>(dlsym(handle, "_ZN8capdroid5guest4OpenEPKcS2_PPc"));
      found.symbol = reinterpret_cast<void* (*)(void*, const char*)>(dlsym(handle, "_ZN8capdroid5guest6SymbolEPvPKc"));
    }
  }
  return found.open && found.symbol ? &found : nullptr;
}

std::string library_path(JNIEnv* env, jstring lib, jobject loader) {
  const char* name = env->GetStringUTFChars(lib, nullptr);
  std::string given = name ? name : "";
  env->ReleaseStringUTFChars(lib, name);
  if (given.find('/') != std::string::npos) {
    return given;
  }
  std::string bare = given;
  if (bare.rfind("lib", 0) == 0) {
    bare = bare.substr(3);
  }
  if (bare.size() > 3 && bare.compare(bare.size() - 3, 3, ".so") == 0) {
    bare.resize(bare.size() - 3);
  }
  jclass type = env->GetObjectClass(loader);
  jmethodID find = env->GetMethodID(type, "findLibrary", "(Ljava/lang/String;)Ljava/lang/String;");
  if (!find) {
    env->ExceptionClear();
    return given;
  }
  jstring asked = env->NewStringUTF(bare.c_str());
  jstring path = static_cast<jstring>(env->CallObjectMethod(loader, find, asked));
  if (env->ExceptionCheck()) {
    env->ExceptionClear();
    return given;
  }
  if (!path) {
    return given;
  }
  const char* utf = env->GetStringUTFChars(path, nullptr);
  std::string found = utf ? utf : given;
  env->ReleaseStringUTFChars(path, utf);
  return found;
}

bool load(JNIEnv* env, jstring lib, jobject loader) {
  const Guest* of = guest();
  if (!of) {
    return false;
  }
  std::string path = library_path(env, lib, loader);
  std::string folder = path;
  auto slash = folder.rfind('/');
  if (slash != std::string::npos) {
    folder.resize(slash);
  }
  char* error = nullptr;
  void* library = of->open(path.c_str(), folder.c_str(), &error);
  if (!library) {
    free(error);
    return false;
  }
  // JNI_OnLoad is the runtime's: WebView's own code calls System.loadLibrary, and that call carries the WebView class loader.
  // FindClass inside JNI_OnLoad needs that loader. This native method belongs to the framework, whose loader cannot see WebView's classes.
  return true;
}

jboolean Reserve(JNIEnv*, jclass, jlong size) {
  if (reserved) {
    return JNI_TRUE;
  }
  void* at = mmap(nullptr, static_cast<size_t>(size), PROT_NONE, MAP_PRIVATE | MAP_ANON, -1, 0);
  if (at == MAP_FAILED) {
    return JNI_FALSE;
  }
  reserved = at;
  reserved_size = static_cast<size_t>(size);
  return JNI_TRUE;
}

jboolean CreateRelro(JNIEnv* env, jclass, jstring lib, jstring, jobject loader) {
  return load(env, lib, loader) ? JNI_TRUE : JNI_FALSE;
}

jint LoadWithRelro(JNIEnv* env, jclass, jstring lib, jstring, jobject loader) {
  // Relro sharing is an optimisation. The library itself has to be in the process either way.
  return load(env, lib, loader) ? load_ok : load_failed;
}
}  // namespace

extern "C" JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void*) {
  JNIEnv* env = nullptr;
  if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
    return JNI_ERR;
  }
  jclass factory = env->FindClass("android/webkit/WebViewFactory");
  if (!factory) {
    return JNI_ERR;
  }
  load_ok = env->GetStaticIntField(factory, env->GetStaticFieldID(factory, "LIBLOAD_SUCCESS", "I"));
  load_failed = env->GetStaticIntField(factory, env->GetStaticFieldID(factory, "LIBLOAD_FAILED_TO_LOAD_LIBRARY", "I"));
  jni_failed = env->GetStaticIntField(factory, env->GetStaticFieldID(factory, "LIBLOAD_FAILED_JNI_CALL", "I"));
  (void)jni_failed;
  jclass loader = env->FindClass("android/webkit/WebViewLibraryLoader");
  if (!loader || env->ExceptionCheck()) {
    return JNI_ERR;
  }
  const JNINativeMethod methods[] = {
      {"nativeReserveAddressSpace", "(J)Z", reinterpret_cast<void*>(Reserve)},
      {"nativeCreateRelroFile", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/ClassLoader;)Z", reinterpret_cast<void*>(CreateRelro)},
      {"nativeLoadWithRelroFile", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/ClassLoader;)I", reinterpret_cast<void*>(LoadWithRelro)},
  };
  if (env->RegisterNatives(loader, methods, 3) != 0) {
    return JNI_ERR;
  }
  return JNI_VERSION_1_6;
}
