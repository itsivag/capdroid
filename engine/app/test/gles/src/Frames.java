package org.capdroid.test.gles;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.media.Image;
import android.media.ImageReader;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.PixelCopy;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import java.nio.ByteBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** How frames get from EGL to a surface: all kinds of colours, another size, frames that are kept, and who reads them. */
public class Frames extends Activity implements SurfaceHolder.Callback {
    private SurfaceView view;
    private volatile int width, height;
    private volatile CountDownLatch resized = new CountDownLatch(1);

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        view = new SurfaceView(this);
        view.getHolder().addCallback(this);
        setContentView(view);
        new Thread(() -> {
            try {
                all();
            } catch (Throwable e) {
                Log.i("GLESTEST", "frames: " + Log.getStackTraceString(e));
            }
            Log.i("GLESTEST", "frames: end");
        }).start();
    }

    @Override public void surfaceCreated(SurfaceHolder holder) {}
    @Override public void surfaceDestroyed(SurfaceHolder holder) {}
    @Override public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
        width = w;
        height = h;
        resized.countDown();
    }

    static native int paint(Surface on, int width, int height);

    private static void say(String what, boolean fine) {
        Log.i("GLESTEST", "frames: " + what + ": " + (fine ? "fine" : "WRONG"));
    }

    private void all() throws Exception {
        resized.await(10, TimeUnit.SECONDS);
        int[][] kinds = {{8, 8, 8, 8, 0}, {8, 8, 8, 0, 0}, {5, 6, 5, 0, 0}, {8, 8, 8, 8, 4}};
        for (int[] kind : kinds) {
            String name = "" + kind[0] + kind[1] + kind[2] + kind[3] + (kind[4] > 0 ? " with samples" : "");
            try (Drawing d = new Drawing(view.getHolder().getSurface(), kind)) {
                boolean fine = true;
                for (int i = 0; i < 7; i++) {
                    d.halves(i % 2 == 0, width, height);
                    d.swap();
                    fine &= halves(copy(width, height), i % 2 == 0);
                }
                say(name, fine);
            }
        }
        try (Drawing d = new Drawing(view.getHolder().getSurface(), kinds[0])) {
            d.halves(true, width, height);
            d.swap();
            resized = new CountDownLatch(1);
            runOnUiThread(() -> view.getHolder().setFixedSize(300, 200));
            resized.await(10, TimeUnit.SECONDS);
            d.swap(); // the last one in the old size
            d.halves(false, 300, 200);
            d.swap();
            say("another size", width == 300 && height == 200 && halves(copy(300, 200), false));

            // The app's own framebuffer stays bound over a swap, and the window's is another one afterwards
            int[] made = new int[2];
            GLES20.glGenFramebuffers(1, made, 0);
            GLES20.glGenTextures(1, made, 1);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, made[1]);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, 16, 16, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
            d.halves(true, 300, 200);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, made[0]);
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, made[1], 0);
            d.swap();
            int[] bound = new int[1];
            GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, bound, 0);
            GLES20.glClearColor(1, 1, 1, 1);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            say("a framebuffer of the app", bound[0] == made[0] && halves(copy(300, 200), true));
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);

            boolean keeps = EGL14.eglSurfaceAttrib(d.display, d.surface, EGL14.EGL_SWAP_BEHAVIOR, EGL14.EGL_BUFFER_PRESERVED);
            if (keeps) {
                d.halves(false, 300, 200);
                d.swap();
                boolean fine = true;
                for (int i = 0; i < 4; i++) { // only a corner is drawn
                    GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
                    GLES20.glScissor(0, 0, 10, 10);
                    GLES20.glClearColor(1, 1, 1, 1);
                    GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
                    GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
                    d.swap();
                    Bitmap got = copy(300, 200);
                    fine &= halves(got, false) && got.getPixel(5, 195) == 0xffffffff;
                }
                say("a frame that is kept", fine);
            } else {
                EGL14.eglGetError();
                say("a frame that is kept is refused", true);
            }
        }
        try (ImageReader reader = ImageReader.newInstance(64, 32, PixelFormat.RGBA_8888, 2); Drawing d = new Drawing(reader.getSurface(), kinds[0])) {
            boolean fine = true;
            for (int i = 0; i < 4; i++) {
                d.halves(i % 2 == 0, 64, 32);
                d.swap();
                try (Image image = reader.acquireNextImage()) {
                    Image.Plane plane = image.getPlanes()[0];
                    ByteBuffer bytes = plane.getBuffer();
                    int red = bytes.get(4 * plane.getRowStride() + 4 * 20) & 0xff, blue = bytes.get(4 * plane.getRowStride() + 4 * 20 + 2) & 0xff;
                    fine &= red == (i % 2 == 0 ? 255 : 0) && blue == (i % 2 == 0 ? 0 : 255);
                }
            }
            say("an ImageReader", fine);
        }
        System.loadLibrary("glestest");
        say("native code without OpenGL", paint(view.getHolder().getSurface(), 100, 50) == 0 && halves(copy(100, 50), true));
    }

    /** The upper half red and the lower one blue, or the other way round. */
    private static boolean halves(Bitmap got, boolean redOnTop) {
        int x = got.getWidth() / 2, h = got.getHeight(), top = redOnTop ? 0xffff0000 : 0xff0000ff, low = redOnTop ? 0xff0000ff : 0xffff0000;
        return got.getPixel(x, 1) == top && got.getPixel(x, h / 2 - 2) == top && got.getPixel(x, h / 2 + 2) == low && got.getPixel(x, h - 2) == low
                && got.getPixel(got.getWidth() - 1, 1) == top;
    }

    private Bitmap copy(int w, int h) throws InterruptedException {
        Bitmap to = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        CountDownLatch done = new CountDownLatch(1);
        PixelCopy.request(view.getHolder().getSurface(), to, result -> {
            if (result != PixelCopy.SUCCESS) Log.i("GLESTEST", "frames: PixelCopy says " + result);
            done.countDown();
        }, new Handler(Looper.getMainLooper()));
        done.await(10, TimeUnit.SECONDS);
        return to;
    }

    private static final class Drawing implements AutoCloseable {
        final EGLDisplay display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        final EGLContext context;
        final EGLSurface surface;

        Drawing(Surface on, int[] kind) {
            EGL14.eglInitialize(display, new int[1], 0, new int[1], 0);
            EGLConfig[] found = new EGLConfig[64];
            int[] count = new int[1];
            EGL14.eglChooseConfig(display, new int[] {EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                    EGL14.EGL_NONE}, 0, found, 0, found.length, count, 0);
            EGLConfig config = null;
            int[] names = {EGL14.EGL_RED_SIZE, EGL14.EGL_GREEN_SIZE, EGL14.EGL_BLUE_SIZE, EGL14.EGL_ALPHA_SIZE, EGL14.EGL_SAMPLES};
            for (int i = 0; i < count[0] && config == null; i++) {
                boolean same = true;
                for (int n = 0; n < names.length; n++) {
                    int[] value = new int[1];
                    EGL14.eglGetConfigAttrib(display, found[i], names[n], value, 0);
                    same &= value[0] == kind[n];
                }
                if (same) config = found[i];
            }
            if (config == null) throw new IllegalStateException("no such config");
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, new int[] {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
            surface = EGL14.eglCreateWindowSurface(display, config, on, new int[] {EGL14.EGL_NONE}, 0);
            if (!EGL14.eglMakeCurrent(display, surface, surface, context)) throw new IllegalStateException("eglMakeCurrent: " + EGL14.eglGetError());
        }

        void halves(boolean redOnTop, int width, int height) {
            GLES20.glClearColor(redOnTop ? 0 : 1, 0, redOnTop ? 1 : 0, 1);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
            GLES20.glScissor(0, height / 2, width, height);
            GLES20.glClearColor(redOnTop ? 1 : 0, 0, redOnTop ? 0 : 1, 1);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
        }

        void swap() {
            if (!EGL14.eglSwapBuffers(display, surface)) throw new IllegalStateException("eglSwapBuffers: " + EGL14.eglGetError());
            int error = GLES20.glGetError();
            if (error != 0) throw new IllegalStateException("OpenGL: " + error);
        }

        @Override public void close() {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            EGL14.eglDestroySurface(display, surface);
            EGL14.eglDestroyContext(display, context);
            EGL14.eglTerminate(display);
        }
    }
}
