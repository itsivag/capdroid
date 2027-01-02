// android.os.Trace: there is no atrace or Perfetto here, so no tag is ever enabled and every event is dropped.
#include <nativehelper/JNIHelp.h>

static jboolean isTagEnabled(jlong) { return JNI_FALSE; }  // @CriticalNative
static void traceEnd(jlong) {}                             // @CriticalNative

namespace android {

int register_android_os_Trace(JNIEnv* env) {
    const JNINativeMethod methods[] = {
            {"nativeIsTagEnabled", "(J)Z", (void*)isTagEnabled},
            {"nativeSetAppTracingAllowed", "(Z)V", (void*)+[](JNIEnv*, jclass, jboolean) {}},
            {"nativeSetTracingEnabled", "(Z)V", (void*)+[](JNIEnv*, jclass, jboolean) {}},
            {"nativeTraceCounter", "(JLjava/lang/String;J)V", (void*)+[](JNIEnv*, jclass, jlong, jstring, jlong) {}},
            {"nativeTraceBegin", "(JLjava/lang/String;)V", (void*)+[](JNIEnv*, jclass, jlong, jstring) {}},
            {"nativeTraceEnd", "(J)V", (void*)traceEnd},
            {"nativeAsyncTraceBegin", "(JLjava/lang/String;I)V", (void*)+[](JNIEnv*, jclass, jlong, jstring, jint) {}},
            {"nativeAsyncTraceEnd", "(JLjava/lang/String;I)V", (void*)+[](JNIEnv*, jclass, jlong, jstring, jint) {}},
            {"nativeAsyncTraceForTrackBegin", "(JLjava/lang/String;Ljava/lang/String;I)V",
             (void*)+[](JNIEnv*, jclass, jlong, jstring, jstring, jint) {}},
            {"nativeAsyncTraceForTrackEnd", "(JLjava/lang/String;I)V", (void*)+[](JNIEnv*, jclass, jlong, jstring, jint) {}},
            {"nativeInstant", "(JLjava/lang/String;)V", (void*)+[](JNIEnv*, jclass, jlong, jstring) {}},
            {"nativeInstantForTrack", "(JLjava/lang/String;Ljava/lang/String;)V", (void*)+[](JNIEnv*, jclass, jlong, jstring, jstring) {}},
    };
    return jniRegisterNativeMethods(env, "android/os/Trace", methods, NELEM(methods));
}

}  // namespace android
