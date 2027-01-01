// Native code with EGL and OpenGL ES, and the calls whose arguments Android and macOS do not pass alike: glTexSubImage3D and
// glBlitFramebuffer, asked for by name and linked.
#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <android/native_window_jni.h>
#include <jni.h>
#include <stdio.h>

static const char *run(void) {
    static char text[128];
    EGLDisplay display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (!eglInitialize(display, 0, 0)) return "no display";
    const EGLint wanted[] = {EGL_RENDERABLE_TYPE, 0x40 /* ES 3 */, EGL_SURFACE_TYPE, EGL_PBUFFER_BIT, EGL_RED_SIZE, 8, EGL_NONE};
    EGLConfig config;
    EGLint count = 0;
    if (!eglChooseConfig(display, wanted, &config, 1, &count) || !count) return "no config";
    EGLSurface surface = eglCreatePbufferSurface(display, config, (const EGLint[]) {EGL_WIDTH, 4, EGL_HEIGHT, 4, EGL_NONE});
    EGLContext context = eglCreateContext(display, config, EGL_NO_CONTEXT, (const EGLint[]) {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE});
    if (!eglMakeCurrent(display, surface, surface, context)) return "not current";

    GLuint textures[2], frames[2];
    glGenTextures(2, textures);
    glGenFramebuffers(2, frames);
    glBindTexture(GL_TEXTURE_3D, textures[0]);
    glTexImage3D(GL_TEXTURE_3D, 0, GL_RGBA8, 2, 2, 2, 0, GL_RGBA, GL_UNSIGNED_BYTE, 0);
    const unsigned char pixels[16] = {10, 20, 30, 255, 10, 20, 30, 255, 10, 20, 30, 255, 10, 20, 30, 255};
    glTexSubImage3D(GL_TEXTURE_3D, 0, 0, 0, 1, 2, 2, 1, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
    __typeof__(&glTexSubImage3D) named = (__typeof__(&glTexSubImage3D)) eglGetProcAddress("glTexSubImage3D");
    const unsigned char one[4] = {40, 50, 60, 255};
    named(GL_TEXTURE_3D, 0, 0, 0, 1, 1, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, one);
    glBindFramebuffer(GL_READ_FRAMEBUFFER, frames[0]);
    glFramebufferTextureLayer(GL_READ_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, textures[0], 0, 1);
    glBindTexture(GL_TEXTURE_2D, textures[1]);
    glTexStorage2D(GL_TEXTURE_2D, 1, GL_RGBA8, 2, 2);
    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, frames[1]);
    glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, textures[1], 0);
    glBlitFramebuffer(0, 0, 2, 2, 0, 0, 2, 2, GL_COLOR_BUFFER_BIT, GL_NEAREST);
    glBindFramebuffer(GL_READ_FRAMEBUFFER, frames[1]);
    unsigned char first[4] = {0}, last[4] = {0};
    glReadPixels(0, 0, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, first);
    glReadPixels(1, 1, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, last);
    snprintf(text, sizeof text, "%d,%d,%d %d,%d,%d error %d", first[0], first[1], first[2], last[0], last[1], last[2], glGetError());
    eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    eglDestroyContext(display, context);
    eglDestroySurface(display, surface);
    return text;
}

JNIEXPORT jstring JNICALL Java_org_capdroid_test_gles_Main_look(JNIEnv *env, jclass type) {
    return (*env)->NewStringUTF(env, run());
}

// Draws into a window without OpenGL: the upper half red, the lower one blue
JNIEXPORT jint JNICALL Java_org_capdroid_test_gles_Frames_paint(JNIEnv *env, jclass type, jobject surface, jint width, jint height) {
    ANativeWindow *window = ANativeWindow_fromSurface(env, surface);
    ANativeWindow_Buffer to;
    int error = ANativeWindow_setBuffersGeometry(window, width, height, WINDOW_FORMAT_RGBA_8888);
    if (!error) error = ANativeWindow_lock(window, &to, 0);
    if (!error && (to.width != width || to.height != height)) error = 1;
    for (int y = 0; !error && y < height; y++)
        for (int x = 0; x < width; x++) ((unsigned *) to.bits)[y * to.stride + x] = y < height / 2 ? 0xff0000ff : 0xffff0000;
    if (!error) error = ANativeWindow_unlockAndPost(window);
    ANativeWindow_release(window);
    return error;
}
