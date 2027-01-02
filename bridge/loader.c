// Loaded into apksim's engine next to Google's libraries (DYLD_INSERT_LIBRARIES). Waits for the Android runtime
// to start, then runs dev.apkbox.bridge.Bridge from bridge.jar, which sits next to this library.
// Also gives Bridge the sockets it needs. It changes no file of apksim.
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <mach/mach.h>
#include <mach/mach_vm.h>
#include <libgen.h>
#include <pthread.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/time.h>
#include <sys/un.h>
#include <unistd.h>
#include <jni.h>
#include "video.h"

static uid_t me; // the Mac user; apksim later makes getuid() answer with the app's uid

static int address(JNIEnv *env, jstring path, struct sockaddr_un *a) {
    const char *p = (*env)->GetStringUTFChars(env, path, NULL);
    memset(a, 0, sizeof *a);
    a->sun_family = AF_UNIX;
    int fits = strlen(p) < sizeof a->sun_path;
    if (fits) strcpy(a->sun_path, p);
    (*env)->ReleaseStringUTFChars(env, path, p);
    return fits;
}

static int plain(int fd) { int on = 1; setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &on, sizeof on); return fd; }

static jint listenAt(JNIEnv *env, jclass c, jstring path) {
    struct sockaddr_un a;
    if (!address(env, path, &a)) return -ENAMETOOLONG;
    int fd = socket(AF_UNIX, SOCK_STREAM, 0);
    unlink(a.sun_path);
    if (fd < 0 || bind(fd, (struct sockaddr *)&a, sizeof a) || chmod(a.sun_path, 0600) || listen(fd, 16)) return -errno;
    return fd;
}

static jint acceptOn(JNIEnv *env, jclass c, jint fd) {
    int s;
    do s = accept(fd, NULL, NULL); while (s < 0 && errno == EINTR);
    if (s < 0) return -errno;
    uid_t uid; gid_t gid;
    if (getpeereid(s, &uid, &gid) || uid != me) { close(s); return 0; } // only this Mac user's processes
    return plain(s);
}

static jint connectTo(JNIEnv *env, jclass c, jstring path) {
    struct sockaddr_un a;
    if (!address(env, path, &a)) return -ENAMETOOLONG;
    int fd = socket(AF_UNIX, SOCK_STREAM, 0);
    if (fd < 0) return -errno;
    if (connect(fd, (struct sockaddr *)&a, sizeof a)) { int e = errno; close(fd); return -e; }
    return plain(fd);
}

/** The process at the other end, as macOS knows it. */
static jint peer(JNIEnv *env, jclass c, jint fd) {
    pid_t pid = 0;
    socklen_t size = sizeof pid;
    // Straight to the kernel: apksim gives its process a getsockopt with Linux's numbers.
#pragma clang diagnostic push
#pragma clang diagnostic ignored "-Wdeprecated-declarations"
    int e = syscall(SYS_getsockopt, fd, SOL_LOCAL, LOCAL_PEERPID, &pid, &size);
#pragma clang diagnostic pop
    return e ? 0 : pid;
}

static jboolean move(JNIEnv *env, jint fd, jbyteArray bytes, jint n, int out) {
    char part[16384];
    for (int at = 0; at < n;) {
        int want = n - at < (int)sizeof part ? n - at : (int)sizeof part;
        if (out) (*env)->GetByteArrayRegion(env, bytes, at, want, (jbyte *)part);
        for (int done = 0; done < want;) {
            ssize_t k = out ? write(fd, part + done, want - done) : read(fd, part + done, want - done);
            if (k < 0 && errno == EINTR) continue;
            if (k <= 0) return JNI_FALSE;
            done += k;
        }
        if (!out) (*env)->SetByteArrayRegion(env, bytes, at, want, (jbyte *)part);
        at += want;
    }
    return JNI_TRUE;
}
static jboolean readAll(JNIEnv *env, jclass c, jint fd, jbyteArray b, jint n) { return move(env, fd, b, n, 0); }
static jboolean writeAll(JNIEnv *env, jclass c, jint fd, jbyteArray b, jint n) { return move(env, fd, b, n, 1); }
/** Moves up to 255 open files along with one byte. Straight to the kernel, as in peer(): the runtime has Linux's structs. */
static long pass(int number, int fd, int *files, int n, int *got) {
    char byte = 0;
    union { struct cmsghdr align; char room[CMSG_SPACE(255 * sizeof(int))]; } control;
    struct iovec part = {&byte, 1};
    struct msghdr m = {.msg_iov = &part, .msg_iovlen = 1, .msg_control = &control, .msg_controllen = CMSG_SPACE(n * sizeof(int))};
    memset(&control, 0, sizeof control);
    struct cmsghdr *c = CMSG_FIRSTHDR(&m);
    if (number == SYS_sendmsg) {
        m.msg_controllen = c->cmsg_len = CMSG_LEN(n * sizeof(int));
        c->cmsg_level = SOL_SOCKET;
        c->cmsg_type = SCM_RIGHTS;
        memcpy(CMSG_DATA(c), files, n * sizeof(int));
    }
    long k;
#pragma clang diagnostic push
#pragma clang diagnostic ignored "-Wdeprecated-declarations"
    do k = syscall(number, fd, &m, 0); while (k < 0 && errno == EINTR);
#pragma clang diagnostic pop
    c = CMSG_FIRSTHDR(&m);
    if (got && k == 1 && c && c->cmsg_level == SOL_SOCKET && c->cmsg_type == SCM_RIGHTS) {
        *got = (c->cmsg_len - CMSG_LEN(0)) / sizeof(int);
        memcpy(files, CMSG_DATA(c), *got * sizeof(int));
    }
    return k;
}

static jboolean give(JNIEnv *env, jclass c, jint fd, jintArray files) {
    int all[255], n = (*env)->GetArrayLength(env, files);
    if (n > 255) return JNI_FALSE;
    (*env)->GetIntArrayRegion(env, files, 0, n, all);
    return pass(SYS_sendmsg, fd, all, n, NULL) == 1;
}

static jintArray take(JNIEnv *env, jclass c, jint fd, jint n) {
    int all[255], got = 0;
    if (n > 255 || pass(SYS_recvmsg, fd, all, n, &got) != 1 || got != n) {
        for (int i = 0; i < got; i++) close(all[i]);
        return NULL;
    }
    for (int i = 0; i < n; i++) fcntl(all[i], F_SETFD, FD_CLOEXEC);
    jintArray files = (*env)->NewIntArray(env, n);
    (*env)->SetIntArrayRegion(env, files, 0, n, all);
    return files;
}

// The app starts at the same time as Bridge, and needs less time. Its main thread waits here until Bridge has put its parts in place:
// Android tells the runtime the app's package on its way to the app's first code.
static pthread_mutex_t gate = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t opened = PTHREAD_COND_INITIALIZER;
static int open_;
static void (*packageName)(JNIEnv *, jclass, jstring);
static jclass bridgeClass;
static jmethodID order; // Bridge.order: the app's providers

static void letGo(JNIEnv *env, jclass c) {
    pthread_mutex_lock(&gate);
    open_ = 1;
    pthread_cond_broadcast(&opened);
    pthread_mutex_unlock(&gate);
}

static int failed(JNIEnv *env, const char *what);

static void waitForBridge(JNIEnv *env, jclass c, jstring name) {
    struct timespec limit;
    clock_gettime(CLOCK_REALTIME, &limit);
    limit.tv_sec += 3; // rather an app without some parts than none
    pthread_mutex_lock(&gate);
    while (!open_ && !pthread_cond_timedwait(&opened, &gate, &limit)) {}
    if (!open_) fprintf(stderr, "apkbox bridge: the app did not wait any longer\n");
    pthread_mutex_unlock(&gate);
    if (order) {
        (*env)->CallStaticVoidMethod(env, bridgeClass, order);
        failed(env, "ordering the providers");
    }
    packageName(env, c, name);
}

/** Called before the app's process is attached. */
static void holdApp(JNIEnv *env) {
    jclass runtime = (*env)->FindClass(env, "dalvik/system/VMRuntime");
    jmethodID method = runtime ? (*env)->GetStaticMethodID(env, runtime, "setProcessPackageName", "(Ljava/lang/String;)V") : NULL;
    if (!method) { (*env)->ExceptionClear(env); return; }
    void *now = ((void **)method)[2]; // ArtMethod's native code, if it is where Android has it: in the runtime itself
    Dl_info info;
    if (((uintptr_t)method & 1) || !now || !dladdr(now, &info) || !strstr(info.dli_fname, "libart")) {
        fprintf(stderr, "apkbox bridge: the app does not wait\n");
        return;
    }
    packageName = now;
    JNINativeMethod ours = {"setProcessPackageName", "(Ljava/lang/String;)V", waitForBridge};
    if ((*env)->RegisterNatives(env, runtime, &ours, 1)) (*env)->ExceptionClear(env);
}

static void shut(JNIEnv *env, jclass c, jint fd) { shutdown(fd, SHUT_RDWR); }
static void closeFd(JNIEnv *env, jclass c, jint fd) { close(fd); }

/** Memory for `n` bytes that another process can have too, by its file. */
static jobject share(JNIEnv *env, jclass c, jint n, jintArray file) {
    char name[32];
    snprintf(name, sizeof name, "/apkbox.%d.%x", getpid(), arc4random());
    int fd = shm_open(name, O_RDWR | O_CREAT | O_EXCL, 0600);
    if (fd < 0) return NULL;
    shm_unlink(name);
    void *at = ftruncate(fd, n) ? MAP_FAILED : mmap(NULL, n, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    if (at == MAP_FAILED) { close(fd); return NULL; }
    (*env)->SetIntArrayRegion(env, file, 0, 1, &fd);
    return (*env)->NewDirectByteBuffer(env, at, n);
}
/** The same for memory that another process made, by its file. */
static jobject map(JNIEnv *env, jclass c, jint fd, jint n) {
    void *at = mmap(NULL, n, PROT_READ, MAP_SHARED, fd, 0);
    return at == MAP_FAILED ? NULL : (*env)->NewDirectByteBuffer(env, at, n);
}
static void unshare(JNIEnv *env, jclass c, jobject memory) {
    munmap((*env)->GetDirectBufferAddress(env, memory), (*env)->GetDirectBufferCapacity(env, memory));
}
static jboolean same(JNIEnv *env, jclass c, jobject a, jobject b, jint n) {
    return !memcmp((*env)->GetDirectBufferAddress(env, a), (*env)->GetDirectBufferAddress(env, b), n);
}

// The camera. apksim leaves out the native half of Android's camera settings, and of what it asks about the surfaces that
// pictures go to. The settings are kept in Meta.java, and a surface answers for itself.

static jclass meta;
static jmethodID metas[15];
#define M(k, ret, name, call, decl, ...) \
    static ret name decl { return (*env)->call(env, meta, metas[k], ##__VA_ARGS__); }
M(0, jlong, metaAllocate, CallStaticLongMethod, (JNIEnv *env, jclass c))
M(1, jlong, metaCopy, CallStaticLongMethod, (JNIEnv *env, jclass c, jlong a), a)
M(2, void, metaClose, CallStaticVoidMethod, (JNIEnv *env, jclass c, jlong a), a)
M(3, jboolean, metaIsEmpty, CallStaticBooleanMethod, (JNIEnv *env, jclass c, jlong a), a)
M(4, jint, metaCount, CallStaticIntMethod, (JNIEnv *env, jclass c, jlong a), a)
M(5, jlong, metaSize, CallStaticLongMethod, (JNIEnv *env, jclass c, jlong a), a)
M(6, void, metaSwap, CallStaticVoidMethod, (JNIEnv *env, jclass c, jlong a, jlong b), a, b)
M(7, void, metaUpdate, CallStaticVoidMethod, (JNIEnv *env, jclass c, jlong a, jlong b), a, b)
M(8, jobject, metaRead, CallStaticObjectMethod, (JNIEnv *env, jclass c, jint tag, jlong a), tag, a)
M(9, void, metaWrite, CallStaticVoidMethod, (JNIEnv *env, jclass c, jint tag, jbyteArray value, jlong a), tag, value, a)
M(10, jint, metaTag, CallStaticIntMethod, (JNIEnv *env, jclass c, jstring name, jlong vendor), name, vendor)
M(11, jint, metaType, CallStaticIntMethod, (JNIEnv *env, jclass c, jint tag, jlong vendor), tag, vendor)
M(12, void, metaToParcel, CallStaticVoidMethod, (JNIEnv *env, jclass c, jobject parcel, jlong a), parcel, a)
M(13, void, metaFromParcel, CallStaticVoidMethod, (JNIEnv *env, jclass c, jobject parcel, jlong a), parcel, a)
M(14, jobject, metaVendorKeys, CallStaticObjectMethod, (JNIEnv *env, jclass c, jlong vendor, jclass type), vendor, type)
static jint metaTagLocal(JNIEnv *env, jclass c, jlong a, jstring name) { return metaTag(env, c, name, 0); }
static jint metaTypeLocal(JNIEnv *env, jclass c, jlong a, jint tag) { return metaType(env, c, tag, 0); }
static void metaDump(JNIEnv *env, jclass c, jlong a) {}
static void metaVendor(JNIEnv *env, jclass c, jlong a, jlong vendor) {}
static jint metaSetup(JNIEnv *env, jclass c) { return 0; }

static const char *const metaMethods[][2] = {
    {"allocate", "()J"}, {"copy", "(J)J"}, {"close", "(J)V"}, {"isEmpty", "(J)Z"}, {"count", "(J)I"}, {"size", "(J)J"}, {"swap", "(JJ)V"},
    {"update", "(JJ)V"}, {"read", "(IJ)[B"}, {"write", "(I[BJ)V"}, {"tag", "(Ljava/lang/String;J)I"}, {"type", "(IJ)I"},
    {"toParcel", "(Landroid/os/Parcel;J)V"}, {"fromParcel", "(Landroid/os/Parcel;J)V"}, {"vendorKeys", "(JLjava/lang/Class;)Ljava/util/ArrayList;"},
};
static const JNINativeMethod metaNatives[] = {
    {"nativeAllocate", "()J", metaAllocate}, {"nativeAllocateCopy", "(J)J", metaCopy}, {"nativeClose", "(J)V", metaClose},
    {"nativeDump", "(J)V", metaDump}, {"nativeGetAllVendorKeys", "(JLjava/lang/Class;)Ljava/util/ArrayList;", metaVendorKeys},
    {"nativeGetBufferSize", "(J)J", metaSize}, {"nativeGetEntryCount", "(J)I", metaCount}, {"nativeGetTagFromKey", "(Ljava/lang/String;J)I", metaTag},
    {"nativeGetTagFromKeyLocal", "(JLjava/lang/String;)I", metaTagLocal}, {"nativeGetTypeFromTag", "(IJ)I", metaType},
    {"nativeGetTypeFromTagLocal", "(JI)I", metaTypeLocal}, {"nativeIsEmpty", "(J)Z", metaIsEmpty},
    {"nativeReadFromParcel", "(Landroid/os/Parcel;J)V", metaFromParcel}, {"nativeReadValues", "(IJ)[B", metaRead},
    {"nativeSetVendorId", "(JJ)V", metaVendor}, {"nativeSetupGlobalVendorTagDescriptor", "()I", metaSetup}, {"nativeSwap", "(JJ)V", metaSwap},
    {"nativeUpdate", "(JJ)V", metaUpdate}, {"nativeWriteToParcel", "(Landroid/os/Parcel;J)V", metaToParcel},
    {"nativeWriteValues", "(I[BJ)V", metaWrite},
};

/** The start of Android's ANativeWindow, as in system/window.h. */
struct window {
    int magic, version; void *reserved[4], *incRef, *decRef;
    uint32_t flags; int minSwap, maxSwap; float xdpi, ydpi; intptr_t oem[4];
    void *setSwapInterval, *dequeue, *lock, *queue;
    int (*query)(const struct window *, int what, int *value), (*perform)(struct window *, int what, ...);
};
enum { WIDTH = 0, HEIGHT = 1, FORMAT = 2, USAGE = 10, DATASPACE = 12, SET_SIZE = 15 /* NATIVE_WINDOW_SET_BUFFERS_USER_DIMENSIONS, for perform */ };

static struct window *windowOf(JNIEnv *env, jobject surface) {
    static struct window *(*from)(JNIEnv *, jobject);
    if (!from) from = dlsym(RTLD_DEFAULT, "ANativeWindow_fromSurface");
    return from && surface ? from(env, surface) : NULL;
}
static void drop(struct window *w) {
    static void (*release)(struct window *);
    if (!release) release = dlsym(RTLD_DEFAULT, "ANativeWindow_release");
    if (release) release(w);
}
enum { GONE = -19 }; // -ENODEV, which Android turns into BufferQueueAbandonedException
static int ask(JNIEnv *env, jobject surface, int what) {
    struct window *w = windowOf(env, surface);
    int value = 0, e = w ? w->query(w, what, &value) : GONE;
    if (w) drop(w);
    return e ? GONE : value;
}
static jint surfaceType(JNIEnv *env, jclass c, jobject surface) { return ask(env, surface, FORMAT); }
static jint surfaceDataspace(JNIEnv *env, jclass c, jobject surface) { return ask(env, surface, DATASPACE); }
static jlong surfaceUsage(JNIEnv *env, jclass c, jobject surface) { return ask(env, surface, USAGE); }
static jint surfaceSize(JNIEnv *env, jclass c, jobject surface, jintArray size) {
    jint both[2] = {ask(env, surface, WIDTH), ask(env, surface, HEIGHT)};
    if (both[0] < 0 || both[1] < 0) return GONE;
    (*env)->SetIntArrayRegion(env, size, 0, 2, both);
    return 0;
}
static jlong surfaceId(JNIEnv *env, jclass c, jobject surface) {
    struct window *w = windowOf(env, surface);
    if (w) drop(w);
    return (jlong)w;
}
static void resize(JNIEnv *env, jclass c, jobject surface, jint w, jint h) {
    struct window *it = windowOf(env, surface);
    if (!it) return;
    it->perform(it, SET_SIZE, w, h);
    drop(it);
}
static const JNINativeMethod surfaceNatives[] = {
    {"nativeDetectSurfaceDataspace", "(Landroid/view/Surface;)I", surfaceDataspace}, {"nativeDetectSurfaceDimens", "(Landroid/view/Surface;[I)I", surfaceSize},
    {"nativeDetectSurfaceType", "(Landroid/view/Surface;)I", surfaceType}, {"nativeDetectSurfaceUsageFlags", "(Landroid/view/Surface;)J", surfaceUsage},
    {"nativeGetSurfaceId", "(Landroid/view/Surface;)J", surfaceId}, {"nativeGetSurfaceUniqueId", "(Landroid/view/Surface;)J", surfaceId},
};

/** Turns w by h pixels, whose first byte is blue or else red, into YUV: first all of Y, and then U and V (or V and U) in turns. Full range, as in a JPEG file. */
static void yuv(JNIEnv *env, jclass c, jobject pixels, jobject to, jint w, jint h, jboolean blue, jboolean vFirst) {
    const uint8_t *in = (*env)->GetDirectBufferAddress(env, pixels);
    uint8_t *y = (*env)->GetDirectBufferAddress(env, to), *uv = y + w * h;
    for (int j = 0; j < h; j++)
        for (int i = 0; i < w; i++, in += 4) {
            int r = in[blue ? 2 : 0], g = in[1], b = in[blue ? 0 : 2];
            *y++ = (77 * r + 150 * g + 29 * b + 128) >> 8;
            if ((i | j) & 1) continue;
            int u = ((-43 * r - 85 * g + 128 * b + 128) >> 8) + 128, v = ((128 * r - 107 * g - 21 * b + 128) >> 8) + 128;
            uv[vFirst] = u > 255 ? 255 : u;
            uv[!vFirst] = v > 255 ? 255 : v;
            uv += 2;
        }
}
static jobject part(JNIEnv *env, jclass c, jobject of, jint from, jint n) {
    return (*env)->NewDirectByteBuffer(env, (char *)(*env)->GetDirectBufferAddress(env, of) + from, n);
}

// Images.java has the pictures of the ImageReaders that apksim cannot fill. What it says it does not know goes on to apksim.
static jclass images;
static jmethodID made, setup, release, closeReader, ours, planes, about;
static struct {
    jobject (*surface)(JNIEnv *, jobject);
    jint (*setup)(JNIEnv *, jobject, jobject);
    void (*release)(JNIEnv *, jobject, jobject);
    void (*close)(JNIEnv *, jobject);
    jint (*detach)(JNIEnv *, jobject, jobject, jboolean);
    jobject (*planes)(JNIEnv *, jobject, jint, jint, jlong);
    jint (*width)(JNIEnv *, jobject), (*height)(JNIEnv *, jobject), (*format)(JNIEnv *, jobject, jint), (*fence)(JNIEnv *, jobject);
    jobject (*buffer)(JNIEnv *, jobject);
} theirs;

static jobject readerSurface(JNIEnv *env, jobject reader) {
    jobject surface = theirs.surface(env, reader);
    if (surface && !(*env)->ExceptionCheck(env)) (*env)->CallStaticVoidMethod(env, images, made, reader, surface);
    return surface;
}
static jint readerSetup(JNIEnv *env, jobject reader, jobject image) {
    jint e = (*env)->CallStaticIntMethod(env, images, setup, reader, image);
    return (*env)->ExceptionCheck(env) || e >= 0 ? e : theirs.setup(env, reader, image);
}
static void readerRelease(JNIEnv *env, jobject reader, jobject image) {
    if (!(*env)->CallStaticBooleanMethod(env, images, release, reader, image) && !(*env)->ExceptionCheck(env)) theirs.release(env, reader, image);
}
static void readerClose(JNIEnv *env, jobject reader) {
    (*env)->CallStaticVoidMethod(env, images, closeReader, reader);
    if (!(*env)->ExceptionCheck(env)) theirs.close(env, reader);
}
static jint readerDetach(JNIEnv *env, jobject reader, jobject image, jboolean throws) {
    if (!(*env)->CallStaticBooleanMethod(env, images, ours, reader)) return theirs.detach(env, reader, image, throws);
    (*env)->ThrowNew(env, (*env)->FindClass(env, "java/lang/UnsupportedOperationException"), "this phone cannot detach images");
    return 0;
}
static jobject imagePlanes(JNIEnv *env, jobject image, jint n, jint format, jlong usage) {
    jobject all = (*env)->CallStaticObjectMethod(env, images, planes, image);
    return all || (*env)->ExceptionCheck(env) ? all : theirs.planes(env, image, n, format, usage);
}
enum { NOT_OURS = INT32_MIN };
static jint imageAbout(JNIEnv *env, jobject image, jint what) { return (*env)->CallStaticIntMethod(env, images, about, image, what); }
static jint imageWidth(JNIEnv *env, jobject image) { jint is = imageAbout(env, image, 0); return is == NOT_OURS ? theirs.width(env, image) : is; }
static jint imageHeight(JNIEnv *env, jobject image) { jint is = imageAbout(env, image, 1); return is == NOT_OURS ? theirs.height(env, image) : is; }
static jint imageFormat(JNIEnv *env, jobject image, jint reader) { jint is = imageAbout(env, image, 2); return is == NOT_OURS ? theirs.format(env, image, reader) : is; }
static jint imageFence(JNIEnv *env, jobject image) { jint is = imageAbout(env, image, 3); return is == NOT_OURS ? theirs.fence(env, image) : is; }
static jobject imageBuffer(JNIEnv *env, jobject image) { return theirs.buffer && imageAbout(env, image, 0) == NOT_OURS ? theirs.buffer(env, image) : NULL; }

/** Puts the functions above in front of apksim's. `methods` is where ART keeps each of these: 16 bytes of numbers, and then the native function. */
static jboolean installImages(JNIEnv *env, jclass c, jclass class, jlongArray methods) {
    static const JNINativeMethod mine[] = {
        {"nativeGetSurface", "()Landroid/view/Surface;", readerSurface}, {"nativeImageSetup", "(Landroid/media/Image;)I", readerSetup},
        {"nativeReleaseImage", "(Landroid/media/Image;)V", readerRelease}, {"nativeClose", "()V", readerClose}, {"nativeDetachImage", "(Landroid/media/Image;Z)I", readerDetach},
        {"nativeCreatePlanes", "(IIJ)[Landroid/media/ImageReader$SurfaceImage$SurfacePlane;", imagePlanes}, {"nativeGetWidth", "()I", imageWidth},
        {"nativeGetHeight", "()I", imageHeight}, {"nativeGetFormat", "(I)I", imageFormat}, {"nativeGetFenceFd", "()I", imageFence},
        {"nativeGetHardwareBuffer", "()Landroid/hardware/HardwareBuffer;", imageBuffer},
    };
    enum { ALL = sizeof mine / sizeof *mine, OF_READER = 5, BUFFER = ALL - 1 };
    _Static_assert(sizeof theirs == ALL * sizeof(void *), "one function each");
    jlong where[ALL];
    (*env)->GetLongArrayRegion(env, methods, 0, ALL, where);
    for (int i = 0; i < ALL; i++) {
        void *now = ((void **)where[i])[2];
        Dl_info info;
        if (now && dladdr(now, &info) && strstr(info.dli_fname, "libandroid_runtime")) {
            ((void **)&theirs)[i] = now;
        } else if (i != BUFFER) { // apksim has none of that one. Another means that ART keeps them elsewhere: change nothing
            fprintf(stderr, "apkbox bridge: ImageReader has no %s\n", mine[i].name);
            return JNI_FALSE;
        }
    }
    images = (*env)->NewGlobalRef(env, class);
    made = (*env)->GetStaticMethodID(env, images, "made", "(Landroid/media/ImageReader;Landroid/view/Surface;)V");
    setup = (*env)->GetStaticMethodID(env, images, "setup", "(Ljava/lang/Object;Ljava/lang/Object;)I");
    release = (*env)->GetStaticMethodID(env, images, "release", "(Ljava/lang/Object;Ljava/lang/Object;)Z");
    closeReader = (*env)->GetStaticMethodID(env, images, "close", "(Ljava/lang/Object;)V");
    ours = (*env)->GetStaticMethodID(env, images, "ours", "(Ljava/lang/Object;)Z");
    planes = (*env)->GetStaticMethodID(env, images, "planes", "(Ljava/lang/Object;)Ljava/lang/Object;");
    about = (*env)->GetStaticMethodID(env, images, "about", "(Ljava/lang/Object;I)I");
    if ((*env)->ExceptionCheck(env)) return JNI_FALSE;
    return !(*env)->RegisterNatives(env, (*env)->FindClass(env, "android/media/ImageReader"), mine, OF_READER)
        && !(*env)->RegisterNatives(env, (*env)->FindClass(env, "android/media/ImageReader$SurfaceImage"), mine + OF_READER, ALL - OF_READER);
}

// One property that apksim fixes when the app starts, and that the user can change on the phone.
static jstring (*propertyOf)(JNIEnv *, jclass, jstring, jstring);
static char changedKey[92];
static jsize changedLength;
static _Atomic(jobject) changedValue; // an older one stays: another thread may be reading it

static jstring property(JNIEnv *env, jclass c, jstring key, jstring otherwise) {
    if (key && (*env)->GetStringUTFLength(env, key) == changedLength) {
        char name[sizeof changedKey] = {0};
        (*env)->GetStringUTFRegion(env, key, 0, (*env)->GetStringLength(env, key), name);
        if (!strcmp(name, changedKey)) return (*env)->NewLocalRef(env, changedValue);
    }
    return propertyOf(env, c, key, otherwise);
}

/** See installImages for `method`. */
static jboolean setProperty(JNIEnv *env, jclass c, jlong method, jstring key, jstring value) {
    if (!propertyOf) {
        void *now = ((void **)method)[2];
        Dl_info info;
        if (!now || !dladdr(now, &info) || !strstr(info.dli_fname, "libandroid_runtime")) return JNI_FALSE;
        if ((*env)->GetStringUTFLength(env, key) >= (jsize)sizeof changedKey) return JNI_FALSE;
        (*env)->GetStringUTFRegion(env, key, 0, (*env)->GetStringLength(env, key), changedKey);
        propertyOf = now;
    }
    changedValue = (*env)->NewGlobalRef(env, value);
    if (changedLength) return JNI_TRUE;
    changedLength = strlen(changedKey);
    static const JNINativeMethod mine = {"native_get", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;", property};
    return !(*env)->RegisterNatives(env, (*env)->FindClass(env, "android/os/SystemProperties"), &mine, 1);
}

// The phone records no video, whatever the quality.
static void noInit(JNIEnv *env, jclass c) {}
static jboolean noProfile(JNIEnv *env, jclass c, jint camera, jint quality) { return JNI_FALSE; }
static jobject nullProfile(JNIEnv *env, jclass c, jint camera, jint quality) {
    (*env)->ThrowNew(env, (*env)->FindClass(env, "java/lang/RuntimeException"), "Error retrieving camcorder profile params"); // as Android
    return NULL;
}
static jobject nullProfiles(JNIEnv *env, jclass c, jint camera, jint quality, jboolean advanced) { return NULL; }
static const JNINativeMethod profileNatives[] = {
    {"native_init", "()V", noInit}, {"native_has_camcorder_profile", "(II)Z", noProfile},
    {"native_get_camcorder_profile", "(II)Landroid/media/CamcorderProfile;", nullProfile},
    {"native_get_camcorder_profiles", "(IIZ)Landroid/media/EncoderProfiles;", nullProfiles},
};

// Results could come through a queue between processes. Ours come with the call instead.
static jlong noQueue(JNIEnv *env, jclass c, jobject parcel) { return 0; }
static jlong noResult(JNIEnv *env, jclass c, jlong queue, jlong size) { return 0; }
static void noClose(JNIEnv *env, jclass c, jlong queue) {}
static const JNINativeMethod deviceNatives[] = {
    {"nativeCreateFMQReader", "(Landroid/os/Parcel;)J", noQueue}, {"nativeReadResultMetadata", "(JJ)J", noResult}, {"nativeClose", "(J)V", noClose},
};

/** Called by Camera.java with the class Meta. Leaves an exception if something is different. */
static void camera(JNIEnv *env, jclass c, jclass store) {
    meta = (*env)->NewGlobalRef(env, store);
    for (size_t i = 0; i < sizeof metaMethods / sizeof *metaMethods; i++) metas[i] = (*env)->GetStaticMethodID(env, meta, metaMethods[i][0], metaMethods[i][1]);
    if ((*env)->ExceptionCheck(env)) return;
    const struct { const char *class; const JNINativeMethod *all; int n; } missing[] = {
#define OF(natives) natives, sizeof natives / sizeof *natives
        {"android/hardware/camera2/impl/CameraMetadataNative", OF(metaNatives)}, {"android/hardware/camera2/utils/SurfaceUtils", OF(surfaceNatives)},
        {"android/hardware/camera2/impl/CameraDeviceImpl", OF(deviceNatives)}, {"android/media/CamcorderProfile", OF(profileNatives)},
    };
    for (size_t i = 0; i < sizeof missing / sizeof *missing; i++) {
        jclass class = (*env)->FindClass(env, missing[i].class);
        if (!class || (*env)->RegisterNatives(env, class, missing[i].all, missing[i].n)) return;
    }
}

void oldCamera(JNIEnv *env, jclass c, jclass calls); // in oldcamera.c
// Folders that all apps share are links in each app's storage. A phone has the files themselves there, so File.getCanonicalPath,
// by which FileProvider and the download manager check where a file is, has to say so too.
static jstring (*canonical)(JNIEnv *, jobject, jstring, jboolean);
static struct { char *from, *to; } linked[16];
static int links;

static jstring canonicalHere(JNIEnv *env, jobject fs, jstring path, jboolean newer) {
    jstring it = canonical(env, fs, path, newer);
    if (!it || (*env)->ExceptionCheck(env)) return it;
    const char *p = (*env)->GetStringUTFChars(env, it, NULL);
    char *here = NULL;
    for (int i = 0; i < links && !here; i++) {
        size_t n = strlen(linked[i].to);
        if (!strncmp(p, linked[i].to, n) && (!p[n] || p[n] == '/')) asprintf(&here, "%s%s", linked[i].from, p + n);
    }
    (*env)->ReleaseStringUTFChars(env, it, p);
    if (here) it = (*env)->NewStringUTF(env, here);
    free(here);
    return it;
}

/** Called once by Photos.java, with pairs: where the app sees a folder, and where it is. */
static jboolean linkFolders(JNIEnv *env, jclass c, jobjectArray pairs) {
    canonical = dlsym(RTLD_DEFAULT, "Java_java_io_UnixFileSystem_canonicalize0");
    int n = (*env)->GetArrayLength(env, pairs) / 2;
    if (!canonical || n > (int)(sizeof linked / sizeof *linked)) return JNI_FALSE;
    for (int i = 0; i < n * 2; i++) {
        jstring each = (*env)->GetObjectArrayElement(env, pairs, i);
        const char *p = (*env)->GetStringUTFChars(env, each, NULL);
        *(i % 2 ? &linked[i / 2].to : &linked[i / 2].from) = strdup(p);
        (*env)->ReleaseStringUTFChars(env, each, p);
    }
    links = n;
    const JNINativeMethod mine = {"canonicalize0", "(Ljava/lang/String;Z)Ljava/lang/String;", canonicalHere};
    if (!(*env)->RegisterNatives(env, (*env)->FindClass(env, "java/io/UnixFileSystem"), &mine, 1)) return JNI_TRUE;
    (*env)->ExceptionClear(env);
    return JNI_FALSE;
}

static const JNINativeMethod natives[] = {
    {"folders", "([Ljava/lang/String;)Z", linkFolders},
    {"share", "(I[I)Ljava/nio/ByteBuffer;", share}, {"map", "(II)Ljava/nio/ByteBuffer;", map}, {"unshare", "(Ljava/nio/ByteBuffer;)V", unshare},
    {"same", "(Ljava/nio/ByteBuffer;Ljava/nio/ByteBuffer;I)Z", same},
    {"listen", "(Ljava/lang/String;)I", listenAt}, {"accept", "(I)I", acceptOn}, {"connect", "(Ljava/lang/String;)I", connectTo},
    {"peer", "(I)I", peer}, {"read", "(I[BI)Z", readAll}, {"write", "(I[BI)Z", writeAll},
    {"give", "(I[I)Z", give}, {"take", "(II)[I", take}, {"shut", "(I)V", shut}, {"close", "(I)V", closeFd},
    {"ready", "()V", letGo}, {"property", "(JLjava/lang/String;Ljava/lang/String;)Z", setProperty},
    {"camera", "(Ljava/lang/Class;)V", camera}, {"oldCamera", "(Ljava/lang/Class;)V", oldCamera}, {"images", "(Ljava/lang/Class;[J)Z", installImages}, {"yuv", "(Ljava/nio/ByteBuffer;Ljava/nio/ByteBuffer;IIZZ)V", yuv}, {"resize", "(Landroid/view/Surface;II)V", resize}, {"part", "(Ljava/nio/ByteBuffer;II)Ljava/nio/ByteBuffer;", part},
};

static int failed(JNIEnv *env, const char *what);

/**
 * Keeps the page that null points to empty. Android notices null by the fault that reading it causes. In apksim, null is
 * the start of its Java heap's address range, and nothing reserves that page: macOS may put a graphics buffer there, and
 * then compiled code reads that instead of throwing a NullPointerException.
 */
static uintptr_t javaNull;

static void guardNull(JNIEnv *env) {
    jclass runtime = (*env)->FindClass(env, "dalvik/system/VMRuntime"), byte = (*env)->FindClass(env, "java/lang/Byte");
    if (failed(env, "looking up VMRuntime")) return;
    jmethodID get = (*env)->GetStaticMethodID(env, runtime, "getRuntime", "()Ldalvik/system/VMRuntime;");
    jmethodID make = (*env)->GetMethodID(env, runtime, "newNonMovableArray", "(Ljava/lang/Class;I)Ljava/lang/Object;");
    jmethodID where = (*env)->GetMethodID(env, runtime, "addressOf", "(Ljava/lang/Object;)J");
    jfieldID type = (*env)->GetStaticFieldID(env, byte, "TYPE", "Ljava/lang/Class;");
    if (failed(env, "looking up addressOf")) return;
    jobject it = (*env)->CallStaticObjectMethod(env, runtime, get);
    jobject array = (*env)->CallObjectMethod(env, it, make, (*env)->GetStaticObjectField(env, byte, type), 16);
    mach_vm_address_t null = (*env)->CallLongMethod(env, it, where, array) & ~0xffffffffull;
    if (failed(env, "finding the heap") || !null) return;
    kern_return_t e = mach_vm_map(mach_task_self(), &null, vm_page_size, 0, VM_FLAGS_FIXED, MEMORY_OBJECT_NULL, 0, 0,
                                  VM_PROT_NONE, VM_PROT_NONE, VM_INHERIT_NONE);
    javaNull = null;
    fprintf(stderr, "apkbox bridge: null page at %#llx: %s\n", null, e ? mach_error_string(e) : "reserved");
}

static int failed(JNIEnv *env, const char *what) {
    if (!(*env)->ExceptionCheck(env)) return 0;
    fprintf(stderr, "apkbox bridge: %s failed\n", what);
    (*env)->ExceptionDescribe(env);
    (*env)->ExceptionClear(env);
    return 1;
}

// The process of an isolated service (Side.java) must not start before the library is there. apksim can be told to wait a
// moment before it gives a process its app; its settings are ready long before that.
static void hold(JNIEnv *env, jclass classes, jmethodID find, jfieldID status) {
    jstring name = (*env)->NewStringUTF(env, "android.os.SystemProperties");
    for (;; usleep(500)) {
        jclass it = (*env)->CallStaticObjectMethod(env, classes, find, NULL, name);
        if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); continue; }
        if (!it) continue;
        if (((unsigned)(*env)->GetIntField(env, it, status) >> 28) >= 14) {
            jmethodID set = (*env)->GetStaticMethodID(env, it, "set", "(Ljava/lang/String;Ljava/lang/String;)V");
            if (set) (*env)->CallStaticVoidMethod(env, it, set, (*env)->NewStringUTF(env, "droidsim.test.bind_delay_ms"), (*env)->NewStringUTF(env, "150"));
            // CapDroid's own engine waits for as long as this says so
            if (set) (*env)->CallStaticVoidMethod(env, it, set, (*env)->NewStringUTF(env, "capdroid.hold"), (*env)->NewStringUTF(env, "1"));
            failed(env, "holding the app");
            return;
        }
        (*env)->DeleteLocalRef(env, it);
    }
}

static void *start(void *bus) {
    jint (*vms)(JavaVM **, jsize, jsize *) = NULL;
    JavaVM *vm = NULL;
    JNIEnv *env = NULL;
    for (jsize n = 0; !n; usleep(1000)) {
        if (!vms) vms = dlsym(RTLD_DEFAULT, "JNI_GetCreatedJavaVMs");
        if (vms) vms(&vm, 1, &n);
    }
    JavaVMAttachArgs args = {JNI_VERSION_1_6, "apkbox-bridge", NULL};
    if ((*vm)->AttachCurrentThreadAsDaemon(vm, &env, &args) != JNI_OK) return NULL;

    guardNull(env);

    // Wait for the app's process to be set up, without initializing any of its classes too early.
    jclass classes = (*env)->FindClass(env, "java/lang/VMClassLoader"), class = (*env)->FindClass(env, "java/lang/Class");
    jmethodID find = classes ? (*env)->GetStaticMethodID(env, classes, "findLoadedClass", "(Ljava/lang/ClassLoader;Ljava/lang/String;)Ljava/lang/Class;") : NULL;
    jfieldID status = class ? (*env)->GetFieldID(env, class, "status", "I") : NULL;
    if (failed(env, "looking up the runtime") || !find || !status) return NULL;
    holdApp(env);
    if (getenv("APKBOX_SIDE")) hold(env, classes, find, status);
    jstring name = (*env)->NewStringUTF(env, "android.app.ActivityThread");
    for (;; usleep(500)) {
        jobject thread = (*env)->CallStaticObjectMethod(env, classes, find, NULL, name);
        if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); continue; }
        if (!thread) continue;
        int ready = ((unsigned)(*env)->GetIntField(env, thread, status) >> 28) >= 14; // initialized
        if (ready) {
            jfieldID current = (*env)->GetStaticFieldID(env, thread, "sCurrentActivityThread", "Landroid/app/ActivityThread;");
            if (failed(env, "finding the app")) { letGo(env, NULL); return NULL; }
            jobject it = (*env)->GetStaticObjectField(env, thread, current);
            if (it) break;
        }
        (*env)->DeleteLocalRef(env, thread);
    }

    Dl_info here;
    dladdr((void *)start, &here);
    char jar[1024], file[1024];
    strlcpy(file, here.dli_fname, sizeof file);
    snprintf(jar, sizeof jar, "%s/bridge.jar", dirname(file));
    jclass loader = (*env)->FindClass(env, "dalvik/system/PathClassLoader");
    jmethodID make = (*env)->GetMethodID(env, loader, "<init>", "(Ljava/lang/String;Ljava/lang/ClassLoader;)V");
    jobject ours = (*env)->NewObject(env, loader, make, (*env)->NewStringUTF(env, jar), NULL);
    if (failed(env, "opening bridge.jar")) { letGo(env, NULL); return NULL; }
    jmethodID load = (*env)->GetMethodID(env, loader, "loadClass", "(Ljava/lang/String;)Ljava/lang/Class;");
    jclass sockets = (*env)->CallObjectMethod(env, ours, load, (*env)->NewStringUTF(env, "dev.apkbox.bridge.Sockets"));
    if (failed(env, "loading Sockets") || (*env)->RegisterNatives(env, sockets, natives, sizeof natives / sizeof *natives)) { failed(env, "registering"); letGo(env, NULL); return NULL; }
    registerNatives(env, (*env)->CallObjectMethod(env, ours, load, (*env)->NewStringUTF(env, "dev.apkbox.bridge.Natives")));
    registerWatch(env, (*env)->CallObjectMethod(env, ours, load, (*env)->NewStringUTF(env, "dev.apkbox.bridge.Watch")));
    registerVideo(env, (*env)->CallObjectMethod(env, ours, load, (*env)->NewStringUTF(env, "dev.apkbox.bridge.Frames")));
    failed(env, "registering for video"); // then there is none, see Video
    jclass bridge = (*env)->CallObjectMethod(env, ours, load, (*env)->NewStringUTF(env, "dev.apkbox.bridge.Bridge"));
    if (failed(env, "loading Bridge")) { letGo(env, NULL); return NULL; }
    jmethodID run = (*env)->GetStaticMethodID(env, bridge, "start", "(Ljava/lang/String;)V");
    if (failed(env, "finding start")) { letGo(env, NULL); return NULL; }
    bridgeClass = (*env)->NewGlobalRef(env, bridge);
    order = (*env)->GetStaticMethodID(env, bridge, "order", "()V");
    if (failed(env, "finding order")) order = NULL;
    (*env)->CallStaticVoidMethod(env, bridge, run, (*env)->NewStringUTF(env, bus));
    failed(env, "starting");
    letGo(env, NULL);
    (*vm)->DetachCurrentThread(vm);
    return NULL;
}

// apksim starts its engine through /usr/bin/arch, and macOS removes this library's setting from the environment of its
// own programs. arch can set it again itself.
static int execThroughArch(const char *file, char *const argv[]) {
    const char *library = getenv("DYLD_INSERT_LIBRARIES");
    if (strcmp(file, "/usr/bin/arch") || !library || !getenv("APKBOX_BUS")) return execvp(file, argv);
    int n = 0;
    while (argv[n]) n++;
    char **more = calloc(n + 3, sizeof *more), *setting = NULL;
    asprintf(&setting, "DYLD_INSERT_LIBRARIES=%s", library);
    more[0] = argv[0];
    more[1] = "-e";
    more[2] = setting;
    memcpy(more + 3, argv + 1, (n - 1) * sizeof *more);
    return execvp(file, more);
}
__attribute__((used, section("__DATA,__interpose"))) static const struct { const void *ours, *theirs; } arch = {execThroughArch, execvp};

// Memory faults have two takers. The Android runtime turns those at null and at the end of the stack into exceptions, and WebView's
// JavaScript engine needs those at its own code. apksim puts the handler for the second in front of the first one when WebView
// starts, and from then on every NullPointerException ends the app, also one that the app would catch. So the faults are sorted here.
//
// While the runtime handles a fault it blocks most signals, for its own thread as it thinks. But macOS's sigprocmask blocks them in
// all threads, and they stay blocked. WebView uses SIGTRAP to go on after each of its faults, and would try that forever.
static int maskSignals(int how, const sigset_t *next, sigset_t *old) {
    int e = pthread_sigmask(how, next, old);
    if (e) errno = e;
    return e ? -1 : 0;
}
__attribute__((used, section("__DATA,__interpose"))) static const struct { const void *ours, *theirs; } masks = {maskSignals, sigprocmask};

static struct sigaction runtime[32], scripts[32];

static void sortFault(int n, siginfo_t *info, void *context) {
    uintptr_t at = (uintptr_t)info->si_addr, top = (uintptr_t)pthread_get_stackaddr_np(pthread_self());
    size_t size = pthread_get_stacksize_np(pthread_self());
    int forRuntime = at < vm_page_size || (javaNull && at - javaNull < vm_page_size) || (at <= top && at >= top - size - vm_page_size);
    (forRuntime || !scripts[n].sa_sigaction ? runtime : scripts)[n].sa_sigaction(n, info, context);
}

static int comesFrom(const struct sigaction *it, const char *library, const char *name) {
    Dl_info info;
    return (void *)it->sa_handler > (void *)SIG_IGN && dladdr((void *)it->sa_sigaction, &info) && strstr(info.dli_fname, library)
        && (!name || (info.dli_sname && !strcmp(info.dli_sname, name)));
}

static int handleSignal(int n, const struct sigaction *next, struct sigaction *old) {
    if (!next || (n != SIGBUS && n != SIGSEGV)) return sigaction(n, next, old);
    struct sigaction now;
    if (sigaction(n, NULL, &now)) return -1;
    if (comesFrom(next, "libsigchain", NULL)) {
        if (now.sa_sigaction == sortFault) return 0; // wants to be the first again, which it is for its own faults
        runtime[n] = *next;
    } else if (runtime[n].sa_sigaction && comesFrom(next, "libc_impl", "jit_host_handler")) {
        scripts[n] = *next;
    } else return sigaction(n, next, old);
    struct sigaction ours = runtime[n];
    ours.sa_sigaction = sortFault;
    return sigaction(n, &ours, old);
}
__attribute__((used, section("__DATA,__interpose"))) static const struct { const void *ours, *theirs; } signals = {handleSignal, sigaction};

// An app's program code is compressed in its APK. Android unpacks it into memory, which stays occupied as long as the app runs: up to
// some hundred MB. When it is ready, and Android makes it read-only, the same bytes from a file take its place. macOS can drop those
// whenever it needs the memory. The files are in the folder APKBOX_CODE, named after the SHA-1 that is in the code. If anything is
// not as expected, the memory stays as it is.
enum { CODE_LEAST = 256 * 1024 };

static int sameBytes(int file, const void *at, size_t size) {
    struct stat about;
    if (fstat(file, &about) || (size_t) about.st_size != size) return 0;
    void *bytes = mmap(NULL, size, PROT_READ, MAP_PRIVATE, file, 0);
    if (bytes == MAP_FAILED) return 0;
    int same = !memcmp(bytes, at, size);
    munmap(bytes, size);
    return same;
}

static int codeFile(const unsigned char *at, size_t size) {
    const char *folder = getenv("APKBOX_CODE");
    if (!folder || !*folder) return -1;
    char path[1024], part[1100], name[41];
    for (int i = 0; i < 20; i++) snprintf(name + 2 * i, 3, "%02x", at[12 + i]);
    if (snprintf(path, sizeof path, "%s/%s-%zx", folder, name, size) >= (int) sizeof path) return -1;
    int file = open(path, O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (file >= 0) {
        if (sameBytes(file, at, size)) { futimes(file, NULL); return file; }
        close(file);
        unlink(path);
    }
    for (char *slash = strchr(path + 1, '/'); slash; slash = strchr(slash + 1, '/')) { *slash = 0; mkdir(path, 0700); *slash = '/'; }
    snprintf(part, sizeof part, "%s.%d", path, getpid());
    file = open(part, O_RDWR | O_CREAT | O_EXCL | O_CLOEXEC, 0600);
    if (file < 0) return -1;
    size_t done = 0;
    for (ssize_t n; done < size && (n = write(file, at + done, size - done > 1 << 24 ? 1 << 24 : size - done)) > 0; ) done += n;
    if (done == size && sameBytes(file, at, size) && !fchmod(file, 0400) && !rename(part, path)) return file;
    unlink(part);
    close(file);
    return -1;
}

static int protectMemory(void *at, size_t size, int how) {
    int saved = errno;
    if (how == PROT_READ && size >= CODE_LEAST && ((uintptr_t) at | size) % getpagesize() == 0) {
        mach_vm_address_t start = (mach_vm_address_t) at;
        mach_vm_size_t length;
        vm_region_extended_info_data_t about;
        mach_msg_type_number_t count = VM_REGION_EXTENDED_INFO_COUNT;
        mach_port_t none;
        if (!mach_vm_region(mach_task_self(), &start, &length, VM_REGION_EXTENDED_INFO, (vm_region_info_t) &about, &count, &none)
                && start <= (mach_vm_address_t) at && start + length >= (mach_vm_address_t) at + size
                && about.protection & VM_PROT_READ && !about.external_pager && !memcmp(at, "dex\n", 4)) {
            int file = codeFile(at, size);
            if (file >= 0) {
                void *now = mmap(at, size, PROT_READ, MAP_PRIVATE | MAP_FIXED, file, 0);
                close(file);
                if (now == at) { errno = saved; return 0; }
            }
        }
    }
    errno = saved;
    return mprotect(at, size, how);
}
__attribute__((used, section("__DATA,__interpose"))) static const struct { const void *ours, *theirs; } protect = {protectMemory, mprotect};

// apksim's compositor takes over what an app has drawn once in each period of the display, at a fixed moment halfway. An app that is done
// around that moment has two pictures ready in one period and none in the next, and the first of the two is never seen. Web pages often
// are, as apksim draws them without the graphics card: of 60 pictures a second, 35 to 40 were left. So each picture is taken as soon as
// it is there. On average there still are no more than the display shows: one can come up to three quarters of a period early, for apps
// that are late now and then. If a new version of apksim does this in another way, it sleeps as before.
static int sleepLess(const struct timespec *asked, struct timespec *left) {
    static void *_Atomic place;     // in apksim's compositor, which sleeps there only for this
    static void (*period)(long long *, long long *);
    static int64_t turn;            // when the next picture is due; only the compositor's thread uses it
    void *caller = __builtin_return_address(0);
    if (!place) {
        Dl_info info;
        if (!dladdr(caller, &info) || !info.dli_sname || strcmp(info.dli_sname, "_ZN8droidsim7surface2os21sleepUntilMonotonicNsEx")) return nanosleep(asked, left);
        period = dlsym(RTLD_DEFAULT, "_ZN8droidsim7surface9vsyncGridEPxS1_");
        place = caller;
    }
    if (caller != place || !period) return nanosleep(asked, left);
    long long start = 0, length = 0;
    period(&start, &length);
    if (length <= 0) return nanosleep(asked, left);
    int64_t now = clock_gettime_nsec_np(CLOCK_MONOTONIC), at = turn - length * 3 / 4;
    if (at > now) {
        struct timespec wait = {(at - now) / 1000000000, (at - now) % 1000000000};
        if (nanosleep(&wait, left)) return -1;
        now = at;
    }
    turn = (turn > now ? turn : now) + length;
    return 0;
}
__attribute__((used, section("__DATA,__interpose"))) static const struct { const void *ours, *theirs; } sleeps = {sleepLess, nanosleep};

__attribute__((constructor)) static void loaded(void) {
    const char *bus = getenv("APKBOX_BUS");
    if (!bus || (strcmp(getprogname(), "apksim_engine") && strcmp(getprogname(), "dalvikvm"))) return; // the command line tools load this too
    me = getuid();
    pthread_t thread;
    pthread_create(&thread, NULL, start, strdup(bus));
    pthread_detach(thread);
}
