// android.view.DisplayEventReceiver, which drives Choreographer. There is no SurfaceFlinger: a thread of the receiver's own
// waits until the display shows its next picture and wakes the Looper, on whose thread Java's dispatchVsync is then called.
#include <mach/mach.h>
#include <mach/mach_time.h>
#include <mach/thread_policy.h>
#include <pthread.h>
#include <android-base/properties.h>
#include <android_os_MessageQueue.h>
#include <fcntl.h>
#include <nativehelper/JNIHelp.h>
#include <utils/Looper.h>
#include <utils/Timers.h>
#include <unistd.h>

#include <condition_variable>
#include <mutex>
#include <thread>

#include "core_jni_helpers.h"

namespace android {
namespace {

// Between two pictures of the display. crates/surface counts in the same steps of the same clock: see its period()
nsecs_t kFrame = 1000000000 / 60;

struct {
    jmethodID dispatchVsync, get;
    jfieldID frameInterval, timelines, length, preferred, vsyncId, expected, deadline;
} java;

// The one timeline there is, into a VsyncEventData
void fill(JNIEnv* env, jobject data, nsecs_t when, jlong id) {
    env->SetLongField(data, java.frameInterval, kFrame);
    env->SetIntField(data, java.length, 1);
    env->SetIntField(data, java.preferred, 0);
    auto timelines = static_cast<jobjectArray>(env->GetObjectField(data, java.timelines));
    jobject first = env->GetObjectArrayElement(timelines, 0);
    env->SetLongField(first, java.vsyncId, id);
    env->SetLongField(first, java.deadline, when + kFrame);
    env->SetLongField(first, java.expected, when + 2 * kFrame);
    env->DeleteLocalRef(first);
    env->DeleteLocalRef(timelines);
}

class Receiver : public LooperCallback {
public:
    Receiver(JNIEnv* env, jobject receiver, jobject data, const sp<Looper>& looper) : mLooper(looper) {
        env->GetJavaVM(&mVm);
        mReceiver = env->NewGlobalRef(receiver);  // the WeakReferences that Java passes
        mData = env->NewGlobalRef(data);
    }

    bool start() {
        if (pipe(mPipe) != 0) return false;
        fcntl(mPipe[0], F_SETFL, O_NONBLOCK);
        mLooper->addFd(mPipe[0], Looper::POLL_CALLBACK, Looper::EVENT_INPUT, this, nullptr);
        mThread = std::thread([this] { run(); });
        return true;
    }

    void schedule() {
        std::lock_guard lock(mLock);
        mWanted = true;
        mChanged.notify_one();
    }

    void latest(JNIEnv* env, jobject data) { fill(env, data, systemTime(SYSTEM_TIME_MONOTONIC) / kFrame * kFrame, mFrame); }

    void stop() {
        {
            std::lock_guard lock(mLock);
            mStopped = true;
            mChanged.notify_one();
        }
        mThread.join();
        mLooper->removeFd(mPipe[0]);
        JNIEnv* env = nullptr;
        if (mVm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_OK) {
            env->DeleteGlobalRef(mReceiver);
            env->DeleteGlobalRef(mData);
        }
        close(mPipe[0]);
        close(mPipe[1]);
    }

    int handleEvent(int fd, int, void*) override {
        nsecs_t when;
        if (read(fd, &when, sizeof(when)) != sizeof(when)) return 1;
        JNIEnv* env = nullptr;
        if (mVm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) return 1;
        jobject receiver = env->CallObjectMethod(mReceiver, java.get);
        jobject data = env->CallObjectMethod(mData, java.get);
        if (receiver != nullptr && data != nullptr) {
            fill(env, data, when, ++mFrame);
            env->CallVoidMethod(receiver, java.dispatchVsync, static_cast<jlong>(when), static_cast<jlong>(0), mFrame);
            if (env->ExceptionCheck()) env->ExceptionDescribe(), env->ExceptionClear();
        }
        env->DeleteLocalRef(receiver);
        env->DeleteLocalRef(data);
        return 1;
    }

private:
    /** macOS wakes a thread up to 5 ms after its time, to save power, and only one with this policy when it asked for. On a phone, too. */
    static void punctual() {
        mach_timebase_info_data_t base;
        mach_timebase_info(&base);
        const auto ticks = [&](nsecs_t ns) { return static_cast<uint32_t>(ns * base.denom / base.numer); };
        thread_time_constraint_policy_data_t policy{ticks(kFrame), ticks(200'000), ticks(1'000'000), 1};
        thread_policy_set(pthread_mach_thread_np(pthread_self()), THREAD_TIME_CONSTRAINT_POLICY, reinterpret_cast<thread_policy_t>(&policy),
                          THREAD_TIME_CONSTRAINT_POLICY_COUNT);
    }

    void run() {
        punctual();
        std::unique_lock lock(mLock);
        while (true) {
            mChanged.wait(lock, [this] { return mWanted || mStopped; });
            if (mStopped) return;
            mWanted = false;
            lock.unlock();
            const nsecs_t now = systemTime(SYSTEM_TIME_MONOTONIC), next = (now / kFrame + 1) * kFrame;
            std::this_thread::sleep_for(std::chrono::nanoseconds(next - now));
            write(mPipe[1], &next, sizeof(next));
            lock.lock();
        }
    }

    sp<Looper> mLooper;
    JavaVM* mVm = nullptr;
    jobject mReceiver, mData;
    int mPipe[2] = {-1, -1};
    jint mFrame = 0;
    std::thread mThread;
    std::mutex mLock;
    std::condition_variable mChanged;
    bool mWanted = false, mStopped = false;
};

jlong nativeInit(JNIEnv* env, jclass, jobject receiver, jobject data, jobject queue, jint, jlong) {
    sp<MessageQueue> messages = android_os_MessageQueue_getMessageQueue(env, queue);
    if (messages == nullptr) {
        jniThrowRuntimeException(env, "no MessageQueue");
        return 0;
    }
    const double rate = atof(base::GetProperty("debug.capdroid.rate", "60").c_str());
    if (rate >= 1) kFrame = 1000000000000 / llround(rate * 1000);
    auto* r = new Receiver(env, receiver, data, messages->getLooper());
    r->incStrong(&java);
    if (!r->start()) {
        jniThrowRuntimeException(env, "no pipe for vsync");
        return 0;
    }
    return reinterpret_cast<jlong>(r);
}

void destroy(Receiver* r) {
    r->stop();
    r->decStrong(&java);
}

}  // namespace

int register_android_view_DisplayEventReceiver(JNIEnv* env) {
    const JNINativeMethod methods[] = {
            {"nativeInit", "(Ljava/lang/ref/WeakReference;Ljava/lang/ref/WeakReference;Landroid/os/MessageQueue;IJ)J", (void*)nativeInit},
            {"nativeGetDisplayEventReceiverFinalizer", "()J",
             (void*)+[](JNIEnv*, jclass) { return reinterpret_cast<jlong>(&destroy); }},
            {"nativeScheduleVsync", "(J)V", (void*)+[](JNIEnv*, jclass, jlong r) { reinterpret_cast<Receiver*>(r)->schedule(); }},
            {"nativeGetLatestVsyncEventData", "(J)Landroid/view/DisplayEventReceiver$VsyncEventData;",
             (void*)+[](JNIEnv* env, jclass, jlong r) {
                 jclass type = env->FindClass("android/view/DisplayEventReceiver$VsyncEventData");
                 jobject data = env->NewObject(type, env->GetMethodID(type, "<init>", "()V"));
                 if (data != nullptr) reinterpret_cast<Receiver*>(r)->latest(env, data);
                 return data;
             }},
    };
    // first of all: looking up the class's methods initializes it, which calls one of these
    RegisterMethodsOrDie(env, "android/view/DisplayEventReceiver", methods, NELEM(methods));

    jclass reference = FindClassOrDie(env, "java/lang/ref/Reference");
    java.get = GetMethodIDOrDie(env, reference, "get", "()Ljava/lang/Object;");
    jclass receiver = FindClassOrDie(env, "android/view/DisplayEventReceiver");
    java.dispatchVsync = GetMethodIDOrDie(env, receiver, "dispatchVsync", "(JJI)V");
    jclass data = FindClassOrDie(env, "android/view/DisplayEventReceiver$VsyncEventData");
    java.frameInterval = GetFieldIDOrDie(env, data, "frameInterval", "J");
    java.timelines = GetFieldIDOrDie(env, data, "frameTimelines", "[Landroid/view/DisplayEventReceiver$VsyncEventData$FrameTimeline;");
    java.length = GetFieldIDOrDie(env, data, "frameTimelinesLength", "I");
    java.preferred = GetFieldIDOrDie(env, data, "preferredFrameTimelineIndex", "I");
    jclass timeline = FindClassOrDie(env, "android/view/DisplayEventReceiver$VsyncEventData$FrameTimeline");
    java.vsyncId = GetFieldIDOrDie(env, timeline, "vsyncId", "J");
    java.expected = GetFieldIDOrDie(env, timeline, "expectedPresentationTime", "J");
    java.deadline = GetFieldIDOrDie(env, timeline, "deadline", "J");
    return 0;
}

}  // namespace android
