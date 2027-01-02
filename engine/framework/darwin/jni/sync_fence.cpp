// android.hardware.SyncFence where pictures are drawn by the processor: by the time anyone gets a fence, what it stands for is done.
#include <jni.h>
#include <nativehelper/JNIHelp.h>
#include <unistd.h>

#include <atomic>

#include "core_jni_helpers.h"

namespace {

struct Done {
    std::atomic<int> users{1};
    int fd;
};

void leave(Done* fence) {
    if (fence->users.fetch_sub(1) == 1) {
        if (fence->fd >= 0) close(fence->fd);
        delete fence;
    }
}

Done* of(jlong at) { return reinterpret_cast<Done*>(at); }

jlong destructor(JNIEnv*, jobject) { return reinterpret_cast<jlong>(&leave); }
jlong create(JNIEnv*, jobject, jint fd) {
    Done* fence = new Done;
    fence->fd = fd;
    return reinterpret_cast<jlong>(fence);
}
jboolean valid(JNIEnv*, jobject, jlong at) { return of(at)->fd >= 0; }
jint file(JNIEnv*, jobject, jlong at) { return of(at)->fd; }
jboolean wait(JNIEnv*, jobject, jlong, jlong) { return JNI_TRUE; }
jlong time(JNIEnv*, jobject, jlong) { return -1; }  // Fence::SIGNAL_TIME_INVALID
void join(JNIEnv*, jobject, jlong at) { of(at)->users.fetch_add(1); }

const JNINativeMethod methods[] = {
        {"nGetDestructor", "()J", (void*)destructor}, {"nCreate", "(I)J", (void*)create}, {"nIsValid", "(J)Z", (void*)valid},
        {"nGetFd", "(J)I", (void*)file},              {"nWait", "(JJ)Z", (void*)wait},    {"nGetSignalTime", "(J)J", (void*)time},
        {"nIncRef", "(J)V", (void*)join},
};

}  // namespace

int register_android_hardware_SyncFence(JNIEnv* env) {
    return android::RegisterMethodsOrDie(env, "android/hardware/SyncFence", methods, NELEM(methods));
}
