// Natives of things that are not there, where the honest answer is a value rather than an exception.
#include <nativehelper/JNIHelp.h>

#include "core_jni_helpers.h"

namespace android {

// There is no SELinux: it is neither enabled nor enforcing, and nothing has a security context.
int register_android_os_SELinux(JNIEnv* env) {
    const JNINativeMethod methods[] = {
            {"isSELinuxEnabled", "()Z", (void*)+[](JNIEnv*, jclass) -> jboolean { return JNI_FALSE; }},
            {"isSELinuxEnforced", "()Z", (void*)+[](JNIEnv*, jclass) -> jboolean { return JNI_FALSE; }},
            {"getContext", "()Ljava/lang/String;", (void*)+[](JNIEnv*, jclass) -> jstring { return nullptr; }},
            {"getPidContext", "(I)Ljava/lang/String;", (void*)+[](JNIEnv*, jclass, jint) -> jstring { return nullptr; }},
            {"getFileContext", "(Ljava/lang/String;)Ljava/lang/String;",
             (void*)+[](JNIEnv*, jclass, jstring) -> jstring { return nullptr; }},
    };
    return RegisterMethodsOrDie(env, "android/os/SELinux", methods, NELEM(methods));
}

// There is no statsd: an app's atoms go nowhere, as with a full buffer.
int register_android_util_StatsLog(JNIEnv* env) {
    const JNINativeMethod methods[] = {{"writeImpl", "([BII)V", (void*)+[](JNIEnv*, jclass, jbyteArray, jint, jint) {}}};
    return RegisterMethodsOrDie(env, "android/util/StatsLog", methods, NELEM(methods));
}

// The warning is about libraries not built for 16 KB pages; none is checked.
int register_android_app_Activity(JNIEnv* env) {
    const JNINativeMethod methods[] = {
            {"getDlWarning", "()Ljava/lang/String;", (void*)+[](JNIEnv*, jobject) -> jstring { return nullptr; }}};
    return RegisterMethodsOrDie(env, "android/app/Activity", methods, NELEM(methods));
}

// No zygote, so no heap profiling to set up and nothing of its allocator to purge.
int register_android_app_ActivityThread(JNIEnv* env) {
    const JNINativeMethod methods[] = {
            {"nPurgePendingResources", "()V", (void*)+[](JNIEnv*, jclass) {}},
            {"nInitZygoteChildHeapProfiling", "()V", (void*)+[](JNIEnv*, jclass) {}},
    };
    return RegisterMethodsOrDie(env, "android/app/ActivityThread", methods, NELEM(methods));
}

// Tags on sockets are for counting traffic by app, which nothing does here: the call succeeds.
int register_android_net_TrafficStats(JNIEnv* env) {
    const JNINativeMethod methods[] = {
            {"native_tagSocketFd", "(Ljava/io/FileDescriptor;II)I", (void*)+[](JNIEnv*, jclass, jobject, jint, jint) -> jint { return 0; }},
            {"native_untagSocketFd", "(Ljava/io/FileDescriptor;)I", (void*)+[](JNIEnv*, jclass, jobject) -> jint { return 0; }},
    };
    return RegisterMethodsOrDie(env, "android/net/TrafficStats", methods, NELEM(methods));
}

}  // namespace android
