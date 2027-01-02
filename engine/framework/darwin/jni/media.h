// What the three media files of libandroid_runtime.so share.
#pragma once
#include <jni.h>
#include <android-base/logging.h>
#include <pthread.h>

namespace capmedia {

inline JavaVM* vm;

/** The JNI environment of this thread, which may be one of the system's: such a one leaves Java again when it ends. */
inline JNIEnv* environment() {
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        JavaVMAttachArgs args = {JNI_VERSION_1_6, "capdroid media", nullptr};
        vm->AttachCurrentThreadAsDaemon(&env, &args);
        static thread_local struct Leaves {
            ~Leaves() { vm->DetachCurrentThread(); }
        } leaves;
        (void)leaves;
    }
    return env;
}

inline void report(JNIEnv* env) {
    if (env->ExceptionCheck()) {
        env->ExceptionDescribe();
        env->ExceptionClear();
    }
}

inline void toss(JNIEnv* env, const char* type, const char* what) {
    jclass c = env->FindClass(type);
    if (c != nullptr) env->ThrowNew(c, what);
}

/** A class that is not there, or a method of another version, is told and left out: the method then throws UnsatisfiedLinkError. */
template <size_t N>
void add(JNIEnv* env, const char* type, const JNINativeMethod (&methods)[N]) {
    jclass c = env->FindClass(type);
    if (c == nullptr) {
        report(env);
        return;
    }
    for (const JNINativeMethod& m : methods) {
        if (env->RegisterNatives(c, &m, 1) != 0) report(env);
    }
    env->DeleteLocalRef(c);
}

void registerDecoders(JNIEnv*);
void registerImages(JNIEnv*);
void registerSound(JNIEnv*);

}  // namespace capmedia

// A native method written where it is registered
#define NATIVE(name, signature, ...) {name, signature, reinterpret_cast<void*>(+[] __VA_ARGS__)}
