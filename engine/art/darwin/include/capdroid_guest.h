// Libraries of Android's (ELF) in this program of macOS's: what engine/crates/bionic does for the runtime.
#pragma once

#include <jni.h>
#include <signal.h>

namespace capdroid {
namespace guest {

// Whether the file is a library of Android's: ELF, or inside an APK, where nothing else can be loaded from.
bool IsElf(const char* path);
// Null with `*error` to be freed if it cannot be loaded. The first one brings in what does the loading.
void* Open(const char* path, const char* search_path, char** error);
void* Symbol(void* library, const char* name);
// Before the runtime looks at a fault: true if it was the guest's memory that only had to change over.
bool Fault(siginfo_t* info, void* context);
// What to call for a native method at `function`, which may be a guest's.
const void* Method(const void* function, const char* shorty, bool critical);
// The JNIEnv functions to use instead of `table`.
const JNINativeInterface* Table(const JNINativeInterface* table);

}  // namespace guest
}  // namespace capdroid
