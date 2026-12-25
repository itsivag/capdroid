package dev.apkbox.bridge;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.util.Size;
import android.view.Surface;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/**
 * Where a camera's pictures go: a surface of the app, or memory. Pictures are drawn as the sensor would see them, which is
 * turned inside a phone, and a preview turns that back as Android's display does.
 */
final class Output {
    static final boolean blueFirst; // in the memory of a picture, which is the graphics library's choice
    static {
        ByteBuffer one = ByteBuffer.allocateDirect(4);
        Bitmap.createBitmap(new int[] {0xff0000ff}, 1, 1, Bitmap.Config.ARGB_8888).copyPixelsToBuffer(one);
        blueFirst = one.get(0) != 0;
    }

    final int w, h; // as the sensor sees it
    final Images images; // or null for a surface that is drawn on
    private final Surface surface; // or null for memory
    private final boolean front;
    private Shown shown;
    private int looked;
    private Bitmap picture;
    private ByteBuffer pixels;

    Output(Surface surface, int w, int h, boolean front) {
        this.surface = surface;
        this.front = front;
        images = surface == null ? null : Images.of(surface);
        this.w = w;
        this.h = h;
    }

    /** For a surface of an app that uses camera2. One to draw on may have any size: the camera takes the size next to it, as Android's does. */
    static Output of(Surface surface, boolean front) {
        Size its = (Size) Hidden.run(Hidden.type("android.hardware.camera2.utils.SurfaceUtils"), "getSurfaceSize", surface);
        int w = its.getWidth(), h = its.getHeight();
        if (Images.of(surface) != null) return new Output(surface, w, h, front);
        int[] best = null;
        for (int[] size : Camera.SIZES) if (best == null || far(size, w, h) < far(best, w, h)) best = size;
        return new Output(surface, best[0], best[1], front);
    }
    private static long far(int[] size, int w, int h) { return (long) (size[0] - w) * (size[0] - w) + (long) (size[1] - h) * (size[1] - h); }

    /** What part of the picture is seen: its size, from 0 to 1, and its middle. */
    static final class Zoom {
        static final Zoom NONE = new Zoom(1, .5f, .5f);
        final float part, x, y;
        Zoom(float part, float x, float y) {
            this.part = part;
            this.x = x;
            this.y = y;
        }
    }

    /**
     * Draws on the surface. `turn` is how the sensor's picture is turned clockwise for it, after a front camera's is mirrored. It then
     * fills the surface, whatever its size.
     */
    synchronized void show(Bitmap scene, Zoom zoom, int turn) {
        Shown view = view();
        if (view != null) view.fit();
        // The graphics chip's canvas does not take another size than the app asked for
        Canvas canvas = view != null ? surface.lockCanvas(null) : surface.lockHardwareCanvas();
        try {
            boolean across = turn % 180 != 0;
            canvas.translate(canvas.getWidth() / 2f, canvas.getHeight() / 2f);
            canvas.scale(canvas.getWidth() / (float) (across ? h : w), canvas.getHeight() / (float) (across ? w : h));
            canvas.rotate(turn);
            if (front) canvas.scale(-1, 1);
            canvas.translate(-w / 2f, -h / 2f);
            sense(canvas, scene, zoom);
        } finally {
            surface.unlockCanvasAndPost(canvas);
        }
    }

    /** How a preview is turned for camera2, where the system does it. In a SurfaceView it is always upright; other surfaces take no notice of how the display is turned. */
    int turnBack() {
        int back = Camera.turned(front), held = view() == null ? 0 : Camera.held();
        return Math.floorMod(front ? -back - held : back - held, 360);
    }

    private Shown view() {
        if (shown == null && looked < 30 && surface != null) { // it may be put on the screen a little later
            looked++;
            shown = Shown.of(surface);
        }
        return shown;
    }

    void leave() { if (shown != null) shown.leave(); }

    /** The picture of the sensor, which is this one's from now to the next call. */
    Bitmap sensed(Bitmap scene, Zoom zoom) {
        if (picture == null) picture = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        sense(new Canvas(picture), scene, zoom);
        return picture;
    }

    /** Fills w by h with what the sensor sees. What does not fit is cut off on both sides. */
    private void sense(Canvas canvas, Bitmap scene, Zoom zoom) {
        int turn = front ? -Camera.turned(true) - Camera.held() : Camera.held() - Camera.turned(false);
        boolean across = turn % 180 != 0;
        float scale = Math.max((across ? h : w) / (float) scene.getWidth(), (across ? w : h) / (float) scene.getHeight());
        canvas.save();
        canvas.translate(w / 2f, h / 2f);
        canvas.scale(1 / zoom.part, 1 / zoom.part);
        canvas.translate(w * (.5f - zoom.x), h * (.5f - zoom.y));
        canvas.rotate(turn);
        canvas.scale(scale, scale);
        canvas.drawBitmap(scene, -scene.getWidth() / 2f, -scene.getHeight() / 2f, new Paint(Paint.FILTER_BITMAP_FLAG));
        canvas.restore();
    }

    /** The picture as YUV. `vFirst`: V before U, as in NV21. */
    void yuv(Bitmap from, ByteBuffer to, boolean vFirst) {
        if (pixels == null) pixels = ByteBuffer.allocateDirect(w * h * 4);
        pixels.clear();
        from.copyPixelsToBuffer(pixels);
        Sockets.yuv(pixels, to, w, h, blueFirst, vFirst);
    }

    static byte[] jpeg(Bitmap picture, int turn, int quality) {
        if (turn % 360 != 0) {
            Matrix matrix = new Matrix();
            matrix.setRotate(turn);
            picture = Bitmap.createBitmap(picture, 0, 0, picture.getWidth(), picture.getHeight(), matrix, true);
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        picture.compress(Bitmap.CompressFormat.JPEG, quality, bytes);
        return bytes.toByteArray();
    }

    /** For an ImageReader. */
    synchronized void fill(Bitmap scene, Zoom zoom, long time, int turn, int quality) {
        Bitmap now = sensed(scene, zoom);
        ByteBuffer to;
        if (images.format == ImageFormat.YUV_420_888) {
            to = images.begin(w * h * 3 / 2);
            if (to == null) return;
            yuv(now, to, false);
        } else {
            byte[] file = jpeg(now, turn, quality);
            to = images.begin(file.length);
            if (to == null) return;
            to.clear();
            to.put(file);
        }
        images.end(time);
    }
}
