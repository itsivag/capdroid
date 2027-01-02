// The native half of android.view.Surface, SurfaceControl, SurfaceSession and android.graphics.BLASTBufferQueue. On a phone they
// talk to SurfaceFlinger; here they fill the scene of crates/surface, which lives in the same process.
#include <android-base/logging.h>
#include <android/graphics/canvas.h>
#include <capdroid_frames.h>
#include <capdroid_shared_frame.h>
#include <utils/Timers.h>
#include <gui/Surface.h>
#include <nativehelper/JNIHelp.h>
#include <nativehelper/ScopedLocalRef.h>
#include <nativehelper/ScopedUtfChars.h>

#include <condition_variable>
#include <functional>
#include <memory>
#include <mutex>
#include <set>
#include <string>
#include <thread>
#include <vector>

extern "C" {
struct CapTransaction;
struct CapWindow;
int32_t cap_layer_new(const char* name, int32_t parent);
void cap_layer_hold(int32_t);
void cap_layer_release(int32_t);
CapTransaction* cap_transaction_new();
void cap_transaction_free(CapTransaction*);
void cap_transaction_set(CapTransaction*, int32_t layer, uint32_t what, float, float, float, float);
void cap_transaction_order(CapTransaction*, int32_t layer, uint32_t what, int32_t other, int32_t order);
void cap_transaction_merge(CapTransaction* into, CapTransaction* from);
bool cap_transaction_empty(const CapTransaction*);
void cap_transaction_apply(CapTransaction*);
CapWindow* cap_window_new(int32_t layer, int32_t width, int32_t height);
void cap_window_free(CapWindow*);
void cap_window_set(CapWindow*, int32_t layer, int32_t width, int32_t height);
void* cap_window_pixels(CapWindow*, int32_t* width, int32_t* height);
void* cap_window_begin(CapWindow*, int32_t* width, int32_t* height, bool* continues);
void cap_window_keep(CapWindow*, int32_t left, int32_t top, int32_t right, int32_t bottom);
const void* cap_window_last(CapWindow*, int32_t* width, int32_t* height);
uint64_t cap_window_post(CapWindow*, bool in_turn, bool alone);
uint64_t cap_window_show(CapWindow*, const void* pixels, int32_t width, int32_t height, int32_t row_bytes, bool bottom_up, void (*done)(void*), void* owner,
                         bool in_turn, bool alone);
float cap_screen_rate_now();
}

namespace capdroid {
using namespace android;

// The places of crates/surface's Change
enum { kPosition = 0, kScale = 1, kOrder = 2, kRelative = 3, kAlpha = 4, kShown = 5, kCrop = 6, kColor = 7, kOpaque = 8, kParent = 9 };

static JavaVM* vm;

static struct {
    jclass surface, transaction, stats;
    jfieldID surfaceObject, surfaceLock, left, top, right, bottom;
    jmethodID newSurface, newTransaction, newStats, accept, run, committed;
} java;

static JNIEnv* environment() {
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        JavaVMAttachArgs args = {JNI_VERSION_1_6, "capdroid surfaces", nullptr};
        vm->AttachCurrentThreadAsDaemon(&env, &args);
    }
    return env;
}

static void report(JNIEnv* env) {
    if (env->ExceptionCheck()) {
        env->ExceptionDescribe();
        env->ExceptionClear();
    }
}

// Tells Java what SurfaceFlinger would have told it, on a thread of its own, one after the other.
class Messenger {
public:
    static void post(std::function<void(JNIEnv*)> what) {
        static Messenger* one = new Messenger;
        std::lock_guard lock(one->mLock);
        one->mWaiting.push_back(std::move(what));
        one->mSome.notify_one();
    }

private:
    Messenger() { std::thread([this] { run(); }).detach(); }

    void run() {
        JNIEnv* env = environment();
        while (true) {
            std::vector<std::function<void(JNIEnv*)>> now;
            {
                std::unique_lock lock(mLock);
                mSome.wait(lock, [this] { return !mWaiting.empty(); });
                now.swap(mWaiting);
            }
            for (auto& one : now) {
                env->PushLocalFrame(16);
                one(env);
                report(env);
                env->PopLocalFrame(nullptr);
            }
        }
    }

    std::mutex mLock;
    std::condition_variable mSome;
    std::vector<std::function<void(JNIEnv*)>> mWaiting;
};

struct Layer {
    int32_t id;
    int32_t width, height;
    std::string name;
};

struct Transaction {
    CapTransaction* changes = cap_transaction_new();
    std::vector<jobject> committed, completed;  // global references

    ~Transaction() { cap_transaction_free(changes); }

    bool empty() const { return cap_transaction_empty(changes) && committed.empty() && completed.empty(); }

    void merge(Transaction* other) {
        cap_transaction_merge(changes, other->changes);
        committed.insert(committed.end(), other->committed.begin(), other->committed.end());
        completed.insert(completed.end(), other->completed.begin(), other->completed.end());
        other->committed.clear();
        other->completed.clear();
    }

    void apply() {
        cap_transaction_apply(changes);
        for (jobject listener : committed) {
            Messenger::post([listener](JNIEnv* env) {
                env->CallVoidMethod(listener, java.committed);
                env->DeleteGlobalRef(listener);
            });
        }
        for (jobject listener : completed) {
            Messenger::post([listener](JNIEnv* env) {
                jobject stats = env->NewObject(java.stats, java.newStats, static_cast<jlong>(systemTime()), jlong{0});
                report(env);
                env->CallVoidMethod(listener, java.accept, stats);
                env->DeleteGlobalRef(listener);
            });
        }
        committed.clear();
        completed.clear();
    }
};

// A layer's drawing surface. Whoever draws gets a buffer that has the last frame, or only what they do not draw again (CAPDROID_WINDOW_KEEP).
class Window : public Surface {
public:
    Window(int32_t layer, int32_t width, int32_t height)
          : Surface(nullptr), mLayer(layer), mWidth(width), mHeight(height), mWindow(cap_window_new(layer, width, height)) {
        cap_layer_hold(layer);
        ANativeWindow::queueBuffer = [](ANativeWindow* w, ANativeWindowBuffer* b, int fence) { return self(w)->queueBuffer(b, fence); };
        ANativeWindow::cancelBuffer = [](ANativeWindow*, ANativeWindowBuffer*, int) { return 0; };
        ANativeWindow::setSwapInterval = [](ANativeWindow*, int) { return 0; };
        mBuffer.common.incRef = [](android_native_base_t*) {};
        mBuffer.common.decRef = [](android_native_base_t*) {};
    }

    void set(int32_t layer, int32_t width, int32_t height) {
        std::lock_guard lock(mLock);
        if (layer != mLayer) {
            cap_layer_hold(layer);
            cap_layer_release(mLayer);
        }
        mLayer = layer;
        if (width > 0 && height > 0) {
            mWidth = width;
            mHeight = height;
        }
    }

    bool on(int32_t layer) {
        std::lock_guard lock(mLock);
        return mLayer == layer;
    }

    uint64_t frames() {
        std::lock_guard lock(mLock);
        return mFrames;
    }

    /** Adds changes that are applied together with the next frame, or with frame number `frame`. */
    void withNext(Transaction* t, uint64_t frame) {
        std::unique_lock lock(mLock);
        if (frame != 0 && frame <= mFrames) {
            lock.unlock();
            t->apply();
            return;
        }
        mNext.merge(t);
    }

    void applyPending() {
        std::lock_guard lock(mLock);
        mNext.apply();
    }

    void takePending(Transaction* to) {
        std::lock_guard lock(mLock);
        to->merge(&mNext);
    }

    /** The next frame, or every one from now on, is told to `consumer`, a global reference or null. */
    bool sync(JNIEnv* env, jobject consumer, bool once) {
        std::lock_guard lock(mLock);
        if (mSync != nullptr && consumer != nullptr) {
            return false;
        }
        if (mSync != nullptr) {
            env->DeleteGlobalRef(mSync);
        }
        mSync = consumer;
        mSyncOnce = once;
        return true;
    }

    int dequeueBuffer(ANativeWindowBuffer** buffer, int* fence) override {
        std::lock_guard lock(mLock);
        cap_window_set(mWindow, mLayer, mWidth, mHeight);
        *buffer = give(cap_window_pixels(mWindow, &mBuffer.width, &mBuffer.height));
        if (fence != nullptr) {
            *fence = -1;
        }
        return OK;
    }

    int queueBuffer(ANativeWindowBuffer*, int) override { return post(nullptr); }

    /** Shows `frame`, or what was drawn into the buffer if that is null. */
    int post(const CapdroidFrame* frame) {
        jobject consumer = nullptr;
        std::unique_ptr<Transaction> shown;
        {
            std::lock_guard lock(mLock);
            const bool alone = mSync == nullptr && mNext.empty();
            if (frame != nullptr) {
                cap_window_set(mWindow, mLayer, mWidth, mHeight);
                mFrames = cap_window_show(mWindow, frame->pixels, frame->width, frame->height, frame->rowBytes, frame->bottomUp, frame->done, frame->owner, !mTimed, alone);
            } else {
                mFrames = cap_window_post(mWindow, !mTimed, alone);
            }
            if (mSync != nullptr) {
                consumer = mSync;
                shown = std::make_unique<Transaction>();
                shown->merge(&mNext);
                if (mSyncOnce) {
                    mSync = nullptr;
                }
            } else {
                mNext.apply();
            }
        }
        if (consumer != nullptr) {
            JNIEnv* env = environment();
            ScopedLocalRef<jobject> t(env, env->NewObject(java.transaction, java.newTransaction, reinterpret_cast<jlong>(shown.release())));
            env->CallVoidMethod(consumer, java.accept, t.get());
            report(env);
            if (mSyncOnce) {
                env->DeleteGlobalRef(consumer);
            }
        }
        return OK;
    }

    int query(int what, int* value) const override {
        std::lock_guard lock(mLock);
        switch (what) {
            case NATIVE_WINDOW_WIDTH:
            case NATIVE_WINDOW_DEFAULT_WIDTH: *value = mWidth; break;
            case NATIVE_WINDOW_HEIGHT:
            case NATIVE_WINDOW_DEFAULT_HEIGHT: *value = mHeight; break;
            case NATIVE_WINDOW_FORMAT:
            case NATIVE_WINDOW_IS_VALID:
            case NATIVE_WINDOW_QUEUES_TO_WINDOW_COMPOSER:
            case NATIVE_WINDOW_CONCRETE_TYPE:
            case NATIVE_WINDOW_LAYER_COUNT:
            case NATIVE_WINDOW_MIN_UNDEQUEUED_BUFFERS: *value = 1; break;
            case NATIVE_WINDOW_MAX_BUFFER_COUNT: *value = 3; break;
            default: *value = 0;
        }
        return OK;
    }

    int perform(int operation, va_list args) override {
        switch (operation) {
            case NATIVE_WINDOW_GET_LAST_DEQUEUE_START:
            case NATIVE_WINDOW_GET_LAST_DEQUEUE_DURATION:
            case NATIVE_WINDOW_GET_LAST_QUEUE_DURATION: *va_arg(args, int64_t*) = 0; break;
            case NATIVE_WINDOW_GET_NEXT_FRAME_ID: *va_arg(args, uint64_t*) = frames() + 1; break;
            case NATIVE_WINDOW_SET_BUFFERS_DIMENSIONS:
            case NATIVE_WINDOW_SET_BUFFERS_USER_DIMENSIONS: {
                const int width = va_arg(args, int), height = va_arg(args, int);
                size(width, height);
                break;
            }
            case NATIVE_WINDOW_SET_BUFFERS_GEOMETRY: {
                const int width = va_arg(args, int), height = va_arg(args, int);
                size(width, height);
                break;
            }
            case CAPDROID_WINDOW_READ: {
                const CapdroidRead read = va_arg(args, CapdroidRead);
                void* to = va_arg(args, void*);
                std::lock_guard lock(mLock);
                if (mFrames == 0) return -ENODATA;
                int width, height;
                const void* pixels = cap_window_last(mWindow, &width, &height);
                read(to, pixels, width, height, width * 4);
                break;
            }
            case CAPDROID_WINDOW_BEGIN: {
                ANativeWindowBuffer** buffer = va_arg(args, ANativeWindowBuffer**);
                *buffer = begin(va_arg(args, bool*));
                break;
            }
            case CAPDROID_WINDOW_KEEP: {
                const int left = va_arg(args, int), top = va_arg(args, int), right = va_arg(args, int), bottom = va_arg(args, int);
                std::lock_guard lock(mLock);
                cap_window_keep(mWindow, left, top, right, bottom);
                break;
            }
            case CAPDROID_WINDOW_SHOW: {
                CapdroidFrame* frame = va_arg(args, CapdroidFrame*);
                frame->taken = true;
                return post(frame);
            }
            // Who says when a picture is due plays a video: a newer picture takes the place of one that nobody has seen
            case NATIVE_WINDOW_SET_BUFFERS_TIMESTAMP: {
                std::lock_guard lock(mLock);
                mTimed = true;
                break;
            }
            case NATIVE_WINDOW_LOCK: return lock(va_arg(args, ANativeWindow_Buffer*), va_arg(args, ARect*));
            case NATIVE_WINDOW_UNLOCK_AND_POST: return unlockAndPost();
            case NATIVE_WINDOW_GET_REFRESH_CYCLE_DURATION: *va_arg(args, int64_t*) = static_cast<int64_t>(1e9f / cap_screen_rate_now()); break;
        }
        return OK;
    }

    int lock(ANativeWindow_Buffer* out, ARect* dirty) override {
        ANativeWindowBuffer* buffer;
        bool continues = true;
        // Who does not say what is drawn finds all of the last frame
        if (dirty != nullptr) {
            buffer = begin(&continues);
        } else {
            dequeueBuffer(&buffer, nullptr);
        }
        *out = {.width = buffer->width, .height = buffer->height, .stride = buffer->stride, .format = buffer->format, .bits = buffer->reserved[0]};
        const ARect all = {0, 0, buffer->width, buffer->height};
        // The buffer keeps its content, except when its size has changed
        if (dirty != nullptr && (!continues || mLocked.right != all.right || mLocked.bottom != all.bottom || dirty->left >= dirty->right)) {
            *dirty = all;
        } else if (dirty != nullptr) {
            *dirty = {std::max(dirty->left, 0), std::max(dirty->top, 0), std::min(dirty->right, all.right), std::min(dirty->bottom, all.bottom)};
        }
        if (dirty != nullptr) {
            std::lock_guard lock(mLock);
            cap_window_keep(mWindow, dirty->left, dirty->top, dirty->right, dirty->bottom);
        }
        mLocked = all;
        return OK;
    }

    int unlockAndPost() override { return queueBuffer(&mBuffer, -1); }

protected:
    ~Window() override {
        if (mSync != nullptr) {
            environment()->DeleteGlobalRef(mSync);
        }
        cap_window_free(mWindow);
        cap_layer_release(mLayer);
    }

private:
    static Window* self(ANativeWindow* w) { return static_cast<Window*>(static_cast<Surface*>(getSelf(w))); }

    ANativeWindowBuffer* give(void* pixels) {
        mBuffer.reserved[0] = pixels;
        mBuffer.stride = mBuffer.width;
        mBuffer.format = 1;  // RGBA_8888
        return &mBuffer;
    }

    ANativeWindowBuffer* begin(bool* continues) {
        std::lock_guard lock(mLock);
        cap_window_set(mWindow, mLayer, mWidth, mHeight);
        return give(cap_window_begin(mWindow, &mBuffer.width, &mBuffer.height, continues));
    }

    void size(int width, int height) {
        std::lock_guard lock(mLock);
        if (width > 0 && height > 0) {
            mWidth = width;
            mHeight = height;
        }
    }

    mutable std::mutex mLock;
    int32_t mLayer, mWidth, mHeight;
    CapWindow* mWindow;
    ANativeWindowBuffer mBuffer;
    ARect mLocked = {0, 0, 0, 0};
    Transaction mNext;
    uint64_t mFrames = 0;
    bool mTimed = false;
    jobject mSync = nullptr;
    bool mSyncOnce = true;
};

static Layer* layer(jlong p) { return reinterpret_cast<Layer*>(p); }
static Transaction* transaction(jlong p) { return reinterpret_cast<Transaction*>(p); }
static Window* window(jlong p) { return static_cast<Window*>(reinterpret_cast<Surface*>(p)); }
// For hwui, which hands over what has to go along with a frame: SurfaceView shows and places its layer so
extern "C" __attribute__((visibility("default"))) void capdroid_apply_transaction(jlong t) { transaction(t)->apply(); }
static void set(jlong t, jlong of, uint32_t what, float a = 0, float b = 0, float c = 0, float d = 0) {
    if (of != 0) {
        cap_transaction_set(transaction(t)->changes, layer(of)->id, what, a, b, c, d);
    }
}
static const void* const kJavaOwns = &vm;

/** A Java Surface may also be an ImageReader's (libandroid_runtime), which is a Surface but not a window of a layer. */
static bool isWindow(Surface* s) {
    int kind = 0;
    return s->query(NATIVE_WINDOW_CONCRETE_TYPE, &kind) == 0 && kind == 1;
}
static Surface* surfaceAt(jlong p) { return reinterpret_cast<Surface*>(p); }

static jlong keep(const sp<Window>& w) {
    w->incStrong(kJavaOwns);
    return reinterpret_cast<jlong>(static_cast<Surface*>(w.get()));
}

// ---- SurfaceControl ---------------------------------------------------------------------------------------------------------------

static jlong createLayer(JNIEnv* env, jclass, jobject, jstring name, jint width, jint height, jint, jint flags, jlong parent, jobject) {
    ScopedUtfChars text(env, name);
    const int32_t id = cap_layer_new(text.c_str(), parent == 0 ? 0 : layer(parent)->id);
    CapTransaction* t = cap_transaction_new();
    if (flags & 0x4) {
        cap_transaction_set(t, id, kShown, 0, 0, 0, 0);
    }
    if (flags & 0x400) {
        cap_transaction_set(t, id, kOpaque, 1, 0, 0, 0);
    }
    cap_transaction_apply(t);
    cap_transaction_free(t);
    return reinterpret_cast<jlong>(new Layer{id, width, height, text.c_str()});
}

static jlong copyLayer(JNIEnv*, jclass, jlong from) {
    cap_layer_hold(layer(from)->id);
    return reinterpret_cast<jlong>(new Layer(*layer(from)));
}

static void freeLayer(Layer* l) {
    cap_layer_release(l->id);
    delete l;
}

static void freeTransaction(Transaction* t) {
    // Whoever waits for a transaction that is never applied is told nothing, as on a phone
    JNIEnv* env = environment();
    for (auto* list : {&t->committed, &t->completed}) {
        for (jobject o : *list) {
            env->DeleteGlobalRef(o);
        }
    }
    delete t;
}

static const JNINativeMethod kLayer[] = {
    {"nativeCreate", "(Landroid/view/SurfaceSession;Ljava/lang/String;IIIIJLandroid/os/Parcel;)J", (void*)createLayer},
    {"nativeCopyFromSurfaceControl", "(J)J", (void*)copyLayer},
    {"nativeGetName", "(J)Ljava/lang/String;", (void*)+[](JNIEnv* env, jclass, jlong l) { return env->NewStringUTF(layer(l)->name.c_str()); }},
    {"nativeGetNativeSurfaceControlFinalizer", "()J", (void*)+[](JNIEnv*, jclass) { return reinterpret_cast<jlong>(&freeLayer); }},
    {"nativeGetLayerId", "(J)I", (void*)+[](JNIEnv*, jclass, jlong l) { return layer(l)->id; }},
    {"nativeGetHandle", "(J)J", (void*)+[](JNIEnv*, jclass, jlong l) { return static_cast<jlong>(layer(l)->id); }},
    {"nativeUpdateDefaultBufferSize", "(JII)V", (void*)+[](JNIEnv*, jclass, jlong l, jint width, jint height) {
         layer(l)->width = width;
         layer(l)->height = height;
     }},
    {"nativeCreateTransaction", "()J", (void*)+[](JNIEnv*, jclass) { return reinterpret_cast<jlong>(new Transaction); }},
    {"nativeGetNativeTransactionFinalizer", "()J", (void*)+[](JNIEnv*, jclass) { return reinterpret_cast<jlong>(&freeTransaction); }},
    {"nativeApplyTransaction", "(JZZ)V", (void*)+[](JNIEnv*, jclass, jlong t, jboolean, jboolean) { transaction(t)->apply(); }},
    {"nativeMergeTransaction", "(JJ)V", (void*)+[](JNIEnv*, jclass, jlong t, jlong other) { transaction(t)->merge(transaction(other)); }},
    {"nativeClearTransaction", "(J)V", (void*)+[](JNIEnv*, jclass, jlong t) { Transaction gone; gone.merge(transaction(t)); }},
    {"nativeGetTransactionId", "(J)J", (void*)+[](JNIEnv*, jclass, jlong t) { return t; }},
    {"nativeSetLayer", "(JJI)V", (void*)+[](JNIEnv*, jclass, jlong t, jlong l, jint z) {
         cap_transaction_order(transaction(t)->changes, layer(l)->id, kOrder, 0, z);
     }},
    {"nativeSetRelativeLayer", "(JJJI)V", (void*)+[](JNIEnv*, jclass, jlong t, jlong l, jlong to, jint z) {
         cap_transaction_order(transaction(t)->changes, layer(l)->id, kRelative, layer(to)->id, z);
     }},
    {"nativeReparent", "(JJJ)V", (void*)+[](JNIEnv*, jclass, jlong t, jlong l, jlong parent) {
         cap_transaction_order(transaction(t)->changes, layer(l)->id, kParent, parent == 0 ? 0 : layer(parent)->id, 0);
     }},
    {"nativeSetPosition", "(JJFF)V", (void*)+[](JNIEnv*, jclass, jlong t, jlong l, jfloat x, jfloat y) { set(t, l, kPosition, x, y); }},
    {"nativeSetScale", "(JJFF)V", (void*)+[](JNIEnv*, jclass, jlong t, jlong l, jfloat x, jfloat y) { set(t, l, kScale, x, y); }},
    {"nativeSetMatrix", "(JJFFFF)V", (void*)+[](JNIEnv*, jclass, jlong t, jlong l, jfloat x, jfloat, jfloat, jfloat y) { set(t, l, kScale, x, y); }},
    {"nativeSetAlpha", "(JJF)V", (void*)+[](JNIEnv*, jclass, jlong t, jlong l, jfloat a) { set(t, l, kAlpha, a); }},
    {"nativeSetColor", "(JJ[F)V", (void*)+[](JNIEnv* env, jclass, jlong t, jlong l, jfloatArray color) {
         float c[3];
         env->GetFloatArrayRegion(color, 0, 3, c);
         set(t, l, kColor, c[0], c[1], c[2]);
     }},
    {"nativeSetFlags", "(JJII)V", (void*)+[](JNIEnv*, jclass, jlong t, jlong l, jint flags, jint mask) {
         if (mask & 1) set(t, l, kShown, !(flags & 1));
         if (mask & 2) set(t, l, kOpaque, (flags & 2) != 0);
     }},
    {"nativeSetWindowCrop", "(JJIIII)V", (void*)+[](JNIEnv*, jclass, jlong t, jlong l, jint left, jint top, jint right, jint bottom) {
         set(t, l, kCrop, left, top, right, bottom);
     }},
    {"nativeSetCrop", "(JJFFFF)V", (void*)+[](JNIEnv*, jclass, jlong t, jlong l, jfloat left, jfloat top, jfloat right, jfloat bottom) {
         set(t, l, kCrop, left, top, right, bottom);
     }},
    {"nativeAddTransactionCommittedListener", "(JLandroid/view/SurfaceControl$TransactionCommittedListener;)V",
     (void*)+[](JNIEnv* env, jclass, jlong t, jobject listener) { transaction(t)->committed.push_back(env->NewGlobalRef(listener)); }},
    {"nativeAddTransactionCompletedListener", "(JLjava/util/function/Consumer;)V",
     (void*)+[](JNIEnv* env, jclass, jlong t, jobject listener) { transaction(t)->completed.push_back(env->NewGlobalRef(listener)); }},
    {"nativeAddWindowInfosReportedListener", "(JLjava/lang/Runnable;)V", (void*)+[](JNIEnv* env, jclass, jlong, jobject listener) {
         listener = env->NewGlobalRef(listener);
         Messenger::post([listener](JNIEnv* env) {
             env->CallVoidMethod(listener, java.run);
             env->DeleteGlobalRef(listener);
         });
     }},
    {"nativeBootFinished", "()Z", (void*)+[](JNIEnv*, jclass) { return jboolean{JNI_TRUE}; }},
};

static const JNINativeMethod kSession[] = {
    {"nativeCreate", "()J", (void*)+[](JNIEnv*, jclass) { return jlong{1}; }},
    {"nativeDestroy", "(J)V", (void*)+[](JNIEnv*, jclass, jlong) {}},
};

// ---- Surface ----------------------------------------------------------------------------------------------------------------------

static sp<Surface> fromJava(JNIEnv* env, jobject surface) {
    ScopedLocalRef<jobject> lock(env, env->GetObjectField(surface, java.surfaceLock));
    env->MonitorEnter(lock.get());
    const jlong p = env->GetLongField(surface, java.surfaceObject);
    sp<Surface> found = p == 0 ? nullptr : sp<Surface>::fromExisting(surfaceAt(p));
    env->MonitorExit(lock.get());
    return found;
}

extern "C" JNIEXPORT ANativeWindow* ANativeWindow_fromSurface(JNIEnv* env, jobject surface) {
    sp<Surface> w = fromJava(env, surface);
    if (w != nullptr) {
        ANativeWindow_acquire(w.get());
    }
    return w.get();
}

// hwui, which has the other functions of the NDK for windows, is built here without these. They are as in libnativewindow.
extern "C" JNIEXPORT int32_t ANativeWindow_setBuffersGeometry(ANativeWindow* window, int32_t width, int32_t height, int32_t format) {
    int32_t error = native_window_set_buffers_format(window, format);
    if (error == 0) error = native_window_set_buffers_user_dimensions(window, width, height);
    if (error == 0) {
        error = native_window_set_scaling_mode(window, width && height ? NATIVE_WINDOW_SCALING_MODE_SCALE_TO_WINDOW : NATIVE_WINDOW_SCALING_MODE_FREEZE);
    }
    return error;
}

extern "C" JNIEXPORT int32_t ANativeWindow_lock(ANativeWindow* window, ANativeWindow_Buffer* out, ARect* dirty) {
    return window->perform(window, NATIVE_WINDOW_LOCK, out, dirty);
}

extern "C" JNIEXPORT int32_t ANativeWindow_unlockAndPost(ANativeWindow* window) {
    return window->perform(window, NATIVE_WINDOW_UNLOCK_AND_POST);
}

static jlong lockCanvas(JNIEnv* env, jclass, jlong surface, jobject canvas, jobject dirty) {
    if (surface == 0) {
        jniThrowException(env, "java/lang/IllegalArgumentException", nullptr);
        return 0;
    }
    sp<Surface> w = sp<Surface>::fromExisting(surfaceAt(surface));
    ARect area = {0, 0, 0, 0};
    if (dirty != nullptr) {
        area = {env->GetIntField(dirty, java.left), env->GetIntField(dirty, java.top), env->GetIntField(dirty, java.right), env->GetIntField(dirty, java.bottom)};
    }
    ANativeWindow_Buffer buffer;
    if (w->lock(&buffer, dirty == nullptr ? nullptr : &area) != 0) {
        jniThrowException(env, "java/lang/IllegalArgumentException", "the surface has no reader any more");
        return 0;
    }
    graphics::Canvas on(env, canvas);
    on.setBuffer(&buffer, 0);
    if (dirty != nullptr) {
        on.clipRect(area);
        env->SetIntField(dirty, java.left, area.left);
        env->SetIntField(dirty, java.top, area.top);
        env->SetIntField(dirty, java.right, area.right);
        env->SetIntField(dirty, java.bottom, area.bottom);
    }
    w->incStrong(kJavaOwns);
    return surface;
}

static const JNINativeMethod kSurface[] = {
    // new Surface(surfaceTexture): the SurfaceTexture's window (libandroid_runtime) is in its mProducer
    {"nativeCreateFromSurfaceTexture", "(Landroid/graphics/SurfaceTexture;)J", (void*)+[](JNIEnv* env, jclass, jobject texture) -> jlong {
         ScopedLocalRef<jclass> type(env, env->GetObjectClass(texture));
         auto* s = reinterpret_cast<Surface*>(env->GetLongField(texture, env->GetFieldID(type.get(), "mProducer", "J")));
         if (s == nullptr) {
             jniThrowException(env, "java/lang/IllegalArgumentException", "SurfaceTexture has already been released");
             return 0;
         }
         s->incStrong(kJavaOwns);
         return reinterpret_cast<jlong>(s);
     }},
    {"nativeRelease", "(J)V", (void*)+[](JNIEnv*, jclass, jlong s) { surfaceAt(s)->decStrong(kJavaOwns); }},
    {"nativeDestroy", "(J)V", (void*)+[](JNIEnv*, jclass, jlong) {}},
    {"nativeIsValid", "(J)Z", (void*)+[](JNIEnv*, jclass, jlong s) { return static_cast<jboolean>(s != 0); }},
    {"nativeLockCanvas", "(JLandroid/graphics/Canvas;Landroid/graphics/Rect;)J", (void*)lockCanvas},
    {"nativeUnlockCanvasAndPost", "(JLandroid/graphics/Canvas;)V", (void*)+[](JNIEnv* env, jclass, jlong s, jobject canvas) {
         graphics::Canvas on(env, canvas);
         on.setBuffer(nullptr, 0);
         surfaceAt(s)->unlockAndPost();
     }},
    {"nativeCreateFromSurfaceControl", "(J)J", (void*)+[](JNIEnv*, jclass, jlong l) {
         return keep(sp<Window>::make(layer(l)->id, layer(l)->width, layer(l)->height));
     }},
    {"nativeGetFromSurfaceControl", "(JJ)J", (void*)+[](JNIEnv*, jclass, jlong s, jlong l) {
         return s != 0 && isWindow(surfaceAt(s)) && window(s)->on(layer(l)->id) ? s : keep(sp<Window>::make(layer(l)->id, layer(l)->width, layer(l)->height));
     }},
    {"nativeGetFromBlastBufferQueue", "(JJ)J", (void*)+[](JNIEnv*, jclass, jlong s, jlong queue) {
         return s == queue ? s : keep(sp<Window>::fromExisting(window(queue)));
     }},
    {"nativeGetWidth", "(J)I", (void*)+[](JNIEnv*, jclass, jlong s) { return ANativeWindow_getWidth(surfaceAt(s)); }},
    {"nativeGetHeight", "(J)I", (void*)+[](JNIEnv*, jclass, jlong s) { return ANativeWindow_getHeight(surfaceAt(s)); }},
    {"nativeGetNextFrameNumber", "(J)J", (void*)+[](JNIEnv*, jclass, jlong s) { return static_cast<jlong>(isWindow(surfaceAt(s)) ? window(s)->frames() + 1 : 0); }},
};

// ---- BLASTBufferQueue -------------------------------------------------------------------------------------------------------------
// The queue is its window: whatever is drawn is shown at once.

static const JNINativeMethod kQueue[] = {
    {"nativeCreate", "(Ljava/lang/String;Z)J", (void*)+[](JNIEnv*, jclass, jstring, jboolean) { return keep(sp<Window>::make(0, 1, 1)); }},
    {"nativeDestroy", "(J)V", (void*)+[](JNIEnv*, jclass, jlong q) { window(q)->decStrong(kJavaOwns); }},
    {"nativeGetSurface", "(JZ)Landroid/view/Surface;", (void*)+[](JNIEnv* env, jclass, jlong q, jboolean) {
         return env->NewObject(java.surface, java.newSurface, keep(sp<Window>::fromExisting(window(q))));
     }},
    {"nativeUpdate", "(JJJJI)V", (void*)+[](JNIEnv*, jclass, jlong q, jlong l, jlong width, jlong height, jint) {
         window(q)->set(layer(l)->id, static_cast<int32_t>(width), static_cast<int32_t>(height));
     }},
    {"nativeIsSameSurfaceControl", "(JJ)Z", (void*)+[](JNIEnv*, jclass, jlong q, jlong l) { return static_cast<jboolean>(window(q)->on(layer(l)->id)); }},
    {"nativeSyncNextTransaction", "(JLjava/util/function/Consumer;Z)Z", (void*)+[](JNIEnv* env, jclass, jlong q, jobject consumer, jboolean once) {
         jobject kept = consumer == nullptr ? nullptr : env->NewGlobalRef(consumer);
         const bool done = window(q)->sync(env, kept, once);
         if (!done) {
             env->DeleteGlobalRef(kept);
         }
         return static_cast<jboolean>(done);
     }},
    {"nativeStopContinuousSyncTransaction", "(J)V", (void*)+[](JNIEnv* env, jclass, jlong q) { window(q)->sync(env, nullptr, true); }},
    {"nativeClearSyncTransaction", "(J)V", (void*)+[](JNIEnv* env, jclass, jlong q) { window(q)->sync(env, nullptr, true); }},
    {"nativeMergeWithNextTransaction", "(JJJ)V", (void*)+[](JNIEnv*, jclass, jlong q, jlong t, jlong frame) {
         window(q)->withNext(transaction(t), static_cast<uint64_t>(frame));
     }},
    {"nativeGetLastAcquiredFrameNum", "(J)J", (void*)+[](JNIEnv*, jclass, jlong q) { return static_cast<jlong>(window(q)->frames()); }},
    {"nativeApplyPendingTransactions", "(JJ)V", (void*)+[](JNIEnv*, jclass, jlong q, jlong) { window(q)->applyPending(); }},
    {"nativeGatherPendingTransactions", "(JJ)Landroid/view/SurfaceControl$Transaction;", (void*)+[](JNIEnv* env, jclass, jlong q, jlong) {
         Transaction* t = new Transaction;
         window(q)->takePending(t);
         return env->NewObject(java.transaction, java.newTransaction, reinterpret_cast<jlong>(t));
     }},
};

// ---- registering ------------------------------------------------------------------------------------------------------------------

static jlong nothing() { return 0; }

/** Every other native method of a class does nothing, and answers 0 or null. */
static void rest(JNIEnv* env, jclass of, const JNINativeMethod* known, size_t count) {
    std::set<std::string> have;
    for (size_t i = 0; i < count; i++) {
        have.insert(std::string(known[i].name) + known[i].signature);
    }
    ScopedLocalRef<jclass> classes(env, env->FindClass("java/lang/Class")), methods(env, env->FindClass("java/lang/reflect/Method"));
    const jmethodID declared = env->GetMethodID(classes.get(), "getDeclaredMethods", "()[Ljava/lang/reflect/Method;");
    const jmethodID descriptor = env->GetMethodID(classes.get(), "descriptorString", "()Ljava/lang/String;");
    const jmethodID name = env->GetMethodID(methods.get(), "getName", "()Ljava/lang/String;");
    const jmethodID modifiers = env->GetMethodID(methods.get(), "getModifiers", "()I");
    const jmethodID parameters = env->GetMethodID(methods.get(), "getParameterTypes", "()[Ljava/lang/Class;");
    const jmethodID returns = env->GetMethodID(methods.get(), "getReturnType", "()Ljava/lang/Class;");
    const auto text = [env](jobject o, jmethodID m) {
        ScopedLocalRef<jstring> s(env, static_cast<jstring>(env->CallObjectMethod(o, m)));
        return std::string(ScopedUtfChars(env, s.get()).c_str());
    };
    ScopedLocalRef<jobjectArray> all(env, static_cast<jobjectArray>(env->CallObjectMethod(of, declared)));
    for (jsize i = 0; i < env->GetArrayLength(all.get()); i++) {
        ScopedLocalRef<jobject> m(env, env->GetObjectArrayElement(all.get(), i));
        if (!(env->CallIntMethod(m.get(), modifiers) & 0x100)) {  // native
            continue;
        }
        std::string signature = "(";
        ScopedLocalRef<jobjectArray> types(env, static_cast<jobjectArray>(env->CallObjectMethod(m.get(), parameters)));
        for (jsize p = 0; p < env->GetArrayLength(types.get()); p++) {
            ScopedLocalRef<jobject> type(env, env->GetObjectArrayElement(types.get(), p));
            signature += text(type.get(), descriptor);
        }
        ScopedLocalRef<jobject> type(env, env->CallObjectMethod(m.get(), returns));
        signature += ")" + text(type.get(), descriptor);
        const std::string called = text(m.get(), name);
        if (!have.contains(called + signature)) {
            const JNINativeMethod one = {called.c_str(), signature.c_str(), (void*)nothing};
            env->RegisterNatives(of, &one, 1);
        }
    }
}

static jclass global(JNIEnv* env, const char* name) {
    ScopedLocalRef<jclass> c(env, env->FindClass(name));
    CHECK(c.get() != nullptr) << name;
    return static_cast<jclass>(env->NewGlobalRef(c.get()));
}

template <size_t N>
static void natives(JNIEnv* env, const char* name, const JNINativeMethod (&methods)[N]) {
    jclass c = global(env, name);
    CHECK_EQ(env->RegisterNatives(c, methods, N), 0) << name;
    rest(env, c, methods, N);
}

void registerSurfaces(JavaVM* machine, JNIEnv* env) {
    vm = machine;
    // First, as looking up a method runs the static code of its class, which calls these
    natives(env, "android/view/SurfaceControl", kLayer);
    natives(env, "android/view/SurfaceSession", kSession);
    natives(env, "android/view/Surface", kSurface);
    natives(env, "android/graphics/BLASTBufferQueue", kQueue);
    java.surface = global(env, "android/view/Surface");
    java.surfaceObject = env->GetFieldID(java.surface, "mNativeObject", "J");
    java.surfaceLock = env->GetFieldID(java.surface, "mLock", "Ljava/lang/Object;");
    java.newSurface = env->GetMethodID(java.surface, "<init>", "(J)V");
    java.transaction = global(env, "android/view/SurfaceControl$Transaction");
    java.newTransaction = env->GetMethodID(java.transaction, "<init>", "(J)V");
    java.stats = global(env, "android/view/SurfaceControl$TransactionStats");
    java.newStats = env->GetMethodID(java.stats, "<init>", "(JJ)V");
    java.accept = env->GetMethodID(global(env, "java/util/function/Consumer"), "accept", "(Ljava/lang/Object;)V");
    java.run = env->GetMethodID(global(env, "java/lang/Runnable"), "run", "()V");
    java.committed = env->GetMethodID(global(env, "android/view/SurfaceControl$TransactionCommittedListener"), "onTransactionCommitted", "()V");
    jclass rect = global(env, "android/graphics/Rect");
    java.left = env->GetFieldID(rect, "left", "I");
    java.top = env->GetFieldID(rect, "top", "I");
    java.right = env->GetFieldID(rect, "right", "I");
    java.bottom = env->GetFieldID(rect, "bottom", "I");
}

}  // namespace capdroid
