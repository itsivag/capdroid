package dev.apkbox.cameratest;

import android.graphics.Bitmap;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.os.SystemClock;
import android.util.Range;
import android.util.Size;
import android.view.Surface;
import java.util.List;
import java.util.function.Consumer;

/** Zoom, in both ways that camera2 has, for a photo, for frames and for the preview. Zoomed in, the dark edge of the scene is gone. */
final class Zoom {
    private final Main app;
    private final String id;

    Zoom(Main app, String id) {
        this.app = app;
        this.id = id;
    }

    private static void check(String what, Object found, Object expected) { Main.check("zoom: " + what, found, expected); }

    /** The colour in the middle of the scene's upper edge, in a picture that is upright. */
    static boolean edge(Bitmap it) {
        int p = it.getPixel(it.getWidth() / 2, it.getHeight() / 50);
        return (p >> 16 & 255) < 70 && (p >> 8 & 255) < 70 && (p & 255) < 70;
    }

    void test() throws Exception {
        CameraCharacteristics about = app.cameras.getCameraCharacteristics(id);
        Rect all = about.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
        check("range", about.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE), new Range<>(1f, 8f));
        check("old range", about.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM), 8f);
        check("any part", about.get(CameraCharacteristics.SCALER_CROPPING_TYPE), 1);
        int w = all.width(), h = all.height(), sensor = about.get(CameraCharacteristics.SENSOR_ORIENTATION);
        Consumer<CaptureRequest.Builder> none = r -> {}, ratio = r -> r.set(CaptureRequest.CONTROL_ZOOM_RATIO, 2f),
            crop = r -> r.set(CaptureRequest.SCALER_CROP_REGION, new Rect(w / 4, h / 4, w * 3 / 4, h * 3 / 4)),
            // of what the ratio leaves, the quarter at the top left, as the sensor lies in the phone
            both = r -> { ratio.accept(r); r.set(CaptureRequest.SCALER_CROP_REGION, new Rect(0, 0, w / 2, h / 2)); };
        Size size = new Size(1280, 720);
        for (int format : new int[] {ImageFormat.JPEG, ImageFormat.YUV_420_888}) {
            String name = format == ImageFormat.JPEG ? "photo" : "frame";
            int turn = format == ImageFormat.JPEG ? sensor : 0, then = sensor - turn;
            check(name + " with its edge", edge(turned(app.shoot(id, format, size, turn, none), then)), true);
            check("  which is not zoomed", app.result.get(CaptureResult.CONTROL_ZOOM_RATIO), 1f);
            Bitmap it = turned(app.shoot(id, format, size, turn, ratio), then);
            check(name + " by ratio", Main.colours(it, 0) + " " + edge(it), Main.UPRIGHT + " false");
            check("  as the result says", app.result.get(CaptureResult.CONTROL_ZOOM_RATIO), 2f);
            it = turned(app.shoot(id, format, size, turn, crop), then);
            check(name + " by part", Main.colours(it, 0) + " " + edge(it), Main.UPRIGHT + " false");
            check("  as the result says", app.result.get(CaptureResult.SCALER_CROP_REGION), new Rect(w / 4, h / 4, w * 3 / 4, h * 3 / 4));
            it = turned(app.shoot(id, format, size, turn, both), then);
            String corner = sensor == 0 ? "red" : sensor == 90 ? "green" : "blue"; // where the sensor's first pixel is
            check(name + " by both", Main.colours(it, 0), (corner + " ").repeat(4).trim());
        }
        app.shoot(id, ImageFormat.JPEG, size, sensor, r -> { r.set(CaptureRequest.CONTROL_ZOOM_RATIO, 20f); r.set(CaptureRequest.FLASH_MODE, 2); });
        check("not more than there is", app.result.get(CaptureResult.CONTROL_ZOOM_RATIO), 8f);
        check("no torch", app.result.get(CaptureResult.FLASH_MODE) + " " + app.result.get(CaptureResult.FLASH_STATE), "0 0");
        check("no flash", about.get(CameraCharacteristics.FLASH_INFO_AVAILABLE), false);
        check("no torch by itself", Old.fails(() -> app.cameras.setTorchMode(id, true)), "IllegalArgumentException");
        check("features", feature("") + " " + feature(".any") + " " + feature(".front") + " " + feature(".flash") + " " + feature(".autofocus"), "true true true false false");

        app.view.getSurfaceTexture().setDefaultBufferSize(1280, 720);
        CameraDevice device = app.open(id);
        try {
            Surface surface = new Surface(app.view.getSurfaceTexture());
            CameraCaptureSession session = app.session(device, List.of(surface));
            String upright = id.equals("1") ? Main.MIRRORED : Main.UPRIGHT;
            for (Consumer<CaptureRequest.Builder> how : List.of(none, ratio, crop, both)) {
                CaptureRequest.Builder request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                request.addTarget(surface);
                how.accept(request);
                session.setRepeatingRequest(request.build(), null, app.handler);
                SystemClock.sleep(600);
                Bitmap it = app.shown();
                String corner = sensor == 0 ? "red" : sensor == 90 ? "green" : "blue";
                if (how == both) check("preview by both", Main.colours(it, 0), (corner + " ").repeat(4).trim());
                else check("preview " + (how == none ? "whole" : how == ratio ? "by ratio" : "by part"), Main.colours(it, 0) + " " + edge(it), upright + " " + (how == none));
            }
        } finally {
            device.close();
        }
    }

    private boolean feature(String name) { return app.getPackageManager().hasSystemFeature("android.hardware.camera" + name); }

    private static Bitmap turned(Bitmap it, int degrees) {
        if (degrees == 0) return it;
        android.graphics.Matrix matrix = new android.graphics.Matrix();
        matrix.setRotate(degrees);
        return Bitmap.createBitmap(it, 0, 0, it.getWidth(), it.getHeight(), matrix, false);
    }
}
