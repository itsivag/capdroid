// The native half of Android's media classes that stand for files, recording and protected content. CapDroid's bridge reads
// MP4 files and records nothing: it puts its own functions in front of some of these (it looks for them in
// libandroid_runtime.so). What is left answers honestly: a file cannot be read, nothing can be recorded. Codecs are in
// media_codec.cpp, sound in media_audio.cpp, pictures in media_image.cpp.
#include "media.h"

using namespace capmedia;

namespace {

void nothing(JNIEnv*, jclass) {}
void nothingHere(JNIEnv*, jobject) {}
void noIo(JNIEnv* env, const char* what) { toss(env, "java/io/IOException", what); }
void noState(JNIEnv* env, const char* what) { toss(env, "java/lang/IllegalStateException", what); }

void registerFiles(JNIEnv* env) {
    static const JNINativeMethod extractor[] = {
        {"native_init", "()V", reinterpret_cast<void*>(nothing)},
        {"native_setup", "()V", reinterpret_cast<void*>(nothingHere)},
        {"native_finalize", "()V", reinterpret_cast<void*>(nothingHere)},
        {"release", "()V", reinterpret_cast<void*>(nothingHere)},
        NATIVE("getTrackCount", "()I", (JNIEnv*, jobject) -> jint { return 0; }),
        NATIVE("setDataSource", "(Landroid/media/MediaDataSource;)V", (JNIEnv* env, jobject, jobject) { noIo(env, "Failed to instantiate extractor."); }),
        NATIVE("setDataSource", "(Ljava/io/FileDescriptor;JJ)V", (JNIEnv* env, jobject, jobject, jlong, jlong) { noIo(env, "Failed to instantiate extractor."); }),
        NATIVE("nativeSetDataSource", "(Landroid/os/IBinder;Ljava/lang/String;[Ljava/lang/String;[Ljava/lang/String;)V",
               (JNIEnv* env, jobject, jobject, jstring, jobjectArray, jobjectArray) { noIo(env, "Failed to instantiate extractor."); }),
    };
    add(env, "android/media/MediaExtractor", extractor);
#define FAILED toss(env, "java/lang/RuntimeException", "setDataSource failed: status = 0x80000000")
    static const JNINativeMethod retriever[] = {
        {"native_init", "()V", reinterpret_cast<void*>(nothing)},
        {"native_setup", "()V", reinterpret_cast<void*>(nothingHere)},
        {"native_finalize", "()V", reinterpret_cast<void*>(nothingHere)},
        {"release", "()V", reinterpret_cast<void*>(nothingHere)},
        NATIVE("_setDataSource", "(Landroid/os/IBinder;Ljava/lang/String;[Ljava/lang/String;[Ljava/lang/String;)V",
               (JNIEnv* env, jobject, jobject, jstring, jobjectArray, jobjectArray) { FAILED; }),
        NATIVE("_setDataSource", "(Ljava/io/FileDescriptor;JJ)V", (JNIEnv* env, jobject, jobject, jlong, jlong) { FAILED; }),
        NATIVE("_setDataSource", "(Landroid/media/MediaDataSource;)V", (JNIEnv* env, jobject, jobject) { FAILED; }),
        NATIVE("nativeExtractMetadata", "(I)Ljava/lang/String;", (JNIEnv*, jobject, jint) -> jstring { return nullptr; }),
        NATIVE("getEmbeddedPicture", "(I)[B", (JNIEnv*, jobject, jint) -> jbyteArray { return nullptr; }),
    };
    add(env, "android/media/MediaMetadataRetriever", retriever);
#undef FAILED
    static const JNINativeMethod muxer[] = {
        NATIVE("nativeSetup", "(Ljava/io/FileDescriptor;I)J", (JNIEnv* env, jclass, jobject, jint) -> jlong {
            noIo(env, "this phone cannot write media files");
            return 0;
        }),
        NATIVE("nativeRelease", "(J)V", (JNIEnv*, jclass, jlong) {}),
    };
    add(env, "android/media/MediaMuxer", muxer);
}

/** Settings are taken, and prepare() says that nothing can be recorded. */
void registerRecorder(JNIEnv* env) {
#define SET(name, signature, ...) NATIVE(name, signature, (JNIEnv*, jobject, ##__VA_ARGS__) {})
#define NOT_NOW(name) NATIVE(name, "()V", (JNIEnv* env, jobject) { noState(env, "the recorder is not prepared"); })
    static const JNINativeMethod recorder[] = {
        {"native_init", "()V", reinterpret_cast<void*>(nothing)},
        NATIVE("native_setup", "(Ljava/lang/Object;Ljava/lang/String;Landroid/os/Parcel;)V", (JNIEnv*, jobject, jobject, jstring, jobject) {}),
        {"native_finalize", "()V", reinterpret_cast<void*>(nothingHere)},
        {"native_release", "()V", reinterpret_cast<void*>(nothingHere)},
        {"native_reset", "()V", reinterpret_cast<void*>(nothingHere)},
        SET("setCamera", "(Landroid/hardware/Camera;)V", jobject), SET("native_setInputSurface", "(Landroid/view/Surface;)V", jobject),
        SET("setAudioSource", "(I)V", jint), SET("setVideoSource", "(I)V", jint), SET("setOutputFormat", "(I)V", jint),
        SET("setVideoSize", "(II)V", jint, jint), SET("setVideoFrameRate", "(I)V", jint), SET("setMaxDuration", "(I)V", jint),
        SET("setMaxFileSize", "(J)V", jlong), SET("setAudioEncoder", "(I)V", jint), SET("setVideoEncoder", "(I)V", jint),
        SET("_setOutputFile", "(Ljava/io/FileDescriptor;)V", jobject), SET("_setNextOutputFile", "(Ljava/io/FileDescriptor;)V", jobject),
        SET("setParameter", "(Ljava/lang/String;)V", jstring), SET("setPrivacySensitive", "(Z)V", jboolean),
        NATIVE("getMaxAmplitude", "()I", (JNIEnv*, jobject) -> jint { return 0; }),
        NATIVE("_prepare", "()V", (JNIEnv* env, jobject) { noIo(env, "this phone cannot record"); }),
        NOT_NOW("start"), NOT_NOW("stop"), NOT_NOW("pause"), NOT_NOW("resume"),
    };
    add(env, "android/media/MediaRecorder", recorder);
#undef SET
#undef NOT_NOW
}

/** No scheme of protected content is supported. */
void registerProtection(JNIEnv* env) {
    static const JNINativeMethod drm[] = {
        {"native_init", "()V", reinterpret_cast<void*>(nothing)},
        NATIVE("native_setup", "(Ljava/lang/Object;[BLjava/lang/String;)V", (JNIEnv* env, jobject, jobject, jbyteArray, jstring) {
            toss(env, "android/media/UnsupportedSchemeException", "this phone supports no scheme of protected content");
        }),
        {"native_release", "()V", reinterpret_cast<void*>(nothingHere)},
        NATIVE("isCryptoSchemeSupportedNative", "([BLjava/lang/String;I)Z", (JNIEnv*, jclass, jbyteArray, jstring, jint) -> jboolean { return false; }),
        NATIVE("getSupportedCryptoSchemesNative", "()[B", (JNIEnv* env, jclass) -> jbyteArray { return env->NewByteArray(0); }),
    };
    add(env, "android/media/MediaDrm", drm);
    static const JNINativeMethod crypto[] = {
        {"native_init", "()V", reinterpret_cast<void*>(nothing)},
        NATIVE("native_setup", "([B[B)V", (JNIEnv* env, jobject, jbyteArray, jbyteArray) {
            toss(env, "android/media/MediaCryptoException", "this phone supports no scheme of protected content");
        }),
        {"native_finalize", "()V", reinterpret_cast<void*>(nothingHere)},
        {"release", "()V", reinterpret_cast<void*>(nothingHere)},
        NATIVE("isCryptoSchemeSupportedNative", "([B)Z", (JNIEnv*, jclass, jbyteArray) -> jboolean { return false; }),
    };
    add(env, "android/media/MediaCrypto", crypto);
    static const JNINativeMethod effect[] = {
        {"native_init", "()V", reinterpret_cast<void*>(nothing)},
        NATIVE("native_setup", "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;IIILjava/lang/String;[I[Ljava/lang/Object;Landroid/os/Parcel;Z)I",
               (JNIEnv*, jobject, jobject, jstring, jstring, jint, jint, jint, jstring, jintArray, jobjectArray, jobject, jboolean) -> jint {
                   return -5;  // ERROR_INVALID_OPERATION: there are no effects
               }),
        {"native_finalize", "()V", reinterpret_cast<void*>(nothingHere)},
        {"native_release", "()V", reinterpret_cast<void*>(nothingHere)},
        NATIVE("native_query_effects", "()[Ljava/lang/Object;", (JNIEnv* env, jclass) -> jobjectArray {
            return env->NewObjectArray(0, env->FindClass("android/media/audiofx/AudioEffect$Descriptor"), nullptr);
        }),
    };
    add(env, "android/media/audiofx/AudioEffect", effect);
}

}  // namespace

namespace android {
int register_capdroid_media(JNIEnv* env) {
    env->GetJavaVM(&capmedia::vm);
    registerDecoders(env);
    registerFiles(env);
    registerRecorder(env);
    registerProtection(env);
    registerImages(env);
    registerSound(env);
    report(env);
    return 0;
}
}  // namespace android
