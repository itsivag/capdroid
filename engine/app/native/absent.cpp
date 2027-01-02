// Methods of Android's own classes for parts that a phone may lack, and this one does: they do nothing and answer 0, "no" or null.
#include <jni.h>

namespace {

struct Method {
    const char* type;
    const char* name;
    const char* signature;
};

const Method kAbsent[] = {
#include "absent.inc"
};

// Whatever a method returns: a number, an object or a fraction, each has its register.
__attribute__((naked)) void nothing() {
    __asm__("mov x0, xzr\n fmov d0, xzr\n ret");
}

}  // namespace

namespace capdroid {

void registerAbsent(JNIEnv* env) {
    const char* last = nullptr;
    jclass type = nullptr;
    for (const Method& m : kAbsent) {
        if (last == nullptr || __builtin_strcmp(last, m.type) != 0) {
            last = m.type;
            type = env->FindClass(m.type);
        }
        const JNINativeMethod method = {m.name, m.signature, reinterpret_cast<void*>(nothing)};
        if (type != nullptr) {
            env->RegisterNatives(type, &method, 1);
        }
        if (env->ExceptionCheck()) {
            env->ExceptionDescribe();
            env->ExceptionClear();
        }
    }
}

}  // namespace capdroid
