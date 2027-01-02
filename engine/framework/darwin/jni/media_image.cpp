// The native half of android.media.ImageReader and ImageWriter. A reader's Surface is a window of its own, whose buffers are
// plain memory: what is drawn or written into one waits there until the app takes it. Android's own reader needs BufferQueue,
// which hwui's stand-in for hosts does not have. CapDroid's bridge puts its own functions in front of these for pictures that
// only it can make (YUV and JPEG from the camera and the video decoder).
//
// A SurfaceTexture takes its pictures from the same kind of window, and hwui copies them for a TextureView (darwin/hwui).
#include "media.h"

#include <android/graphics/canvas.h>
#include <capdroid_frames.h>

#include <utils/Timers.h>  // before Surface.h, which needs nsecs_t
#include <gui/Surface.h>
#include <system/window.h>

#include <algorithm>
#include <condition_variable>
#include <deque>
#include <memory>
#include <mutex>
#include <vector>

namespace capmedia {
namespace {

using android::sp;
using android::Surface;

// What NATIVE_WINDOW_CONCRETE_TYPE answers here, so that engine/app/native/surface.cpp knows that this is no window of a layer
constexpr int kReaderWindow = 100;

/** The size of a buffer of this HAL format, and where each plane of it is. */
struct Plane {
    int rowStride, pixelStride;
    size_t from, length;
};

std::vector<Plane> planesOf(int format, int width, int height) {
    const auto one = [&](int pixel) {
        return std::vector<Plane>{{width * pixel, pixel, 0, static_cast<size_t>(width) * height * pixel}};
    };
    const size_t all = static_cast<size_t>(width) * height;
    const int half = (width + 1) / 2, lines = (height + 1) / 2;
    switch (format) {
        case 0x23:          // YCBCR_420_888: Y, then U and V in turns
            return {{width, 1, 0, all}, {half * 2, 2, all, static_cast<size_t>(half) * 2 * lines - 1},
                    {half * 2, 2, all + 1, static_cast<size_t>(half) * 2 * lines - 1}};
        case 0x32315659:    // YV12: Y, V, U
            return {{width, 1, 0, all}, {half, 1, all + static_cast<size_t>(half) * lines, static_cast<size_t>(half) * lines},
                    {half, 1, all, static_cast<size_t>(half) * lines}};
        case 4:             // RGB_565
        case 0x20363159:    // Y16
            return one(2);
        case 3:             // RGB_888
            return one(3);
        case 0x16:          // RGBA_FP16
            return one(8);
        case 0x20203859:    // Y8
            return one(1);
        case 0x21:          // BLOB, a file such as a JPEG: the producer says how much of it counts
            return {{0, 0, 0, all * 3 / 2 + 65536}};
        default:            // RGBA and what else is drawn on
            return one(4);
    }
}

size_t bytesOf(const std::vector<Plane>& planes) {
    size_t end = 0;
    for (const Plane& p : planes) end = std::max(end, p.from + p.length);
    return end;
}

struct Buffer {
    ANativeWindowBuffer window;  // first: a producer hands this back
    std::vector<uint8_t> pixels;
    int64_t time = 0;
    bool stamped = false;
};

/** The buffers between a producer and an ImageReader, and the Surface that the producer sees. */
class Queue : public Surface {
public:
    Queue(JNIEnv* env, jobject weakReader, int width, int height, int format, int most, bool texture = false)
          : Surface(nullptr), mWidth(width), mHeight(height), mFormat(format), mMost(most), mTexture(texture), mReader(env->NewGlobalRef(weakReader)) {
        ANativeWindow::queueBuffer = [](ANativeWindow* w, ANativeWindowBuffer* b, int) { return self(w)->queueBuffer(b, -1); };
        ANativeWindow::cancelBuffer = [](ANativeWindow* w, ANativeWindowBuffer* b, int) { return self(w)->cancelBuffer(b, -1); };
        ANativeWindow::setSwapInterval = [](ANativeWindow*, int) { return 0; };
    }

    int dequeueBuffer(ANativeWindowBuffer** out, int* fence) override {
        std::unique_lock lock(mLock);
        if (mGone) return -ENODEV;
        Buffer* buffer = nullptr;
        if (!mFree.empty()) {
            buffer = mFree.back();
            mFree.pop_back();
        } else if (mAll.size() >= static_cast<size_t>(mMost) + 2 && !mReady.empty()) {
            // The app does not keep up. A phone makes the producer wait; here the oldest picture that nobody took is given up.
            buffer = mReady.front();
            mReady.pop_front();
        } else {
            mAll.push_back(std::make_unique<Buffer>());
            buffer = mAll.back().get();
            buffer->window.common.incRef = [](android_native_base_t*) {};
            buffer->window.common.decRef = [](android_native_base_t*) {};
        }
        const std::vector<Plane> planes = planesOf(mFormat, mWidth, mHeight);
        buffer->pixels.resize(bytesOf(planes));
        buffer->window.width = mWidth;
        buffer->window.height = mHeight;
        buffer->window.stride = mWidth;
        buffer->window.format = mFormat;
        buffer->window.reserved[0] = buffer->pixels.data();
        buffer->stamped = false;
        *out = &buffer->window;
        if (fence != nullptr) *fence = -1;
        return 0;
    }

    int queueBuffer(ANativeWindowBuffer* back, int) override {
        JNIEnv* env = environment();
        jobject reader = nullptr;
        {
            std::lock_guard lock(mLock);
            if (mGone) return -ENODEV;
            Buffer* buffer = reinterpret_cast<Buffer*>(back);
            if (!buffer->stamped) buffer->time = mStamp != NATIVE_WINDOW_TIMESTAMP_AUTO ? mStamp : systemTime(SYSTEM_TIME_MONOTONIC);
            mStamp = NATIVE_WINDOW_TIMESTAMP_AUTO;
            mReady.push_back(buffer);
            mLast = buffer;
            reader = env->NewLocalRef(mReader);
        }
        jclass type = env->FindClass(mTexture ? "android/graphics/SurfaceTexture" : "android/media/ImageReader");
        env->CallStaticVoidMethod(type, env->GetStaticMethodID(type, "postEventFromNative",
                mTexture ? "(Ljava/lang/ref/WeakReference;)V" : "(Ljava/lang/Object;)V"), reader);
        report(env);
        env->DeleteLocalRef(type);
        env->DeleteLocalRef(reader);
        return 0;
    }

    int cancelBuffer(ANativeWindowBuffer* back, int) override {
        std::lock_guard lock(mLock);
        mFree.push_back(reinterpret_cast<Buffer*>(back));
        return 0;
    }

    int query(int what, int* value) const override {
        std::lock_guard lock(mLock);
        if (mGone) return -ENODEV;
        switch (what) {
            case NATIVE_WINDOW_WIDTH:
            case NATIVE_WINDOW_DEFAULT_WIDTH: *value = mWidth; break;
            case NATIVE_WINDOW_HEIGHT:
            case NATIVE_WINDOW_DEFAULT_HEIGHT: *value = mHeight; break;
            case NATIVE_WINDOW_FORMAT: *value = mFormat; break;
            case NATIVE_WINDOW_CONCRETE_TYPE: *value = kReaderWindow; break;
            case NATIVE_WINDOW_IS_VALID:
            case NATIVE_WINDOW_LAYER_COUNT:
            case NATIVE_WINDOW_MIN_UNDEQUEUED_BUFFERS: *value = 1; break;
            case NATIVE_WINDOW_MAX_BUFFER_COUNT: *value = mMost + 2; break;
            default: *value = 0;
        }
        return 0;
    }

    int perform(int operation, va_list args) override {
        switch (operation) {
            case NATIVE_WINDOW_GET_LAST_DEQUEUE_START:
            case NATIVE_WINDOW_GET_LAST_DEQUEUE_DURATION:
            case NATIVE_WINDOW_GET_LAST_QUEUE_DURATION: *va_arg(args, int64_t*) = 0; break;
            case NATIVE_WINDOW_GET_REFRESH_CYCLE_DURATION: *va_arg(args, int64_t*) = 1000000000 / 60; break;
            case NATIVE_WINDOW_SET_BUFFERS_DIMENSIONS:
            case NATIVE_WINDOW_SET_BUFFERS_USER_DIMENSIONS:
            case NATIVE_WINDOW_SET_BUFFERS_GEOMETRY: {
                const int width = va_arg(args, int), height = va_arg(args, int);
                std::lock_guard lock(mLock);
                if (width > 0 && height > 0) {
                    mWidth = width;
                    mHeight = height;
                }
                break;
            }
            case NATIVE_WINDOW_SET_BUFFERS_TIMESTAMP: {
                const int64_t time = va_arg(args, int64_t);
                std::lock_guard lock(mLock);
                mStamp = time;
                break;
            }
            case CAPDROID_WINDOW_READ: {
                const CapdroidRead read = va_arg(args, CapdroidRead);
                void* to = va_arg(args, void*);
                std::lock_guard lock(mLock);
                std::vector<uint8_t> rgba;
                int width, height;
                if (mLast == nullptr || !convert(*mLast, rgba, &width, &height)) return -ENODATA;
                read(to, rgba.data(), width, height, width * 4);
                break;
            }
            case NATIVE_WINDOW_LOCK: return lock(va_arg(args, ANativeWindow_Buffer*), va_arg(args, ARect*));
            case NATIVE_WINDOW_UNLOCK_AND_POST: return unlockAndPost();
        }
        return 0;
    }

    int lock(ANativeWindow_Buffer* out, ARect* dirty) override {
        ANativeWindowBuffer* buffer;
        const int error = dequeueBuffer(&buffer, nullptr);
        if (error != 0) return error;
        *out = {.width = buffer->width, .height = buffer->height, .stride = buffer->stride, .format = buffer->format, .bits = buffer->reserved[0]};
        if (dirty != nullptr) *dirty = {0, 0, buffer->width, buffer->height};
        mLocked = buffer;
        return 0;
    }

    int unlockAndPost() override {
        ANativeWindowBuffer* buffer = mLocked;
        mLocked = nullptr;
        return buffer == nullptr ? -EINVAL : queueBuffer(buffer, -1);
    }

    // The reader's side

    /** The next picture, or null. `status` is ImageReader's ACQUIRE_*. */
    Buffer* acquire(int* status) {
        std::lock_guard lock(mLock);
        if (mTaken >= mMost) {
            *status = 2;
            return nullptr;
        }
        if (mReady.empty()) {
            *status = 1;
            return nullptr;
        }
        Buffer* buffer = mReady.front();
        mReady.pop_front();
        ++mTaken;
        *status = 0;
        return buffer;
    }

    bool waiting() const {
        std::lock_guard lock(mLock);
        return !mReady.empty();
    }

    void release(Buffer* buffer) {
        std::lock_guard lock(mLock);
        --mTaken;
        mFree.push_back(buffer);
    }

    /** A picture as RGBA, from what can be drawn on or from YUV. */
    static bool convert(const Buffer& buffer, std::vector<uint8_t>& to, int* width, int* height) {
        const int w = buffer.window.width, h = buffer.window.height, format = buffer.window.format;
        if (format != 1 && format != 2 && format != 0x23 && format != 0x32315659) return false;
        to.resize(static_cast<size_t>(w) * h * 4);
        *width = w;
        *height = h;
        if (format == 1 || format == 2) {
            memcpy(to.data(), buffer.pixels.data(), to.size());
            if (format == 2) for (size_t i = 3; i < to.size(); i += 4) to[i] = 255;  // RGBX
            return true;
        }
        const std::vector<Plane> planes = planesOf(format, w, h);
        const Plane& u = planes[1];
        const Plane& v = planes[2];
        const auto byte = [](int x) { return static_cast<uint8_t>(std::clamp(x >> 8, 0, 255)); };
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                const int l = 298 * (buffer.pixels[planes[0].from + y * planes[0].rowStride + x] - 16) + 128;
                const int d = buffer.pixels[u.from + y / 2 * u.rowStride + x / 2 * u.pixelStride] - 128;
                const int e = buffer.pixels[v.from + y / 2 * v.rowStride + x / 2 * v.pixelStride] - 128;
                uint8_t* out = &to[(static_cast<size_t>(y) * w + x) * 4];
                out[0] = byte(l + 409 * e);  // BT.601, limited range
                out[1] = byte(l - 100 * d - 208 * e);
                out[2] = byte(l + 516 * d);
                out[3] = 255;
            }
        }
        return true;
    }

    void setDefaultSize(int width, int height) {
        std::lock_guard lock(mLock);
        mWidth = width;
        mHeight = height;
    }

    bool gone() const {
        std::lock_guard lock(mLock);
        return mGone;
    }

    void abandon(JNIEnv* env) {
        std::lock_guard lock(mLock);
        if (mGone) return;
        mGone = true;
        env->DeleteGlobalRef(mReader);
        mReader = nullptr;
    }

    int format() const {
        std::lock_guard lock(mLock);
        return mFormat;
    }

private:
    static Queue* self(ANativeWindow* w) { return static_cast<Queue*>(static_cast<Surface*>(getSelf(w))); }

    mutable std::mutex mLock;
    int mWidth, mHeight;
    const int mFormat, mMost;
    const bool mTexture;
    Buffer* mLast = nullptr;
    jobject mReader;  // global, of the WeakReference
    std::vector<std::unique_ptr<Buffer>> mAll;  // they live as long as the queue: an image may still read one after close()
    std::vector<Buffer*> mFree;
    std::deque<Buffer*> mReady;
    ANativeWindowBuffer* mLocked = nullptr;
    int64_t mStamp = NATIVE_WINDOW_TIMESTAMP_AUTO;
    int mTaken = 0;
    bool mGone = false;
};

const void* const kJavaOwns = &kReaderWindow;

jlong field(JNIEnv* env, jobject of, const char* name) {
    jclass type = env->GetObjectClass(of);
    const jlong value = env->GetLongField(of, env->GetFieldID(type, name, "J"));
    env->DeleteLocalRef(type);
    return value;
}

void setField(JNIEnv* env, jobject of, const char* name, const char* signature, jlong value) {
    jclass type = env->GetObjectClass(of);
    jfieldID id = env->GetFieldID(type, name, signature);
    if (signature[0] == 'J') env->SetLongField(of, id, value);
    else env->SetIntField(of, id, static_cast<jint>(value));
    env->DeleteLocalRef(type);
}

// The reader's Queue is kept by its Surface's address, in ImageReader.mNativeContext
Queue* queueOf(JNIEnv* env, jobject reader) { return reinterpret_cast<Queue*>(field(env, reader, "mNativeContext")); }
Buffer* bufferOf(JNIEnv* env, jobject image) {
    Buffer* buffer = reinterpret_cast<Buffer*>(field(env, image, "mNativeBuffer"));
    if (buffer == nullptr) toss(env, "java/lang/IllegalStateException", "Image is already closed");
    return buffer;
}

jobject surfaceOf(JNIEnv* env, Surface* window) {
    jclass type = env->FindClass("android/view/Surface");
    window->incStrong(kJavaOwns);  // Surface.release() takes it back
    return env->NewObject(type, env->GetMethodID(type, "<init>", "(J)V"), reinterpret_cast<jlong>(window));
}

/** The planes of a buffer as objects of the image's own class of planes, whose ByteBuffers are the buffer's memory. */
jobjectArray makePlanes(JNIEnv* env, jobject image, const char* owner, const char* type, ANativeWindowBuffer* buffer) {
    const std::vector<Plane> planes = planesOf(buffer->format, buffer->width, buffer->height);
    jclass made = env->FindClass(type);
    const std::string signature = std::string("(L") + owner + ";IILjava/nio/ByteBuffer;)V";
    jmethodID init = env->GetMethodID(made, "<init>", signature.c_str());
    jobjectArray all = env->NewObjectArray(planes.size(), made, nullptr);
    for (size_t i = 0; i < planes.size() && !env->ExceptionCheck(); i++) {
        jobject bytes = env->NewDirectByteBuffer(static_cast<uint8_t*>(buffer->reserved[0]) + planes[i].from, planes[i].length);
        jobject plane = env->NewObject(made, init, image, planes[i].rowStride, planes[i].pixelStride, bytes);
        env->SetObjectArrayElement(all, i, plane);
        env->DeleteLocalRef(plane);
        env->DeleteLocalRef(bytes);
    }
    return all;
}

void registerReader(JNIEnv* env) {
    static const JNINativeMethod reader[] = {
        NATIVE("nativeClassInit", "()V", (JNIEnv*, jclass) {}),
        NATIVE("nativeInit", "(Ljava/lang/Object;IIIJII)V", (JNIEnv* env, jobject thiz, jobject weak, jint width, jint height, jint most, jlong, jint format, jint) {
            Queue* queue = new Queue(env, weak, width, height, format, most);
            queue->incStrong(kJavaOwns);
            setField(env, thiz, "mNativeContext", "J", reinterpret_cast<jlong>(queue));
        }),
        NATIVE("nativeGetSurface", "()Landroid/view/Surface;", (JNIEnv* env, jobject thiz) -> jobject {
            Queue* queue = queueOf(env, thiz);
            return queue == nullptr ? nullptr : surfaceOf(env, queue);
        }),
        NATIVE("nativeClose", "()V", (JNIEnv* env, jobject thiz) {
            if (Queue* queue = queueOf(env, thiz)) {
                setField(env, thiz, "mNativeContext", "J", 0);
                queue->abandon(env);
                queue->decStrong(kJavaOwns);
            }
        }),
        NATIVE("nativeImageSetup", "(Landroid/media/Image;)I", (JNIEnv* env, jobject thiz, jobject image) -> jint {
            Queue* queue = queueOf(env, thiz);
            if (queue == nullptr) return 1;
            int status = 1;
            if (Buffer* buffer = queue->acquire(&status)) {
                queue->incStrong(kJavaOwns);  // the image reads the queue's memory
                setField(env, image, "mNativeBuffer", "J", reinterpret_cast<jlong>(buffer));
                setField(env, image, "mTimestamp", "J", buffer->time);
                setField(env, image, "mTransform", "I", 0);
                setField(env, image, "mScalingMode", "I", 0);
            }
            return status;
        }),
        NATIVE("nativeReleaseImage", "(Landroid/media/Image;)V", (JNIEnv* env, jobject thiz, jobject image) {
            Buffer* buffer = reinterpret_cast<Buffer*>(field(env, image, "mNativeBuffer"));
            Queue* queue = queueOf(env, thiz);
            if (buffer == nullptr || queue == nullptr) return;
            setField(env, image, "mNativeBuffer", "J", 0);
            queue->release(buffer);
            queue->decStrong(kJavaOwns);
        }),
        NATIVE("nativeDiscardFreeBuffers", "()V", (JNIEnv*, jobject) {}),
        NATIVE("nativeDetachImage", "(Landroid/media/Image;Z)I", (JNIEnv* env, jobject, jobject, jboolean) -> jint {
            toss(env, "java/lang/UnsupportedOperationException", "this phone cannot detach images");
            return -1;
        }),
    };
    add(env, "android/media/ImageReader", reader);
    static const JNINativeMethod image[] = {
        NATIVE("nativeCreatePlanes", "(IIJ)[Landroid/media/ImageReader$SurfaceImage$SurfacePlane;", (JNIEnv* env, jobject thiz, jint, jint, jlong) -> jobjectArray {
            Buffer* buffer = bufferOf(env, thiz);
            return buffer == nullptr ? nullptr
                : makePlanes(env, thiz, "android/media/ImageReader$SurfaceImage", "android/media/ImageReader$SurfaceImage$SurfacePlane", &buffer->window);
        }),
        NATIVE("nativeGetWidth", "()I", (JNIEnv* env, jobject thiz) -> jint {
            Buffer* buffer = bufferOf(env, thiz);
            return buffer == nullptr ? 0 : buffer->window.width;
        }),
        NATIVE("nativeGetHeight", "()I", (JNIEnv* env, jobject thiz) -> jint {
            Buffer* buffer = bufferOf(env, thiz);
            return buffer == nullptr ? 0 : buffer->window.height;
        }),
        NATIVE("nativeGetFormat", "(I)I", (JNIEnv*, jobject, jint ofReader) -> jint { return ofReader; }),
        NATIVE("nativeGetFenceFd", "()I", (JNIEnv*, jobject) -> jint { return -1; }),
        NATIVE("nativeGetHardwareBuffer", "()Landroid/hardware/HardwareBuffer;", (JNIEnv*, jobject) -> jobject { return nullptr; }),
    };
    add(env, "android/media/ImageReader$SurfaceImage", image);
}

// A writer is a producer of any Surface: the window of a layer or a reader's queue
struct Writer {
    sp<Surface> surface;
};

ANativeWindow* windowOf(const Writer* w) { return w->surface.get(); }
ANativeWindowBuffer* writtenBy(JNIEnv* env, jobject image) {
    ANativeWindowBuffer* buffer = reinterpret_cast<ANativeWindowBuffer*>(field(env, image, "mNativeBuffer"));
    if (buffer == nullptr) toss(env, "java/lang/IllegalStateException", "Image is already closed");
    return buffer;
}

Surface* nativeSurface(JNIEnv* env, jobject surface) {
    return surface == nullptr ? nullptr : reinterpret_cast<Surface*>(field(env, surface, "mNativeObject"));
}

void registerWriter(JNIEnv* env) {
    static const JNINativeMethod writer[] = {
        NATIVE("nativeClassInit", "()V", (JNIEnv*, jclass) {}),
        NATIVE("nativeInit", "(Ljava/lang/Object;Landroid/view/Surface;IIIZIIJ)J",
               (JNIEnv* env, jobject, jobject, jobject surface, jint, jint width, jint height, jboolean, jint, jint, jlong) -> jlong {
            Surface* to = nativeSurface(env, surface);
            if (to == nullptr) {
                toss(env, "java/lang/IllegalArgumentException", "the Surface is released");
                return 0;
            }
            ANativeWindow* window = to;
            if (width > 0 && height > 0) window->perform(window, NATIVE_WINDOW_SET_BUFFERS_USER_DIMENSIONS, width, height);
            return reinterpret_cast<jlong>(new Writer{sp<Surface>::fromExisting(to)});
        }),
        NATIVE("nativeClose", "(J)V", (JNIEnv*, jobject, jlong w) { delete reinterpret_cast<Writer*>(w); }),
        NATIVE("nativeDequeueInputImage", "(JLandroid/media/Image;)V", (JNIEnv* env, jobject, jlong w, jobject image) {
            ANativeWindow* window = windowOf(reinterpret_cast<Writer*>(w));
            ANativeWindowBuffer* buffer = nullptr;
            int fence = -1;
            if (window->dequeueBuffer(window, &buffer, &fence) != 0) {
                toss(env, "java/lang/IllegalStateException", "the Surface takes no more images");
                return;
            }
            setField(env, image, "mNativeBuffer", "J", reinterpret_cast<jlong>(buffer));
        }),
        NATIVE("nativeQueueInputImage", "(JLandroid/media/Image;JIIIIIII)V",
               (JNIEnv* env, jobject, jlong w, jobject image, jlong time, jint, jint, jint, jint, jint, jint, jint) {
            ANativeWindowBuffer* buffer = writtenBy(env, image);
            if (buffer == nullptr) return;
            ANativeWindow* window = windowOf(reinterpret_cast<Writer*>(w));
            // the Java side's "no time given"
            window->perform(window, NATIVE_WINDOW_SET_BUFFERS_TIMESTAMP, time == INT64_MIN ? static_cast<int64_t>(NATIVE_WINDOW_TIMESTAMP_AUTO) : time);
            setField(env, image, "mNativeBuffer", "J", 0);
            if (window->queueBuffer(window, buffer, -1) != 0) toss(env, "java/lang/IllegalStateException", "the Surface is gone");
        }),
        NATIVE("nativeAttachAndQueueImage", "(JJIJIIIIIII)I",
               (JNIEnv* env, jobject, jlong, jlong, jint, jlong, jint, jint, jint, jint, jint, jint, jint) -> jint {
            toss(env, "java/lang/UnsupportedOperationException", "this phone cannot move an image of an ImageReader into an ImageWriter");
            return -1;
        }),
        NATIVE("cancelImage", "(JLandroid/media/Image;)V", (JNIEnv* env, jobject, jlong w, jobject image) {
            ANativeWindowBuffer* buffer = reinterpret_cast<ANativeWindowBuffer*>(field(env, image, "mNativeBuffer"));
            if (buffer == nullptr) return;
            ANativeWindow* window = windowOf(reinterpret_cast<Writer*>(w));
            setField(env, image, "mNativeBuffer", "J", 0);
            window->cancelBuffer(window, buffer, -1);
        }),
    };
    add(env, "android/media/ImageWriter", writer);
    static const JNINativeMethod image[] = {
        NATIVE("nativeCreatePlanes", "(II)[Landroid/media/ImageWriter$WriterSurfaceImage$SurfacePlane;", (JNIEnv* env, jobject thiz, jint, jint) -> jobjectArray {
            ANativeWindowBuffer* buffer = writtenBy(env, thiz);
            return buffer == nullptr ? nullptr
                : makePlanes(env, thiz, "android/media/ImageWriter$WriterSurfaceImage", "android/media/ImageWriter$WriterSurfaceImage$SurfacePlane", buffer);
        }),
        NATIVE("nativeGetWidth", "()I", (JNIEnv* env, jobject thiz) -> jint {
            ANativeWindowBuffer* buffer = writtenBy(env, thiz);
            return buffer == nullptr ? 0 : buffer->width;
        }),
        NATIVE("nativeGetHeight", "()I", (JNIEnv* env, jobject thiz) -> jint {
            ANativeWindowBuffer* buffer = writtenBy(env, thiz);
            return buffer == nullptr ? 0 : buffer->height;
        }),
        NATIVE("nativeGetFormat", "(I)I", (JNIEnv* env, jobject thiz, jint) -> jint {
            ANativeWindowBuffer* buffer = writtenBy(env, thiz);
            return buffer == nullptr ? 0 : buffer->format;
        }),
        NATIVE("nativeGetHardwareBuffer", "()Landroid/hardware/HardwareBuffer;", (JNIEnv*, jobject) -> jobject { return nullptr; }),
        NATIVE("nativeSetFenceFd", "(I)V", (JNIEnv*, jobject, jint) {}),
    };
    add(env, "android/media/ImageWriter$WriterSurfaceImage", image);
}

/** What android.hardware.camera2.utils.SurfaceUtils asks about a Surface, which ImageWriter does too. */
void registerSurfaceQueries(JNIEnv* env) {
    static const JNINativeMethod utils[] = {
        NATIVE("nativeDetectSurfaceType", "(Landroid/view/Surface;)I", (JNIEnv* env, jclass, jobject surface) -> jint {
            Surface* s = nativeSurface(env, surface);
            int value = 0;
            return s != nullptr && s->query(NATIVE_WINDOW_FORMAT, &value) == 0 ? value : -ENODEV;
        }),
    };
    add(env, "android/hardware/camera2/utils/SurfaceUtils", utils);
    // A phone without a camera still asks which settings its maker added: none. CapDroid's camera registers its own.
    static const JNINativeMethod metadata[] = {
        NATIVE("nativeSetupGlobalVendorTagDescriptor", "()I", (JNIEnv*, jclass) -> jint { return 0; }),
    };
    add(env, "android/hardware/camera2/impl/CameraMetadataNative", metadata);
    // and the same of the older camera
    static const JNINativeMethod older[] = {
        NATIVE("_getNumberOfCameras", "(Landroid/os/Parcel;I)I", (JNIEnv*, jclass, jobject, jint) -> jint { return 0; }),
    };
    add(env, "android/hardware/Camera", older);
}

}  // namespace

// ---- SurfaceTexture and TextureView ------------------------------------------------------------------------------------------------

/** What SurfaceTexture.mSurfaceTexture points to: its window, and the picture that the app has latched. */
class Texture : public CapdroidTexture {
public:
    explicit Texture(const sp<Queue>& queue) : queue(queue) {}
    ~Texture() override { queue->abandon(environment()); }

    void updateTexImage() override {
        std::lock_guard lock(mLock);
        // the newest one: the older ones are given back unseen
        while (true) {
            if (mCurrent != nullptr && queue->waiting()) {
                queue->release(mCurrent);
                mCurrent = nullptr;
            }
            int status;
            Buffer* next = mCurrent == nullptr ? queue->acquire(&status) : nullptr;
            if (next == nullptr) break;
            mCurrent = next;
        }
    }

    bool picture(std::vector<uint8_t>& to, int* width, int* height) override {
        std::lock_guard lock(mLock);
        return mCurrent != nullptr && Queue::convert(*mCurrent, to, width, height);
    }

    int64_t time() {
        std::lock_guard lock(mLock);
        return mCurrent == nullptr ? 0 : mCurrent->time;
    }

    void letGo() {
        std::lock_guard lock(mLock);
        if (mCurrent != nullptr) queue->release(mCurrent);
        mCurrent = nullptr;
    }

    const sp<Queue> queue;

private:
    std::mutex mLock;
    Buffer* mCurrent = nullptr;
};

jlong longOf(JNIEnv* env, jobject thiz, const char* name) {
    jclass type = env->GetObjectClass(thiz);
    const jlong value = env->GetLongField(thiz, env->GetFieldID(type, name, "J"));
    env->DeleteLocalRef(type);
    return value;
}

void setLong(JNIEnv* env, jobject thiz, const char* name, const void* value) {
    jclass type = env->GetObjectClass(thiz);
    env->SetLongField(thiz, env->GetFieldID(type, name, "J"), reinterpret_cast<jlong>(value));
    env->DeleteLocalRef(type);
}

Texture* textureOf(JNIEnv* env, jobject thiz) {
    return static_cast<Texture*>(reinterpret_cast<CapdroidTexture*>(longOf(env, thiz, "mSurfaceTexture")));
}

#define TEXTURE(...) \
    Texture* t = textureOf(env, thiz); \
    if (t == nullptr) { \
        toss(env, "java/lang/IllegalStateException", "the SurfaceTexture is gone"); \
        return __VA_ARGS__; \
    }

void registerTextures(JNIEnv* env) {
    static const JNINativeMethod texture[] = {
        NATIVE("nativeInit", "(ZIZLjava/lang/ref/WeakReference;)V", (JNIEnv* env, jobject thiz, jboolean, jint, jboolean, jobject weak) {
            const sp<Queue> queue = new Queue(env, weak, 1, 1, 1, 1, true);
            Texture* made = new Texture(queue);
            made->incStrong(nullptr);
            queue->incStrong(nullptr);
            setLong(env, thiz, "mSurfaceTexture", static_cast<CapdroidTexture*>(made));
            setLong(env, thiz, "mProducer", static_cast<Surface*>(queue.get()));
        }),
        NATIVE("nativeFinalize", "()V", (JNIEnv* env, jobject thiz) {
            Texture* t = textureOf(env, thiz);
            if (t == nullptr) return;
            static_cast<Surface*>(t->queue.get())->decStrong(nullptr);
            setLong(env, thiz, "mSurfaceTexture", nullptr);
            setLong(env, thiz, "mProducer", nullptr);
            t->decStrong(nullptr);
        }),
        NATIVE("nativeSetDefaultBufferSize", "(II)V", (JNIEnv* env, jobject thiz, jint width, jint height) {
            TEXTURE();
            t->queue->setDefaultSize(width, height);
        }),
        NATIVE("nativeUpdateTexImage", "()V", (JNIEnv* env, jobject thiz) {
            TEXTURE();
            t->updateTexImage();
        }),
        NATIVE("nativeReleaseTexImage", "()V", (JNIEnv* env, jobject thiz) {
            TEXTURE();
            t->letGo();
        }),
        NATIVE("nativeDetachFromGLContext", "()I", (JNIEnv*, jobject) -> jint { return 0; }),
        NATIVE("nativeAttachToGLContext", "(I)I", (JNIEnv*, jobject, jint) -> jint { return 0; }),
        NATIVE("nativeGetTransformMatrix", "([F)V", (JNIEnv* env, jobject, jfloatArray to) {
            const float flipped[16] = {1, 0, 0, 0, 0, -1, 0, 0, 0, 0, 1, 0, 0, 1, 0, 1};  // of a buffer that is not turned, as GL reads it
            env->SetFloatArrayRegion(to, 0, 16, flipped);
        }),
        NATIVE("nativeGetTimestamp", "()J", (JNIEnv* env, jobject thiz) -> jlong {
            TEXTURE(0);
            return t->time();
        }),
        NATIVE("nativeGetDataSpace", "()I", (JNIEnv*, jobject) -> jint { return 0; }),
        NATIVE("nativeRelease", "()V", (JNIEnv* env, jobject thiz) {
            TEXTURE();
            t->queue->abandon(env);
        }),
        NATIVE("nativeIsReleased", "()Z", (JNIEnv* env, jobject thiz) -> jboolean {
            Texture* t = textureOf(env, thiz);
            return t == nullptr || t->queue->gone();
        }),
    };
    add(env, "android/graphics/SurfaceTexture", texture);

    static const JNINativeMethod view[] = {
        NATIVE("nCreateNativeWindow", "(Landroid/graphics/SurfaceTexture;)V", (JNIEnv* env, jobject thiz, jobject surface) {
            auto* window = reinterpret_cast<Surface*>(longOf(env, surface, "mProducer"));
            window->incStrong(thiz);
            setLong(env, thiz, "mNativeWindow", static_cast<ANativeWindow*>(window));
        }),
        NATIVE("nDestroyNativeWindow", "()V", (JNIEnv* env, jobject thiz) {
            auto* window = reinterpret_cast<ANativeWindow*>(longOf(env, thiz, "mNativeWindow"));
            if (window == nullptr) return;
            static_cast<Surface*>(window)->decStrong(thiz);
            setLong(env, thiz, "mNativeWindow", nullptr);
        }),
        NATIVE("nLockCanvas", "(JLandroid/graphics/Canvas;Landroid/graphics/Rect;)Z",
               (JNIEnv* env, jobject, jlong of, jobject canvasObject, jobject dirty) -> jboolean {
            if (of == 0) return false;
            auto* window = reinterpret_cast<ANativeWindow*>(of);
            ANativeWindow_Buffer buffer;
            ARect rect = {0, 0, 0x3fff, 0x3fff};
            if (window->perform(window, NATIVE_WINDOW_LOCK, &buffer, &rect) != 0) return false;
            android::graphics::Canvas canvas(env, canvasObject);
            canvas.setBuffer(&buffer, ADATASPACE_SRGB);
            canvas.clipRect({rect.left, rect.top, rect.right, rect.bottom});
            if (dirty != nullptr) {
                jclass type = env->GetObjectClass(dirty);
                env->CallVoidMethod(dirty, env->GetMethodID(type, "set", "(IIII)V"), rect.left, rect.top, rect.right, rect.bottom);
            }
            return true;
        }),
        NATIVE("nUnlockCanvasAndPost", "(JLandroid/graphics/Canvas;)V", (JNIEnv* env, jobject, jlong of, jobject canvasObject) {
            android::graphics::Canvas(env, canvasObject).setBuffer(nullptr, ADATASPACE_UNKNOWN);
            auto* window = reinterpret_cast<ANativeWindow*>(of);
            if (window != nullptr) window->perform(window, NATIVE_WINDOW_UNLOCK_AND_POST);
        }),
    };
    add(env, "android/view/TextureView", view);
}

void registerImages(JNIEnv* env) {
    registerTextures(env);
    registerReader(env);
    registerWriter(env);
    registerSurfaceQueries(env);
}

}  // namespace capmedia
