// android.hardware.Camera, the interface before camera2. Its Java half is Android's; apksim's native half only says that there
// is no camera. This one hands each call on to OldCamera.java, with the camera first.
#include <jni.h>

// What it returns and how JNI calls that, the name and signature in Android, the name and signature in OldCamera, what C gets and passes on
#define ALL(X) \
    X(jint, Int, _getNumberOfCameras, "(Landroid/os/Parcel;I)I", count, "()I", (JNIEnv *env, jclass c, jobject from, jint policy)) \
    X(void, Void, _getCameraInfo, "(ILandroid/content/res/CameraCompatibilityInfo;Landroid/os/Parcel;ILandroid/hardware/Camera$CameraInfo;)V", info, "(ILandroid/hardware/Camera$CameraInfo;)V", \
      (JNIEnv *env, jclass c, jint id, jobject compat, jobject from, jint policy, jobject info), id, info) \
    X(jint, Int, native_setup, "(Ljava/lang/Object;ILandroid/content/res/CameraCompatibilityInfo;ZLandroid/os/Parcel;I)I", open, "(Landroid/hardware/Camera;Ljava/lang/Object;I)I", \
      (JNIEnv *env, jobject it, jobject weak, jint id, jobject compat, jboolean slow, jobject from, jint policy), it, weak, id) \
    X(void, Void, native_release, "()V", release, OF "V", (JNIEnv *env, jobject it), it) \
    X(void, Void, unlock, "()V", check, OF "V", (JNIEnv *env, jobject it), it) \
    X(void, Void, lock, "()V", check, OF "V", (JNIEnv *env, jobject it), it) \
    X(void, Void, reconnect, "()V", check, OF "V", (JNIEnv *env, jobject it), it) \
    X(void, Void, setPreviewSurface, "(Landroid/view/Surface;)V", surface, OF_A "Landroid/view/Surface;)V", (JNIEnv *env, jobject it, jobject surface), it, surface) \
    X(void, Void, setPreviewTexture, "(Landroid/graphics/SurfaceTexture;)V", texture, OF_A "Landroid/graphics/SurfaceTexture;)V", (JNIEnv *env, jobject it, jobject texture), it, texture) \
    X(void, Void, setPreviewCallbackSurface, "(Landroid/view/Surface;)V", callbackSurface, OF_A "Landroid/view/Surface;)V", (JNIEnv *env, jobject it, jobject surface), it, surface) \
    X(void, Void, startPreview, "()V", start, OF "V", (JNIEnv *env, jobject it), it) \
    X(void, Void, _stopPreview, "()V", stop, OF "V", (JNIEnv *env, jobject it), it) \
    X(jboolean, Boolean, previewEnabled, "()Z", previews, OF "Z", (JNIEnv *env, jobject it), it) \
    X(void, Void, setHasPreviewCallback, "(ZZ)V", callback, OF_A "ZZ)V", (JNIEnv *env, jobject it, jboolean on, jboolean buffers), it, on, buffers) \
    X(void, Void, _addCallbackBuffer, "([BI)V", buffer, OF_A "[BI)V", (JNIEnv *env, jobject it, jbyteArray buffer, jint what), it, buffer, what) \
    X(void, Void, native_autoFocus, "()V", focus, OF "V", (JNIEnv *env, jobject it), it) \
    X(void, Void, native_cancelAutoFocus, "()V", check, OF "V", (JNIEnv *env, jobject it), it) \
    X(void, Void, enableFocusMoveCallback, "(I)V", focusMoves, OF_A "I)V", (JNIEnv *env, jobject it, jint on), it, on) \
    X(void, Void, native_takePicture, "(I)V", take, OF_A "I)V", (JNIEnv *env, jobject it, jint what), it, what) \
    X(void, Void, startSmoothZoom, "(I)V", smoothZoom, OF_A "I)V", (JNIEnv *env, jobject it, jint to), it, to) \
    X(void, Void, stopSmoothZoom, "()V", check, OF "V", (JNIEnv *env, jobject it), it) \
    X(void, Void, setDisplayOrientation, "(I)V", turn, OF_A "I)V", (JNIEnv *env, jobject it, jint degrees), it, degrees) \
    X(jboolean, Boolean, _enableShutterSound, "(Z)Z", sound, OF_A "Z)Z", (JNIEnv *env, jobject it, jboolean on), it, on) \
    X(void, Void, _startFaceDetection, "(I)V", faces, OF_A "I)V", (JNIEnv *env, jobject it, jint type), it, type) \
    X(void, Void, _stopFaceDetection, "()V", check, OF "V", (JNIEnv *env, jobject it), it) \
    X(void, Void, native_setParameters, "(Ljava/lang/String;)V", set, OF_A "Ljava/lang/String;)V", (JNIEnv *env, jobject it, jstring all), it, all) \
    X(jobject, Object, native_getParameters, "()Ljava/lang/String;", get, OF "Ljava/lang/String;", (JNIEnv *env, jobject it), it) \
    X(void, Void, setAudioRestriction, "(I)V", restrict, OF_A "I)V", (JNIEnv *env, jobject it, jint mode), it, mode) \
    X(jint, Int, getAudioRestriction, "()I", restriction, OF "I", (JNIEnv *env, jobject it), it)
#define OF_A "(Landroid/hardware/Camera;"
#define OF OF_A ")"

static jclass old;
#define X(type, Type, name, signature, own, ownSignature, takes, ...) \
    static jmethodID name##Is; \
    static type name##Old takes { return (*env)->CallStatic##Type##Method(env, old, name##Is, ##__VA_ARGS__); }
ALL(X)
#undef X

static const JNINativeMethod mine[] = {
#define X(type, Type, name, signature, ...) {#name, signature, name##Old},
    ALL(X)
#undef X
};

/** Called by Camera.java with the class OldCamera. Leaves an exception if something is different. */
void oldCamera(JNIEnv *env, jclass c, jclass class) {
    old = (*env)->NewGlobalRef(env, class);
#define X(type, Type, name, signature, own, ownSignature, ...) \
    if (!(name##Is = (*env)->GetStaticMethodID(env, old, #own, ownSignature))) return;
    ALL(X)
#undef X
    jclass camera = (*env)->FindClass(env, "android/hardware/Camera");
    if (camera) (*env)->RegisterNatives(env, camera, mine, sizeof mine / sizeof *mine);
}
