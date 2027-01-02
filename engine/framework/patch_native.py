"""Changes to Android's source for the native framework libraries: exact replacements, as engine/art/patch.py makes them.

The sources stay untouched: overlay() writes the changed files elsewhere and a clang VFS overlay that puts them in place."""
import json
from pathlib import Path

changes = {}  # path below SOURCE -> [(old, new)]


def change(name, *pairs):
    changes.setdefault(name, []).extend(pairs)


# --- Rust ------------------------------------------------------------------------------------------------------------------------
# Skia and minikin have parts in Rust, which need build tools of Android's. Each has its C++ counterpart, which is used here.
for name in ("SK_CODEC_DECODES_RAW", "SK_FONTMGR_FONTATIONS_AVAILABLE", "SK_TYPEFACE_FACTORY_FONTATIONS"):  # raw: no dng_sdk here
    change("external/skia/mac/include/config/SkUserConfig.h", (f"#define {name}\n", f"// no {name}\n"))
TYPEFACE = "frameworks/base/libs/hwui/utils/TypefaceUtils.cpp"
change(TYPEFACE, ('#include "SkTypeface_fontations.h"\n', '#include "include/core/SkTypeface.h"\n'),
       ("        return SkTypeface_Make_Fontations(std::move(fontData), args);", "        return nullptr;  // Fontations is not built"))
# Minikin's hyphenator exists in both; the flag that picks the Rust one is off.

# --- drawing on the CPU ----------------------------------------------------------------------------------------------------------
# Android's CPU pipeline is for tests on a PC: it takes one buffer, and shows it to nobody. Here every frame goes to the window
# (app/native/surface.cpp), which keeps what is not drawn again, so that only what changed is.
CPU = "frameworks/base/libs/hwui/pipeline/skia/SkiaCpuPipeline"
change(CPU + ".h", ("""        *requireSwap = drawResult.success;
        return *requireSwap;
""", """        *requireSwap = drawResult.success;
        mDrawn = true;
        mBegun = false;
        return *requireSwap && mBuffer != nullptr && mNativeWindow->queueBuffer(mNativeWindow.get(), mBuffer, -1) == 0;
"""), ("    sk_sp<SkSurface> mSurface;\n", "    sk_sp<SkSurface> mSurface;\n    ANativeWindowBuffer* mBuffer = nullptr;\n    bool mDrawn = false;\n    bool mBegun = false;\n"),
       ("bool isSurfaceReady() override { return mSurface.get() != nullptr; }", "bool isSurfaceReady() override { return mNativeWindow.get() != nullptr; }"))
change(CPU + ".cpp", ('#include <system/window.h>\n', '#include <capdroid_frames.h>\n#include <system/window.h>\n'),
       ("    LightingInfo::updateLighting(lightGeometry, lightInfo);\n", """    if (mBegun) {
        const SkIRect drawn = dirty.roundOut();  // as renderFrame clips
        mNativeWindow->perform(mNativeWindow.get(), CAPDROID_WINDOW_KEEP, drawn.fLeft, drawn.fTop, drawn.fRight, drawn.fBottom);
    }
    LightingInfo::updateLighting(lightGeometry, lightInfo);
"""), ("    return Frame(mSurface->width(), mSurface->height(), 0);\n", """    // A window of a layer wants to know what is drawn, as each frame has other memory; one of an ImageReader does not
    bool continues = false;
    mBuffer = nullptr;
    mNativeWindow->perform(mNativeWindow.get(), CAPDROID_WINDOW_BEGIN, &mBuffer, &continues);
    mBegun = mBuffer != nullptr;
    if (!mBegun && mNativeWindow->dequeueBuffer(mNativeWindow.get(), &mBuffer, nullptr) != 0) {
        // Whoever read the window is gone: the frame is drawn for nobody (on a phone ReliableSurface does that)
        mBuffer = nullptr;
        mSurface = SkSurfaces::Raster(SkImageInfo::MakeN32Premul(1, 1));
        mDrawn = false;
        return Frame(1, 1, 0);
    }
    void* pixels = mBuffer->reserved[0];
    SkPixmap now;
    if (!mSurface || !mSurface->peekPixels(&now) || now.addr() != pixels || now.width() != mBuffer->width || now.height() != mBuffer->height) {
        SkImageInfo info = SkImageInfo::Make(mBuffer->width, mBuffer->height, mSurfaceColorType, SkAlphaType::kPremul_SkAlphaType, mSurfaceColorSpace);
        mSurface = SkSurfaces::WrapPixels(info, pixels, mBuffer->stride * info.bytesPerPixel());
        mDrawn = mDrawn && continues;
    }
    return Frame(mBuffer->width, mBuffer->height, mDrawn ? 1 : 0);
"""), ("""    if (surface) {
        ANativeWindowBuffer* buffer;
        surface->dequeueBuffer(surface, &buffer, nullptr);
        int width, height;
        surface->query(surface, NATIVE_WINDOW_WIDTH, &width);
        surface->query(surface, NATIVE_WINDOW_HEIGHT, &height);
        SkImageInfo imageInfo =
                SkImageInfo::Make(width, height, mSurfaceColorType,
                                  SkAlphaType::kPremul_SkAlphaType, mSurfaceColorSpace);
        size_t widthBytes = width * imageInfo.bytesPerPixel();
        void* pixels = buffer->reserved[0];
        mSurface = SkSurfaces::WrapPixels(imageInfo, pixels, widthBytes);
    } else {
        mSurface = sk_sp<SkSurface>();
    }
""", "    mSurface = sk_sp<SkSurface>();\n    mBuffer = nullptr;\n"))

# --- animations of the RenderThread ------------------------------------------------------------------------------------------------
# A spinner, a ripple and an animated image move without the main thread: RenderThread draws them again with each refresh. The host
# build never calls back. This is the phone's renderthread/RenderThread.cpp, except that no AChoreographer tells of a refresh: they
# are at the multiples of the interval, as for the main thread (darwin/jni/vsync.cpp), whose frames tell TimeLord the interval.
change("frameworks/base/libs/hwui/platform/host/renderthread/RenderThread.cpp",
       ("""        processQueue();
        mCacheManager->onThreadIdle();
""", """        processQueue();
        if (!mPendingRegistrationFrameCallbacks.empty() && !mFrameCallbackTaskPending) {
            mFrameCallbacks.insert(mPendingRegistrationFrameCallbacks.begin(), mPendingRegistrationFrameCallbacks.end());
            mPendingRegistrationFrameCallbacks.clear();
        }
        if (!mFrameCallbackTaskPending && !mFrameCallbacks.empty()) requestVsync();
        mCacheManager->onThreadIdle();
"""),
       ("""void RenderThread::postFrameCallback(IFrameCallback* callback) {}

bool RenderThread::removeFrameCallback(IFrameCallback* callback) {
    return false;
}

void RenderThread::pushBackFrameCallback(IFrameCallback* callback) {}
""", """void RenderThread::requestVsync() {
    if (mVsyncRequested) return;
    mVsyncRequested = true;
    const nsecs_t interval = mTimeLord.frameIntervalNanos();
    const nsecs_t next = (systemTime(SYSTEM_TIME_MONOTONIC) / interval + 1) * interval;
    queue().postAt(next, [=, this] { frameCallback(UiFrameInfoBuilder::INVALID_VSYNC_ID, next + interval, next, interval); });
}

void RenderThread::frameCallback(int64_t vsyncId, int64_t frameDeadline, int64_t frameTimeNanos, int64_t frameInterval) {
    mVsyncRequested = false;
    mTimeLord.vsyncReceived(frameTimeNanos, frameTimeNanos, vsyncId, frameDeadline, frameInterval);
    if (mFrameCallbackTaskPending) return;
    mFrameCallbackTaskPending = true;
    // Later than the main thread, whose frame for this refresh moves the animations too
    queue().postAt(frameTimeNanos + (frameDeadline - frameTimeNanos) / 4, [this] { dispatchFrameCallbacks(); });
}

void RenderThread::dispatchFrameCallbacks() {
    mFrameCallbackTaskPending = false;
    std::set<IFrameCallback*> callbacks;
    mFrameCallbacks.swap(callbacks);
    if (callbacks.empty()) return;
    requestVsync();
    for (IFrameCallback* callback : callbacks) callback->doFrame();
}

void RenderThread::postFrameCallback(IFrameCallback* callback) {
    mPendingRegistrationFrameCallbacks.insert(callback);
}

bool RenderThread::removeFrameCallback(IFrameCallback* callback) {
    const size_t erased = mFrameCallbacks.erase(callback) + mPendingRegistrationFrameCallbacks.erase(callback);
    return erased != 0;
}

void RenderThread::pushBackFrameCallback(IFrameCallback* callback) {
    if (mFrameCallbacks.erase(callback)) mPendingRegistrationFrameCallbacks.insert(callback);
}
"""))

# --- TextureView -----------------------------------------------------------------------------------------------------------------
# The host build leaves layers out, as it has no GPU: darwin/hwui draws them from a bitmap instead.
change(CPU + ".h", ('#include "pipeline/skia/SkiaPipeline.h"\n', '#include "DeferredLayerUpdater.h"\n#include "pipeline/skia/SkiaPipeline.h"\n'),
       ("DeferredLayerUpdater* createTextureLayer() override { return nullptr; }",
        "DeferredLayerUpdater* createTextureLayer() override { return new DeferredLayerUpdater(mRenderThread.renderState()); }"))
change("frameworks/base/libs/hwui/renderthread/DrawFrameTask.cpp", ("""#ifdef __ANDROID__
    for (size_t i = 0; i < mLayers.size(); i++) {""", """#if 1
    for (size_t i = 0; i < mLayers.size(); i++) {"""))
change("frameworks/base/libs/hwui/renderthread/RenderProxy.cpp", ("""#ifdef __ANDROID__
    return mRenderThread.queue().runSync([&]() { layer->detachSurfaceTexture(); });""", """#if 1
    return mRenderThread.queue().runSync([&]() { layer->detachSurfaceTexture(); });"""))
change("frameworks/base/libs/hwui/pipeline/skia/SkiaRecordingCanvas.cpp",
       ('#ifdef __ANDROID__ // Layoutlib does not support Layers\n#include "Layer.h"', '#if 1\n#include "Layer.h"'),
       ("""#ifdef __ANDROID__ // Layoutlib does not support Layers
    if (layerUpdater != nullptr) {""", """#if 1
    if (layerUpdater != nullptr) {"""))
# The host pipeline is the CPU one. The functor still has to exist so Chromium can be asked to draw.
change("frameworks/base/libs/hwui/WebViewFunctorManager.h",
       ("""#ifdef __ANDROID__
    sp<SurfaceControl> mSurfaceControl = nullptr;
#endif""",
        """    sp<SurfaceControl> mSurfaceControl = nullptr;"""))
# This engine has no SurfaceFlinger. WebView still draws through its functor; overlays have nowhere to go.
change("frameworks/base/libs/hwui/WebViewFunctorManager.cpp",
       ('#include <gui/SurfaceComposerClient.h>\n', '#include <gui/SurfaceControl.h>\n'),
       ("""        case RenderPipelineType::SkiaGL:
            return RenderMode::OpenGL_ES;
        case RenderPipelineType::SkiaVulkan:
            return RenderMode::Vulkan;""",
        """        case RenderPipelineType::SkiaGL:
        case RenderPipelineType::SkiaCpu:
            return RenderMode::OpenGL_ES;
        case RenderPipelineType::SkiaVulkan:
            return RenderMode::Vulkan;"""),
       ("""        auto* grContext = renderthread::RenderThread::getInstance().getGrContext();
        if (grContext) grContext->resetContext();""",
        """        // This pipeline has no GPU context to reset."""),
       ("""bool WebViewFunctor::prepareRootSurfaceControl() {
    if (!Properties::enableWebViewOverlays) return false;

    renderthread::CanvasContext* activeContext = renderthread::CanvasContext::getActiveContext();
    if (!activeContext) return false;

    sp<SurfaceControl> rootSurfaceControl = activeContext->getSurfaceControl();
    if (!rootSurfaceControl) return false;

    int32_t rgid = activeContext->getSurfaceControlGenerationId();
    if (mParentSurfaceControlGenerationId != rgid) {
        reparentSurfaceControl(reinterpret_cast<ASurfaceControl*>(rootSurfaceControl.get()));
        mParentSurfaceControlGenerationId = rgid;
    }

    return true;
}""",
        """bool WebViewFunctor::prepareRootSurfaceControl() {
    return false;
}"""),
       ("""ASurfaceControl* WebViewFunctor::getSurfaceControl() {
    ATRACE_NAME("WebViewFunctor::getSurfaceControl");
    if (mSurfaceControl != nullptr) {
        return reinterpret_cast<ASurfaceControl*>(mSurfaceControl.get());
    }

    renderthread::CanvasContext* activeContext = renderthread::CanvasContext::getActiveContext();
    LOG_ALWAYS_FATAL_IF(activeContext == nullptr, "Null active canvas context!");

    sp<SurfaceControl> rootSurfaceControl = activeContext->getSurfaceControl();
    LOG_ALWAYS_FATAL_IF(rootSurfaceControl == nullptr, "Null root surface control!");

    mParentSurfaceControlGenerationId = activeContext->getSurfaceControlGenerationId();

    SurfaceComposerClient* client = rootSurfaceControl->getClient().get();
    mSurfaceControl = client->createSurface(
            String8("Webview Overlay SurfaceControl"), 0 /* width */, 0 /* height */,
            // Format is only relevant for buffer queue layers.
            PIXEL_FORMAT_UNKNOWN /* format */, ISurfaceComposerClient::eFXSurfaceBufferState,
            rootSurfaceControl->getHandle());

    activeContext->prepareSurfaceControlForWebview();
    SurfaceComposerClient::Transaction transaction;
    transaction.setLayer(mSurfaceControl, -1).show(mSurfaceControl).apply();
    return reinterpret_cast<ASurfaceControl*>(mSurfaceControl.get());
}""",
        """ASurfaceControl* WebViewFunctor::getSurfaceControl() {
    return nullptr;
}"""),
       ("""void WebViewFunctor::mergeTransaction(ASurfaceTransaction* transaction) {
    ATRACE_NAME("WebViewFunctor::mergeTransaction");
    if (transaction == nullptr) return;
    bool done = false;
    renderthread::CanvasContext* activeContext = renderthread::CanvasContext::getActiveContext();
    // activeContext might be null when called from mCallbacks.removeOverlays()
    if (activeContext != nullptr) {
        done = activeContext->mergeTransaction(transaction, mSurfaceControl);
    }
    if (!done) {
        reinterpret_cast<SurfaceComposerClient::Transaction*>(transaction)->apply();
    }
}""",
        """void WebViewFunctor::mergeTransaction(ASurfaceTransaction*) {
}"""),
       ("""void WebViewFunctor::reparentSurfaceControl(ASurfaceControl* parent) {
    ATRACE_NAME("WebViewFunctor::reparentSurfaceControl");
    if (mSurfaceControl == nullptr) return;

    SurfaceComposerClient::Transaction transaction;
    transaction.reparent(mSurfaceControl, sp<SurfaceControl>::fromExisting(
                                                  reinterpret_cast<SurfaceControl*>(parent)));
    mergeTransaction(reinterpret_cast<ASurfaceTransaction*>(&transaction));
}""",
        """void WebViewFunctor::reparentSurfaceControl(ASurfaceControl*) {
}"""))
# A list pulled beyond its end: see darwin/include/capdroid_stretch.h
change("frameworks/base/libs/hwui/pipeline/skia/RenderNodeDrawable.cpp", ('#include "StretchMask.h"\n', '#include "StretchMask.h"\n#include "capdroid_stretch.h"\n'),
       ("""                sk_sp<SkShader> stretchShader =
                        stretch.getShader(bounds.width(), bounds.height(), snapshotImage, &matrix);
                paint.setShader(stretchShader);
                canvas->drawRect(SkRect::Make(dstBounds), paint);
""", """                if (sk_sp<SkImage> made = stretchOnCpu(stretch, bounds.width(), bounds.height(), snapshotImage,
                                                       {offset.x() - srcBounds.left(), offset.y() - srcBounds.top()}, dstBounds)) {
                    canvas->drawImage(made, dstBounds.left(), dstBounds.top(), sampling, &paint);
                } else {
                    paint.setShader(stretch.getShader(bounds.width(), bounds.height(), snapshotImage, &matrix));
                    canvas->drawRect(SkRect::Make(dstBounds), paint);
                }
"""))
change("frameworks/base/libs/hwui/pipeline/skia/LayerDrawable.cpp", ("#include <shaders/shaders.h>\n", ""), ("if (context == nullptr) {", "if (false) {"))
change("frameworks/base/libs/hwui/jni/android_graphics_TextureLayer.cpp", ("namespace android {\n", "#include <capdroid_frames.h>\nnamespace android {\n"),
       ("""    ASurfaceTexture* surfaceTexture = ASurfaceTexture_fromSurfaceTexture(env, surface);
    layer->setSurfaceTexture(AutoTextureRelease(surfaceTexture, &ASurfaceTexture_release));
""", """    jfieldID field = env->GetFieldID(env->GetObjectClass(surface), "mSurfaceTexture", "J");
    auto* texture = reinterpret_cast<CapdroidTexture*>(env->GetLongField(surface, field));
    texture->incStrong(nullptr);
    layer->setSurfaceTexture(AutoTextureRelease(reinterpret_cast<ASurfaceTexture*>(texture),
                                                [](ASurfaceTexture* t) { reinterpret_cast<CapdroidTexture*>(t)->decStrong(nullptr); }));
"""))

# --- who the app is --------------------------------------------------------------------------------------------------------------
change("frameworks/native/libs/binder/IPCThreadState.cpp", ("#include <binder/IPCThreadState.h>\n", '#include <binder/IPCThreadState.h>\n#include <unistd.h>\n'),
       ("namespace android {\n", "#include <capdroid_identity.h>\nnamespace android {\n"))

# --- input -----------------------------------------------------------------------------------------------------------------------
# macOS has all of these clocks (capdroid_darwin.h)
change("system/core/libutils/Timers.cpp", ("#if defined(__linux__)", "#if 1"))
change("system/core/libutils/SystemClock.cpp", ("#if defined(__linux__)", "#if 1"))
# Input travels over a pair of sockets that keep messages apart. macOS has that for pairs as SOCK_DGRAM only.
change("frameworks/native/libs/input/InputTransport.cpp", ("socketpair(AF_UNIX, SOCK_SEQPACKET, 0, sockets)", "socketpair(AF_UNIX, SOCK_DGRAM, 0, sockets)"))
# The constants from AIDL are asked for on Linux only, and used everywhere.
change("frameworks/native/include/input/Input.h", ('#ifdef __linux__\n#include <android/os/IInputConstants.h>\n#include <android/os/MotionEventFlag.h>\n#endif\n',
                                                   '#include <android/os/IInputConstants.h>\n#include <android/os/MotionEventFlag.h>\n'))

# The surfaces are in libcapdroid_app.so, which is loaded after this: hwui asks for them when the first one is used, not at start.
RENDERER = "frameworks/base/libs/hwui/jni/android_graphics_HardwareRenderer.cpp"
change(RENDERER, ("typedef ANativeWindow* (*ANW_fromSurface)", "#include <dlfcn.h>\ntypedef ANativeWindow* (*ANW_fromSurface)"),
       ('''#ifdef __ANDROID__
    void* handle_ = SharedLib::openSharedLib("libandroid");
#else
    void* handle_ = SharedLib::openSharedLib("libandroid_runtime");
#endif
    fromSurface = (ANW_fromSurface)SharedLib::getSymbol(handle_, "ANativeWindow_fromSurface");
    LOG_ALWAYS_FATAL_IF(fromSurface == nullptr,
                        "Failed to find required symbol ANativeWindow_fromSurface!");
''', '''    fromSurface = [](JNIEnv* env, jobject surface) -> ANativeWindow* {
        static auto find = (ANW_fromSurface)dlsym(RTLD_DEFAULT, "ANativeWindow_fromSurface");
        LOG_ALWAYS_FATAL_IF(find == nullptr, "no ANativeWindow_fromSurface: libcapdroid_app.so is not loaded");
        return find(env, surface);
    };
'''))

# The host build drops the transactions that go with a frame, and so a SurfaceView was never shown. They are applied at once.
change(RENDERER, ("""#ifdef __ANDROID__
    RenderProxy* proxy = reinterpret_cast<RenderProxy*>(ptr);
    auto transaction = reinterpret_cast<SurfaceComposerClient::Transaction*>(transactionPtr);
    proxy->mergeWithNextTransaction(transaction, CC_UNLIKELY(framenumber < 0) ? 0 : framenumber);
#endif
""", """    static auto apply = (void (*)(jlong))dlsym(RTLD_DEFAULT, "capdroid_apply_transaction");
    LOG_ALWAYS_FATAL_IF(apply == nullptr, "no capdroid_apply_transaction: libcapdroid_app.so is not loaded");
    apply(transactionPtr);
"""))

# @CriticalNative: the host build passes these an env and a class, for a JVM that does not know the annotation. ART does.
for name in ("frameworks/base/libs/hwui/jni/graphics_jni_helpers.h", "frameworks/base/core/jni/core_jni_helpers.h"):
    change(name, ("#define CRITICAL_JNI_PARAMS JNIEnv*, jclass\n#define CRITICAL_JNI_PARAMS_COMMA JNIEnv*, jclass,\n",
                  "#define CRITICAL_JNI_PARAMS\n#define CRITICAL_JNI_PARAMS_COMMA\n"))
change("external/conscrypt/common/src/jni/main/include/conscrypt/jniutil.h", ("#define CRITICAL_JNI_PARAMS JNIEnv*, jclass\n#define CRITICAL_JNI_PARAMS_COMMA JNIEnv*, jclass,\n",
                                                                               "#define CRITICAL_JNI_PARAMS\n#define CRITICAL_JNI_PARAMS_COMMA\n"))
change("frameworks/base/libs/hwui/jni/PathIterator.cpp", ("next(env, clazz, iteratorHandle,", "next(iteratorHandle,"))

# A SurfaceTexture's window is asked for itself (darwin/jni/gl.cpp), not made of its producer: there is none.
for name in ("android_opengl_EGL14.cpp", "com_google_android_gles_jni_EGLImpl.cpp"):
    change("frameworks/base/core/jni/" + name, ("#if COM_ANDROID_GRAPHICS_LIBGUI_FLAGS(WB_SURFACETEXTURE)", "#if 1"))
# They include libgui's reader of buffers, which they do not use, and which needs much that is not here.
for name in ("android_opengl_EGL14.cpp", "android_opengl_EGLExt.cpp", "com_google_android_gles_jni_EGLImpl.cpp"):
    change("frameworks/base/core/jni/" + name, ("#include <gui/GLConsumer.h>\n", ""))
# A display's number is an int in macOS's EGL headers, a pointer in Android's.
change("frameworks/base/core/jni/android_opengl_EGL14.cpp",
       ("reinterpret_cast<EGLNativeDisplayType>(display_id)", "static_cast<EGLNativeDisplayType>(display_id)"),
       ("reinterpret_cast<uintptr_t>(EGL_DEFAULT_DISPLAY)", "static_cast<uintptr_t>(EGL_DEFAULT_DISPLAY)"))
# How many times a display was initialized is Android's own libEGL's to know: ANGLE does not count. 0 says so.
change("frameworks/base/core/jni/com_google_android_gles_jni_EGLImpl.cpp", ("#include <private/EGL/display.h>\n", ""),
       ("return android::egl_get_init_count(dpy);", "return 0;"))

# Bitmaps have no HardwareBuffers here.
change("frameworks/base/libs/hwui/apex/android_bitmap.cpp", ("""    AHardwareBuffer* buffer = bitmap->hardwareBuffer();
    if (buffer) {
        AHardwareBuffer_acquire(buffer);
    }
    return buffer;
""", """    return nullptr;
"""))

# --- CursorWindow ----------------------------------------------------------------------------------------------------------------
# Windows go between processes in Parcels, as on Linux.
CURSOR = "frameworks/base/core/jni/android_database_CursorWindow.cpp"
change(CURSOR, *((f"#ifdef __linux__\n{line}", f"#if 1\n{line}") for line in
                 ('#include "android_os_Parcel.h"', "static jlong nativeCreateFromParcel", '        {"nativeCreateFromParcel"')))
WINDOW = "frameworks/base/libs/androidfw/"
change(WINDOW + "CursorWindow.cpp", ("#ifdef __linux__\nstatus_t CursorWindow::createFromParcel", "#if 1\nstatus_t CursorWindow::createFromParcel"))
change(WINDOW + "include/androidfw/CursorWindow.h", ('#ifdef __linux__\n#include "binder/Parcel.h"', '#if 1\n#include "binder/Parcel.h"'),
       ("#ifdef __linux__\n    static status_t createFromParcel", "#if 1\n    static status_t createFromParcel"))


def cut(source, name, first, after, instead=""):
    """Removes from the first text up to the second one, which stays."""
    text = (source / name).read_text()
    change(name, (text[text.index(first):text.index(after)], instead))


def parcels(source):
    """hwui puts bitmaps and regions in Parcels on Linux only. libbinder is here too (native.py builds libbinder_ndk beside it)."""
    jni = "frameworks/base/libs/hwui/jni/"
    for name, mark in (("Bitmap.cpp", "#ifdef __linux__"), ("Region.cpp", "#ifdef __linux__"), ("ScopedParcel.cpp", "#ifdef __linux__"),
                       ("ScopedParcel.h", "#ifdef __linux__"), ("Gainmap.cpp", "#ifdef __ANDROID__")):
        changes.pop(jni + name, None)  # overlay() may run again
        text = (source / jni / name).read_text()
        change(jni + name, (text, text.replace(mark, "#if 1")))
    # A large bitmap goes in shared memory: Linux's is a memfd with seals. Here it is what libcutils gives on a PC, a removed file,
    # which nothing can seal against writing.
    cut(source, jni + "Bitmap.cpp", "        fd.reset(syscall(__NR_memfd_create", "        // Workaround b/149851140", """        fd.reset(ashmem_create_region(ashmemId.c_str(), size));
        if (fd.get() < 0) {
            return STATUS_NO_MEMORY;
        }

        ssize_t written = write(fd.get(), data, size);
        if (written != size) {
            return STATUS_NO_MEMORY;
        }

""")


change("frameworks/native/libs/binder/ndk/ibinder.cpp", ("    binder->asABBinder()->setMinSchedulerPolicy(policy, priority);\n",
                                                        '    LOG_ALWAYS_FATAL("macOS has none of Linux\'s scheduling policies");\n'))


def overlay(source, out):
    parcels(source)
    hyphenator = "frameworks/minikin/libs/minikin/Hyphenator.cpp"
    changes.pop(hyphenator, None)
    change(hyphenator, ('#include "minikin_cxx_bridge.rs.h"\n', ""),
           ("    if (features::rust_hyphenator()) {\n        return new HyphenatorRust(patternData, dataSize, minPrefix, minSuffix, locale);\n    }\n", ""))
    cut(source, hyphenator, "class HyphenatorRust : public Hyphenator {", "// static\nHyphenator* Hyphenator::loadBinary(")
    cut(source, hyphenator, "Hyphenator* Hyphenator::loadBinaryForRust(", "// static\nHyphenator* HyphenatorCXX::loadBinary(",
        "Hyphenator* Hyphenator::loadBinaryFromPath(const std::string&, size_t, size_t, const std::string&) {\n    return nullptr;  // only the Rust one reads files itself\n}\n\n")

    wrong, roots = [], []
    for name, pairs in changes.items():
        text = (source / name).read_text()
        for old, new in pairs:
            n = text.count(old)
            if n != 1:
                wrong.append(f"{name}: found {n} times, not once:\n{old}")
            text = text.replace(old, new)
        to = out / name
        to.parent.mkdir(parents=True, exist_ok=True)
        if not to.exists() or to.read_text() != text:
            to.write_text(text)
        roots.append({"name": str(source / name), "type": "file", "external-contents": str(to)})
    if wrong:
        raise SystemExit("\n".join(wrong))
    yaml = out / "overlay.json"
    out.mkdir(parents=True, exist_ok=True)
    yaml.write_text(json.dumps({"version": 0, "use-external-names": False, "roots": roots}))
    return yaml
