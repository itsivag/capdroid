package dev.apkbox.cameratest;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageFormat;
import android.graphics.SurfaceTexture;
import android.hardware.Camera;
import android.os.SystemClock;
import android.util.Log;
import android.view.SurfaceHolder;
import java.io.File;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** The camera as apps use it that are older than camera2. */
@SuppressWarnings("deprecation")
final class Old {
    private final Main app;
    private final int id;
    private final boolean front;
    private Camera camera;
    private final BlockingQueue<Object> heard = new LinkedBlockingQueue<>();

    Old(Main app, int id) {
        this.app = app;
        this.id = id;
        front = id == 1;
    }

    private static void check(String what, Object found, Object expected) { Main.check("old: " + what, found, expected); }

    interface Risky { void run() throws Exception; }
    static String fails(Risky what) {
        try {
            what.run();
            return "nothing";
        } catch (Exception e) {
            return e.getClass().getSimpleName();
        }
    }
    private Object next() throws Exception { return heard.poll(5, TimeUnit.SECONDS); }

    void test() throws Exception {
        check("two cameras", Camera.getNumberOfCameras(), 2);
        Camera.CameraInfo info = new Camera.CameraInfo();
        Camera.getCameraInfo(id, info);
        boolean tall = app.getResources().getConfiguration().orientation == 1;
        check("facing", info.facing, id);
        check("orientation", info.orientation, !tall ? 0 : front ? 270 : 90);
        check("no third camera", fails(() -> Camera.open(2)), "RuntimeException");
        check("no information about it", fails(() -> Camera.getCameraInfo(2, info)), "RuntimeException");

        camera = id == 0 ? Camera.open() : Camera.open(id);
        camera.setErrorCallback((error, c) -> heard.add("error " + error));
        Camera.Parameters it = camera.getParameters();
        check("a size to choose", it.getSupportedPreviewSizes().stream().anyMatch(s -> s.width == 640 && s.height == 480), true);
        check("a photo size", it.getSupportedPictureSizes().stream().anyMatch(s -> s.width == 1920 && s.height == 1080), true);
        check("formats", it.getSupportedPreviewFormats(), List.of(ImageFormat.NV21, ImageFormat.YV12));
        check("focus", it.getSupportedFocusModes() + " " + it.getFocusMode(), "[fixed] fixed");
        check("no flash", it.getSupportedFlashModes() + " " + it.getFlashMode(), "null null");
        int[] range = new int[2];
        it.getPreviewFpsRange(range);
        check("speed", range[0] + "-" + range[1] + " of " + it.getSupportedPreviewFpsRange().size(), "15000-30000 of 2");
        check("zoom", it.isZoomSupported() + " " + it.getZoomRatios().size() + " " + it.getZoomRatios().get(it.getMaxZoom()), "true " + (it.getMaxZoom() + 1) + " 800");
        check("nothing to focus on", it.getMaxNumFocusAreas(), 0);
        it.setFlashMode(Camera.Parameters.FLASH_MODE_TORCH);
        Camera.Parameters torch = it;
        check("no torch", fails(() -> camera.setParameters(torch)), "RuntimeException");
        it = camera.getParameters();
        it.setPreviewSize(641, 480);
        Camera.Parameters odd = it;
        check("no odd size", fails(() -> camera.setParameters(odd)), "RuntimeException");
        check("no focus without a preview", fails(() -> camera.autoFocus(null)), "RuntimeException");
        check("no photo without a preview", fails(() -> camera.takePicture(null, null, null)), "RuntimeException");

        SurfaceTexture texture = app.view.getSurfaceTexture();
        for (int held : new int[] {0, 90, 270}) {
            app.turn(held);
            // As Android's documentation says
            int turn = front ? (360 - (info.orientation + held) % 360) % 360 : (info.orientation - held + 360) % 360;
            it = camera.getParameters();
            it.setPreviewSize(1280, 720);
            it.setPictureSize(1280, 720);
            it.setRotation(front ? (info.orientation + held) % 360 : (info.orientation - held + 360) % 360);
            camera.setParameters(it);
            camera.setDisplayOrientation(turn);
            texture = app.view.getSurfaceTexture();
            camera.setPreviewTexture(texture);
            camera.startPreview();
            SystemClock.sleep(600);
            check("preview held at " + held, Main.colours(app.shown(), 0), front ? Main.MIRRORED : Main.UPRIGHT);
            check("photo held at " + held, Main.colours(photo(), 0), Main.UPRIGHT);
            camera.stopPreview();
        }
        app.turn(0);

        it = camera.getParameters();
        it.setPreviewSize(640, 480);
        camera.setParameters(it);
        camera.setPreviewTexture(new SurfaceTexture(10)); // of nobody, as scanners do
        camera.setOneShotPreviewCallback((data, c) -> heard.add(data));
        camera.startPreview();
        byte[] frame = (byte[]) next();
        check("NV21 has its size", frame == null ? null : frame.length, 640 * 480 * 3 / 2);
        check("NV21", Main.colours(nv21(frame, 640, 480), info.orientation), Main.UPRIGHT);
        SystemClock.sleep(300);
        check("only one", heard.size(), 0);
        camera.setPreviewCallback((data, c) -> heard.add(data));
        SystemClock.sleep(1000);
        camera.setPreviewCallback(null);
        SystemClock.sleep(100);
        int n = heard.size();
        check("about 30 a second (" + n + ")", n > 20 && n < 40, true);
        heard.clear();
        byte[] mine = new byte[640 * 480 * 3 / 2];
        camera.addCallbackBuffer(mine);
        camera.setPreviewCallbackWithBuffer((data, c) -> heard.add(data));
        check("in the app's buffer", next() == mine, true);
        SystemClock.sleep(200);
        check("and none without one", heard.size(), 0);
        camera.addCallbackBuffer(mine);
        check("but with it again", next() == mine, true);
        camera.setPreviewCallbackWithBuffer(null);
        camera.stopPreview();
        it.setPreviewFormat(ImageFormat.YV12);
        it.setPreviewSize(720, 480);
        camera.setParameters(it);
        camera.setOneShotPreviewCallback((data, c) -> heard.add(data));
        camera.startPreview();
        frame = (byte[]) next();
        check("YV12", frame == null ? null : frame.length, 720 * 480 + 2 * 368 * 240);
        camera.autoFocus((good, c) -> heard.add("focus " + good));
        check("focus", next(), "focus true");
        it.setRotation(info.orientation); // held normally again
        it.setZoom(10); // twice as large: 100, 110 …
        camera.setParameters(it);
        SystemClock.sleep(200);
        check("zoom is kept", camera.getParameters().getZoom(), 10);
        Bitmap near = photo();
        check("photo while zoomed", Main.colours(near, 0) + " " + Zoom.edge(near), Main.UPRIGHT + " false");

        new File(app.bus, "paused").createNewFile();
        camera.startPreview();
        SystemClock.sleep(300);
        camera.setPreviewCallback((data, c) -> heard.add(data));
        heard.clear();
        SystemClock.sleep(400);
        check("none for an app that is not in front", heard.size(), 0);
        new File(app.bus, "paused").delete();
        check("and again when it is", next() != null, true);
        camera.setPreviewCallback(null);
        SystemClock.sleep(100);
        heard.clear();

        Camera first = camera;
        camera = Camera.open(id);
        check("another takes the camera", next(), "error " + Camera.CAMERA_ERROR_EVICTED);
        check("the first is over", fails(first::startPreview), "RuntimeException");
        first.release();
        camera.release();
        camera.release();
        check("released", fails(() -> camera.getParameters()), "RuntimeException");
    }

    private Bitmap photo() throws Exception {
        heard.clear();
        camera.takePicture(() -> heard.add("shutter"), (data, c) -> heard.add("raw " + data), (data, c) -> heard.add(data));
        String order = next() + ", " + next();
        if (!order.equals("shutter, raw null")) Log.i("CAMERATEST", "FAIL  old: a photo begins with " + order);
        byte[] file = (byte[]) next();
        return file == null ? null : BitmapFactory.decodeByteArray(file, 0, file.length);
    }

    private static Bitmap nv21(byte[] from, int w, int h) {
        java.io.ByteArrayOutputStream file = new java.io.ByteArrayOutputStream();
        new android.graphics.YuvImage(from, ImageFormat.NV21, w, h, null).compressToJpeg(new android.graphics.Rect(0, 0, w, h), 90, file);
        return BitmapFactory.decodeByteArray(file.toByteArray(), 0, file.size());
    }

    /** What a scanner of 2015 does: a SurfaceView, a size of its own, and frames. */
    void view(SurfaceHolder holder, int held) throws Exception {
        camera = Camera.open(id);
        Camera.CameraInfo info = new Camera.CameraInfo();
        Camera.getCameraInfo(id, info);
        camera.setDisplayOrientation(front ? (720 - info.orientation - held) % 360 : (info.orientation - held + 360) % 360);
        camera.setPreviewDisplay(holder);
        camera.startPreview();
        SystemClock.sleep(800);
    }
    void close() { camera.release(); }
}
