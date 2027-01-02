// What android.opengl's and EGL10's natives ask of the rest of the framework: the window behind a Surface or a SurfaceTexture.
// android_view_Surface.cpp, which has the first on Android, is not here (see app/native/surface.cpp), but what mNativeObject
// points to is a window there too. A SurfaceTexture's is its producer (media_image.cpp).
//
// SurfaceTexture.updateTexImage gives an app no OpenGL texture: ANGLE has no external textures on Metal.
#include <android_runtime/android_graphics_SurfaceTexture.h>
#include <android_runtime/android_view_Surface.h>
#include <gui/Surface.h>
#include <android_runtime/android_hardware_HardwareBuffer.h>

namespace android {

static sp<Surface> at(JNIEnv* env, jobject thiz, const char* type, const char* field) {
    jclass found = env->FindClass(type);
    if (found == nullptr || thiz == nullptr || !env->IsInstanceOf(thiz, found)) {
        env->ExceptionClear();
        return nullptr;
    }
    return sp<Surface>::fromExisting(reinterpret_cast<Surface*>(env->GetLongField(thiz, env->GetFieldID(found, field, "J"))));
}

sp<ANativeWindow> android_view_Surface_getNativeWindow(JNIEnv* env, jobject surface) {
    return at(env, surface, "android/view/Surface", "mNativeObject");
}

sp<Surface> SurfaceTexture_getSurface(JNIEnv* env, jobject texture) {
    return at(env, texture, "android/graphics/SurfaceTexture", "mProducer");
}

// EGLExt's way from a HardwareBuffer to an EGL image: there are no HardwareBuffers, so there is none to hand over
AHardwareBuffer* android_hardware_HardwareBuffer_getNativeHardwareBuffer(JNIEnv*, jobject) {
    return nullptr;
}

}  // namespace android
