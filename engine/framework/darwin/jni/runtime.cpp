// libandroid_runtime.so: registers the native methods of the framework's classes when Java loads it with
// System.loadLibrary("android_runtime"). It does what AndroidRuntime.cpp does on Android, for a process that no zygote made.
//
// Read before that: system properties from $ANDROID_ROOT/build.prop, lines of name=value.
//
// The list follows gRegJNI of AndroidRuntime.cpp. Left out, so that their methods throw UnsatisfiedLinkError:
//   Android's audio, media codecs, midi, tone, ImageReader and ImageWriter: media*.cpp here has its own
//   remote display, camera, DngCreator: no media stack
//   GraphicBuffer, HardwareBuffer: no GPU buffers (SurfaceTexture and TextureView are in media_image.cpp; EGL and GLES are ANGLE's)
//   HwBinder, HwParcel, HidlSupport and friends, NativeHandle: HIDL talks to hardware services
//   ServiceManager, ServiceManagerNative: there is no servicemanager process; Java has to keep its own services
//   Camera, Sensor, Usb, SerialPort, HubEndpoint, ActivityRecognition: no such hardware
//   Zygote, ZygoteCommandBuffer, ZygoteInit's preloading, FuseAppLoop, F2fs, VerityUtils, Linux's kernel
//   Kernel*Reader and BpfTracking, ddm heap, Perfetto, protolog, SecurityLog: profiling and logs of Linux's
//   incremental installs, DataLoader, ObbScanner, Scrypt, Backup*, FullBackup, NativeLibraryHelper, Overlay*: the system's
//   PerformanceHint, UEventObserver, GraphicsEnvironment, GraphicsStats, input window handles,
//   InputQueue, NativeActivity, Activity, ActivityThread, PointerIcon, InputTransferToken, WindowInfos, ScreenCapture,
//   Surface, SurfaceControl, SurfaceSession, BLASTBufferQueue: not here, engine/app/native has its own (libcapdroid_app.so)
//   NetworkUtils (netd), LongMultiStateCounter and LongArrayMultiStateCounter (battery accounting)
//   MotionPredictor (TensorFlow Lite), CameraCompatibilityInfo, DisplayManagerGlobal
#include <android-base/logging.h>
#include <android-base/properties.h>
#include <android_runtime/AndroidRuntime.h>
#include <nativehelper/JNIHelp.h>
#include <SkGraphics.h>

#include <pthread.h>

#include <cstdlib>
#include <fstream>
#include <string>

#include "GraphicsJNI.h"
#include "Properties.h"

// Looking up a class's members initializes it, and Java's initializers call natives: what others look up comes first
#define FIRST(X) \
    X("android/graphics/ColorSpace", register_android_graphics_ColorSpace)

#define GRAPHICS(X) \
    X("android/os/Process", register_android_os_Process) \
    X("android/hardware/SyncFence", register_android_hardware_SyncFence) \
    X("android/os/Binder", register_android_os_Binder) \
    X("android/graphics/Bitmap", register_android_graphics_Bitmap) \
    X("android/graphics/BitmapFactory", register_android_graphics_BitmapFactory) \
    X("android/graphics/BitmapRegionDecoder", register_android_graphics_BitmapRegionDecoder) \
    X("android/graphics/RuntimeXfermode", register_android_graphics_RuntimeXfermode) \
    X("android/graphics/ByteArrayOutputStream", register_android_graphics_ByteBufferStreamAdaptor) \
    X("android/graphics/Camera", register_android_graphics_Camera) \
    X("java/io/OutputStream", register_android_graphics_CreateJavaOutputStreamAdaptor) \
    X("android/graphics/Rect", register_android_graphics_Graphics) \
    X("android/graphics/ImageDecoder", register_android_graphics_ImageDecoder) \
    X("android/graphics/Interpolator", register_android_graphics_Interpolator) \
    X("android/graphics/MaskFilter", register_android_graphics_MaskFilter) \
    X("android/graphics/NinePatch", register_android_graphics_NinePatch) \
    X("android/graphics/PathEffect", register_android_graphics_PathEffect) \
    X("android/graphics/Shader", register_android_graphics_Shader) \
    X("android/graphics/RenderEffect", register_android_graphics_RenderEffect) \
    X("android/graphics/Typeface", register_android_graphics_Typeface) \
    X("android/graphics/YuvImage", register_android_graphics_YuvImage) \
    X("android/graphics/drawable/AnimatedImageDrawable", register_android_graphics_drawable_AnimatedImageDrawable) \
    X("android/media/PublicFormatUtils", register_android_media_PublicFormatUtils)

#define GRAPHICS_IN_ANDROID(X) \
    X("android/graphics/pdf/PdfDocument", register_android_graphics_pdf_PdfDocument) \
    X("android/graphics/Canvas", register_android_graphics_Canvas) \
    X("android/graphics/CanvasProperty", register_android_graphics_CanvasProperty) \
    X("android/graphics/Color", register_android_graphics_Color) \
    X("android/graphics/ColorFilter", register_android_graphics_ColorFilter) \
    X("android/graphics/DrawFilter", register_android_graphics_DrawFilter) \
    X("android/graphics/FontFamily", register_android_graphics_FontFamily) \
    X("android/graphics/Gainmap", register_android_graphics_Gainmap) \
    X("android/graphics/HardwareBufferRenderer", register_android_graphics_HardwareBufferRenderer) \
    X("android/graphics/HardwareRendererObserver", register_android_graphics_HardwareRendererObserver) \
    X("android/graphics/Matrix", register_android_graphics_Matrix) \
    X("android/graphics/Mesh", register_android_graphics_Mesh) \
    X("android/graphics/MeshSpecification", register_android_graphics_MeshSpecification) \
    X("android/graphics/Paint", register_android_graphics_Paint) \
    X("android/graphics/Path", register_android_graphics_Path) \
    X("android/graphics/PathIterator", register_android_graphics_PathIterator) \
    X("android/graphics/PathMeasure", register_android_graphics_PathMeasure) \
    X("android/graphics/Picture", register_android_graphics_Picture) \
    X("android/graphics/Region", register_android_graphics_Region) \
    X("android/graphics/animation/NativeInterpolatorFactory", register_android_graphics_animation_NativeInterpolatorFactory) \
    X("android/graphics/animation/RenderNodeAnimator", register_android_graphics_animation_RenderNodeAnimator) \
    X("android/graphics/drawable/AnimatedVectorDrawable", register_android_graphics_drawable_AnimatedVectorDrawable) \
    X("android/graphics/drawable/VectorDrawable", register_android_graphics_drawable_VectorDrawable) \
    X("android/graphics/fonts/Font", register_android_graphics_fonts_Font) \
    X("android/graphics/fonts/FontFamily", register_android_graphics_fonts_FontFamily) \
    X("android/graphics/text/LineBreaker", register_android_graphics_text_LineBreaker) \
    X("android/graphics/text/MeasuredText", register_android_graphics_text_MeasuredText) \
    X("android/graphics/text/TextRunShaper", register_android_graphics_text_TextShaper) \
    X("android/graphics/text/GraphemeBreak", register_android_graphics_text_GraphemeBreak) \
    X("android/util/PathParser", register_android_util_PathParser) \
    X("android/graphics/RecordingCanvas", register_android_view_DisplayListCanvas) \
    X("android/graphics/RenderNode", register_android_view_RenderNode) \
    X("android/graphics/HardwareRenderer", register_android_view_ThreadedRenderer)

// Those of core/jni, in the order of gRegJNI, and the ones written here
#define CORE(X) \
    X("com/android/internal/os/ApplicationSharedMemory", register_com_android_internal_os_ApplicationSharedMemory) \
    X("com/android/internal/os/RuntimeInit", register_runtime_init) \
    X("com/android/internal/os/ZygoteInit", register_zygote_init) \
    X("android/os/SystemClock", register_android_os_SystemClock) \
    X("android/util/CharsetUtils", register_android_util_CharsetUtils) \
    X("android/util/EventLog", register_android_util_EventLog) \
    X("android/util/Log", register_android_util_Log) \
    X("android/content/res/AssetManager", register_android_content_AssetManager) \
    X("android/content/res/StringBlock", register_android_content_StringBlock) \
    X("android/content/res/XmlBlock", register_android_content_XmlBlock) \
    X("android/content/res/ApkAssets", register_android_content_res_ApkAssets) \
    X("android/text/AndroidCharacter", register_android_text_AndroidCharacter) \
    X("android/text/Hyphenator", register_android_text_Hyphenator) \
    X("android/view/InputDevice", register_android_view_InputDevice) \
    X("android/view/KeyCharacterMap", register_android_view_KeyCharacterMap) \
    X("android/os/SystemProperties", register_android_os_SystemProperties) \
    X("android/os/Parcel", register_android_os_Parcel) \
    X("android/database/CursorWindow", register_android_database_CursorWindow) \
    X("android/database/sqlite/SQLiteConnection", register_android_database_SQLiteConnection) \
    X("android/database/sqlite/SQLiteGlobal", register_android_database_SQLiteGlobal) \
    X("android/database/sqlite/SQLiteDebug", register_android_database_SQLiteDebug) \
    X("android/database/sqlite/SQLiteRawStatement", register_android_database_SQLiteRawStatement) \
    X("android/os/FileObserver", register_android_os_FileObserver) \
    X("android/os/MessageQueue", register_android_os_MessageQueue) \
    X("android/net/LocalSocketImpl", register_android_net_LocalSocketImpl) \
    X("android/os/MemoryFile", register_android_os_MemoryFile) \
    X("android/os/SharedMemory", register_android_os_SharedMemory) \
    X("com/android/internal/os/ClassLoaderFactory", register_com_android_internal_os_ClassLoaderFactory) \
    X("com/android/internal/util/ArrayUtils", register_com_android_internal_util_ArrayUtils) \
    X("com/android/internal/util/VirtualRefBasePtr", register_com_android_internal_util_VirtualRefBasePtr) \
    X("android/view/InputChannel", register_android_view_InputChannel) \
    X("android/view/InputEventReceiver", register_android_view_InputEventReceiver) \
    X("android/view/InputEventSender", register_android_view_InputEventSender) \
    X("android/view/KeyEvent", register_android_view_KeyEvent) \
    X("android/view/MotionEvent", register_android_view_MotionEvent) \
    X("android/view/VelocityTracker", register_android_view_VelocityTracker) \
    X("android/view/VerifiedKeyEvent", register_android_view_VerifiedKeyEvent) \
    X("android/view/VerifiedMotionEvent", register_android_view_VerifiedMotionEvent) \
    X("android/content/res/Configuration", register_android_content_res_Configuration) \
    X("android/animation/PropertyValuesHolder", register_android_animation_PropertyValuesHolder) \
    X("android/os/Trace", register_android_os_Trace) \
    X("android/view/DisplayEventReceiver", register_android_view_DisplayEventReceiver) \
    X("android/os/Debug", register_android_os_Debug) \
    X("android/os/SELinux", register_android_os_SELinux) \
    X("android/util/StatsLog", register_android_util_StatsLog) \
    X("android/app/Activity", register_android_app_Activity) \
    X("android/app/ActivityThread", register_android_app_ActivityThread) \
    X("android/net/TrafficStats", register_android_net_TrafficStats) \
    X("android/app/PropertyInvalidatedCache", register_android_app_PropertyInvalidatedCache) \
    X("android/util/MemoryIntArray", register_android_util_MemoryIntArray) \
    X("android/util/jar/StrictJarFile", register_android_util_jar_StrictJarFile) \
    X("android/content/res/ResourceTimer", register_android_content_res_ResourceTimer) \
    X("android/opengl/Matrix", register_android_opengl_classes) \
    X("android/graphics/TextureLayer", register_android_graphics_TextureLayer) \
    X("android/media/AudioTrack", register_capdroid_media)

// Those of EGL and OpenGL ES, which are declared outside the namespace
#define OPENGL(X) \
    X("com/google/android/gles_jni/EGLImpl", register_com_google_android_gles_jni_EGLImpl) \
    X("com/google/android/gles_jni/GLImpl", register_com_google_android_gles_jni_GLImpl) \
    X("android/opengl/EGL14", register_android_opengl_jni_EGL14) \
    X("android/opengl/EGL15", register_android_opengl_jni_EGL15) \
    X("android/opengl/EGLExt", register_android_opengl_jni_EGLExt) \
    X("android/opengl/GLES10", register_android_opengl_jni_GLES10) \
    X("android/opengl/GLES10Ext", register_android_opengl_jni_GLES10Ext) \
    X("android/opengl/GLES11", register_android_opengl_jni_GLES11) \
    X("android/opengl/GLES11Ext", register_android_opengl_jni_GLES11Ext) \
    X("android/opengl/GLES20", register_android_opengl_jni_GLES20) \
    X("android/opengl/GLES30", register_android_opengl_jni_GLES30) \
    X("android/opengl/GLES31", register_android_opengl_jni_GLES31) \
    X("android/opengl/GLES31Ext", register_android_opengl_jni_GLES31Ext) \
    X("android/opengl/GLES32", register_android_opengl_jni_GLES32)

#define DECLARE(name, function) extern int function(JNIEnv*);
GRAPHICS(DECLARE)
OPENGL(DECLARE)
namespace android {
GRAPHICS_IN_ANDROID(DECLARE)
CORE(DECLARE)
FIRST(DECLARE)
}  // namespace android

namespace android {

JavaVM* AndroidRuntime::mJavaVM;

void AndroidRuntime::onVmCreated(JNIEnv* env) {
    env->GetJavaVM(&mJavaVM);
}

// Nothing makes an AndroidRuntime here; onVmCreated only keeps the VM
static void keep(JNIEnv* env) {
    static struct Host : AndroidRuntime {
        Host() : AndroidRuntime(nullptr, 0) {}
        void onStarted() override {}
    } host;
    host.onVmCreated(env);
}

AndroidRuntime::AndroidRuntime(char* block, const size_t length) : mExitWithoutCleanup(false), mArgBlockStart(block), mArgBlockLength(length) {}
AndroidRuntime::~AndroidRuntime() {}

AndroidRuntime* AndroidRuntime::getRuntime() {
    return nullptr;  // there is no app_process runtime to hand out
}

// Process.setArgV0: the name Activity Monitor cannot be told; the calling thread gets it
void AndroidRuntime::setArgv0(const char* name, bool) {
    pthread_setname_np(name);
}

int AndroidRuntime::registerNativeMethods(JNIEnv* env, const char* className, const JNINativeMethod* methods, int count) {
    return jniRegisterNativeMethods(env, className, methods, count);
}

JavaVM* AndroidRuntime::getJavaVM() {
    return mJavaVM;
}

JNIEnv* AndroidRuntime::getJNIEnv() {
    JNIEnv* env = nullptr;
    return mJavaVM->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_OK ? env : nullptr;
}

// Apps' own native libraries are found by ART alone: there are no linker namespaces to make
int register_com_android_internal_os_ClassLoaderFactory(JNIEnv* env) {
    const JNINativeMethod methods[] = {
            {"createClassloaderNamespace",
             "(Ljava/lang/ClassLoader;ILjava/lang/String;Ljava/lang/String;ZLjava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
             (void*)+[](JNIEnv*, jclass, jobject, jint, jstring, jstring, jboolean, jstring, jstring) -> jstring { return nullptr; }},
    };
    return jniRegisterNativeMethods(env, "com/android/internal/os/ClassLoaderFactory", methods, NELEM(methods));
}

int register_runtime_init(JNIEnv* env) {
    const JNINativeMethod methods[] = {
            {"nativeFinishInit", "()V", (void*)+[](JNIEnv*, jobject) {}},
            {"nativeSetExitWithoutCleanup", "(Z)V", (void*)+[](JNIEnv*, jclass, jboolean) {}},
    };
    return jniRegisterNativeMethods(env, "com/android/internal/os/RuntimeInit", methods, NELEM(methods));
}

int register_zygote_init(JNIEnv* env) {
    const JNINativeMethod methods[] = {{"nativeZygoteInit", "()V", (void*)+[](JNIEnv*, jobject) {}}};
    return jniRegisterNativeMethods(env, "com/android/internal/os/ZygoteInit", methods, NELEM(methods));
}

void startKeeping(JNIEnv* env) { keep(env); }

}  // namespace android

static void loadProperties() {
    const char* root = getenv("ANDROID_ROOT");
    std::ifstream file(std::string(root != nullptr ? root : "/system") + "/build.prop");
    for (std::string line; std::getline(file, line);) {
        const size_t equals = line.find('=');
        if (equals != std::string::npos && line[0] != '#') {
            android::base::SetProperty(line.substr(0, equals), line.substr(equals + 1));
        }
    }
}

extern "C" JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void*) {
    using namespace android;
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        return JNI_ERR;
    }
    startKeeping(env);
    android::base::InitLogging(nullptr, android::base::StderrLogger);
    loadProperties();

    GraphicsJNI::setJavaVM(vm);
    uirenderer::Properties::overrideRenderPipelineType(uirenderer::RenderPipelineType::SkiaCpu);
    SkGraphics::Init();

    // A class that is not there is left out: the boot class path then has no framework, or only a part of it
#define REGISTER(name, function)                  \
    if (jclass c = env->FindClass(name)) {        \
        env->DeleteLocalRef(c);                   \
        if (function(env) < 0) {                  \
            LOG(ERROR) << #function << " failed"; \
            return JNI_ERR;                       \
        }                                         \
    } else {                                      \
        env->ExceptionClear();                    \
        LOG(VERBOSE) << "no class " << name;      \
    }
    CORE(REGISTER)
    FIRST(REGISTER)
    GRAPHICS(REGISTER)
    GRAPHICS_IN_ANDROID(REGISTER)
    OPENGL(REGISTER)
    return JNI_VERSION_1_6;
}
