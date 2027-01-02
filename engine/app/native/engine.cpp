// libcapdroid_app.so: what the Java part of the engine needs beside Android's own libraries.
#include <dlfcn.h>
#include <fcntl.h>
#include <jni.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <unistd.h>

#include <atomic>
#include <cstdio>
#include <cstdlib>
#include <cstring>

extern "C" {
uint8_t* cap_screen_png(int32_t width, int32_t height, size_t* size);
void cap_bytes_free(uint8_t*, size_t);
void cap_screen_draw(uint32_t* out, int32_t width, int32_t height);
void cap_screen_draw_shown(uint32_t* out, int32_t width, int32_t height, uint64_t id);
uint64_t cap_screen_shown();
uint64_t cap_screen_wait_shown(uint64_t seen, uint32_t ms);
void cap_screen_nudge();
void cap_screen_rate(float rate);
char* cap_screen_describe();
void cap_text_free(char*);
}

namespace capdroid {
void registerSurfaces(JavaVM*, JNIEnv*);
void registerAbsent(JNIEnv*);
}

extern "C" JNIEXPORT jbyteArray Java_capdroid_engine_SurfaceFlinger_picture(JNIEnv* env, jclass, jint width, jint height) {
    size_t size = 0;
    uint8_t* png = cap_screen_png(width, height, &size);
    jbyteArray made = env->NewByteArray(static_cast<jsize>(size));
    if (made != nullptr) {
        env->SetByteArrayRegion(made, 0, static_cast<jsize>(size), reinterpret_cast<const jbyte*>(png));
    }
    cap_bytes_free(png, size);
    return made;
}

extern "C" JNIEXPORT jboolean Java_capdroid_engine_SurfaceFlinger_draw(JNIEnv* env, jclass, jobject to, jint width, jint height, jboolean shown, jlong id) {
    void* out = env->GetDirectBufferAddress(to);
    if (out == nullptr || env->GetDirectBufferCapacity(to) < jlong{width} * height * 4) {
        return JNI_FALSE;
    }
    if (shown) {
        cap_screen_draw_shown(static_cast<uint32_t*>(out), width, height, static_cast<uint64_t>(id));
    } else {
        cap_screen_draw(static_cast<uint32_t*>(out), width, height);
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT jlong Java_capdroid_engine_SurfaceFlinger_shown(JNIEnv*, jclass) {
    return static_cast<jlong>(cap_screen_shown());
}

extern "C" JNIEXPORT jlong Java_capdroid_engine_SurfaceFlinger_waitShown(JNIEnv*, jclass, jlong seen, jint ms) {
    return static_cast<jlong>(cap_screen_wait_shown(static_cast<uint64_t>(seen), static_cast<uint32_t>(ms)));
}

extern "C" JNIEXPORT void Java_capdroid_engine_SurfaceFlinger_nudge(JNIEnv*, jclass) {
    cap_screen_nudge();
}

extern "C" JNIEXPORT void Java_capdroid_engine_SurfaceFlinger_rate(JNIEnv*, jclass, jfloat rate) {
    cap_screen_rate(rate);
}

extern "C" JNIEXPORT jstring Java_capdroid_engine_SurfaceFlinger_layers(JNIEnv* env, jclass) {
    char* text = cap_screen_describe();
    jstring made = env->NewStringUTF(text);
    cap_text_free(text);
    return made;
}

extern "C" JNIEXPORT jint Java_capdroid_engine_ScreenLink_fd(JNIEnv* env, jclass, jobject descriptor) {
    jclass type = env->GetObjectClass(descriptor);
    jfieldID field = env->GetFieldID(type, "descriptor", "I");
    return field == nullptr ? -1 : env->GetIntField(descriptor, field);
}

extern "C" JNIEXPORT jobject Java_capdroid_engine_ScreenLink_share(JNIEnv* env, jclass, jint bytes, jintArray file) {
    static std::atomic<unsigned> next{0};
    char name[64];
    std::snprintf(name, sizeof(name), "/capdroid.screen.%d.%u", getpid(), next.fetch_add(1));
    int fd = shm_open(name, O_RDWR | O_CREAT | O_EXCL, 0600);
    if (fd < 0) {
        return nullptr;
    }
    shm_unlink(name);
    fcntl(fd, F_SETFD, FD_CLOEXEC);
    if (ftruncate(fd, bytes) != 0) {
        close(fd);
        return nullptr;
    }
    void* memory = mmap(nullptr, static_cast<size_t>(bytes), PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    if (memory == MAP_FAILED) {
        close(fd);
        return nullptr;
    }
    env->SetIntArrayRegion(file, 0, 1, &fd);
    return env->NewDirectByteBuffer(memory, bytes);
}

extern "C" JNIEXPORT void Java_capdroid_engine_ScreenLink_unshare(JNIEnv* env, jclass, jobject memory, jint file) {
    void* at = env->GetDirectBufferAddress(memory);
    jlong size = env->GetDirectBufferCapacity(memory);
    if (at != nullptr && size > 0) {
        munmap(at, static_cast<size_t>(size));
    }
    if (file >= 0) {
        close(file);
    }
}

extern "C" JNIEXPORT jboolean Java_capdroid_engine_ScreenLink_same(JNIEnv* env, jclass, jobject a, jobject b, jint bytes) {
    void* left = env->GetDirectBufferAddress(a);
    void* right = env->GetDirectBufferAddress(b);
    if (left == nullptr || right == nullptr || bytes < 0) {
        return JNI_FALSE;
    }
    return std::memcmp(left, right, static_cast<size_t>(bytes)) == 0 ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean Java_capdroid_engine_ScreenLink_give(JNIEnv*, jclass, jint socket, jint file) {
    char byte = 0;
    iovec part{&byte, 1};
    alignas(cmsghdr) char control[CMSG_SPACE(sizeof(int))];
    msghdr message{};
    message.msg_iov = &part;
    message.msg_iovlen = 1;
    message.msg_control = control;
    message.msg_controllen = sizeof(control);
    cmsghdr* header = CMSG_FIRSTHDR(&message);
    header->cmsg_level = SOL_SOCKET;
    header->cmsg_type = SCM_RIGHTS;
    header->cmsg_len = CMSG_LEN(sizeof(int));
    std::memcpy(CMSG_DATA(header), &file, sizeof(int));
    return sendmsg(socket, &message, 0) == 1 ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean Java_capdroid_engine_ProcessIdentity_set(JNIEnv*, jclass, jint uid, jint gid) {
    uid_t* identity = static_cast<uid_t*>(dlsym(RTLD_DEFAULT, "capdroid_identity"));
    if (identity == nullptr) {
        return JNI_FALSE;
    }
    identity[1] = gid;
    identity[0] = uid;
    return JNI_TRUE;
}

extern "C" JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void*) {
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        return JNI_ERR;
    }
    capdroid::registerSurfaces(vm, env);
    capdroid::registerAbsent(env);
    return JNI_VERSION_1_6;
}
