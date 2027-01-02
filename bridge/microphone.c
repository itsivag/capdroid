// The Mac's microphone. apksim records from it by itself, for AudioRecord and for AAudio, both through macOS's audio queues. But its
// AAudio does not look at the app's permission, and nothing stops when the app leaves the screen. So this stands in front of the queues
// that record, and Microphone.java says what the app may hear. Without the permission there is no queue: the microphone stays off,
// macOS does not ask the user about it, and apksim records silence.
#include <AudioToolbox/AudioToolbox.h>
#include <jni.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdlib.h>
#include <string.h>

typedef struct Line { AudioQueueInputCallback callback; void *user; AudioQueueRef queue; struct Line *next; } Line;
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static Line *lines;             // the recordings that are open
static atomic_int opened;       // how many, with those that macOS is still asking the user about
static atomic_bool hears;
static JavaVM *vm;
static jclass microphone;
static jmethodID opens;

static void heard(void *user, AudioQueueRef queue, AudioQueueBufferRef buffer, const AudioTimeStamp *at, UInt32 count, const AudioStreamPacketDescription *packets) {
    Line *line = user;
    if (!hears) memset(buffer->mAudioData, 0, buffer->mAudioDataByteSize);
    line->callback(line->user, queue, buffer, at, count, packets);
}

static int allowed(void) {
    JNIEnv *env = NULL;
    if (!opens) return 0;
    int attach = (*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK;
    if (attach && (*vm)->AttachCurrentThread(vm, &env, NULL) != JNI_OK) return 0;
    int yes = (*env)->CallStaticBooleanMethod(env, microphone, opens);
    if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionDescribe(env); (*env)->ExceptionClear(env); yes = 0; }
    if (attach) (*vm)->DetachCurrentThread(vm);
    return yes;
}

static OSStatus newInput(const AudioStreamBasicDescription *format, AudioQueueInputCallback callback, void *user, CFRunLoopRef loop, CFStringRef mode, UInt32 flags, AudioQueueRef *queue) {
    opened++;
    if (!allowed()) { opened--; return kAudioQueueErr_Permissions; }
    Line *line = malloc(sizeof *line);  // stays, as a queue may still call after it was disposed of
    *line = (Line){callback, user};
    OSStatus result = AudioQueueNewInput(format, heard, line, loop, mode, flags, queue);
    if (result) { opened--; free(line); return result; }
    pthread_mutex_lock(&lock);
    line->queue = *queue;
    line->next = lines;
    lines = line;
    pthread_mutex_unlock(&lock);
    return result;
}
__attribute__((used, section("__DATA,__interpose"))) static const struct { const void *ours, *theirs; } inputs = {newInput, AudioQueueNewInput};

static OSStatus dispose(AudioQueueRef queue, Boolean now) {
    pthread_mutex_lock(&lock);
    for (Line **at = &lines; *at; at = &(*at)->next) if ((*at)->queue == queue) { *at = (*at)->next; opened--; break; }
    pthread_mutex_unlock(&lock);
    return AudioQueueDispose(queue, now);
}
__attribute__((used, section("__DATA,__interpose"))) static const struct { const void *ours, *theirs; } ends = {dispose, AudioQueueDispose};

static jboolean listen(JNIEnv *env, jclass class, jboolean may) { hears = may; return opened > 0; }

void registerMicrophone(JNIEnv *env, jclass class) {
    JNINativeMethod method = {"listen", "(Z)Z", listen};
    if (!class || (*env)->RegisterNatives(env, class, &method, 1)) return;
    (*env)->GetJavaVM(env, &vm);
    microphone = (*env)->NewGlobalRef(env, class);
    opens = (*env)->GetStaticMethodID(env, class, "opens", "()Z");
}
