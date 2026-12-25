package dev.apkbox.cameratest;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.media.Image;
import android.media.ImageReader;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;
import android.util.Size;
import android.view.Surface;
import android.view.TextureView;
import java.io.File;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Uses a camera as an app does, and compares colours: red, green, blue, yellow from the top left when upright. */
public class Main extends Activity {
    static final String UPRIGHT = "red green blue yellow", MIRRORED = "green red yellow blue";
    File bus;
    CameraManager cameras;
    TextureView view;
    Handler handler;
    private volatile int frames;
    private int turns;
    private final BlockingQueue<Object> events = new LinkedBlockingQueue<>();

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(view = new TextureView(this));
        bus = new File(getIntent().getStringExtra("bus"));
        HandlerThread thread = new HandlerThread("camera");
        thread.start();
        handler = new Handler(thread.getLooper());
        new Thread(() -> {
            try {
                if (getIntent().hasExtra("crash")) crash();
                else test(getIntent().getStringExtra("mode"));
            } catch (Throwable e) {
                Log.i("CAMERATEST", "FAIL  " + Log.getStackTraceString(e));
            }
            Log.i("CAMERATEST", "done");
            SystemClock.sleep(200);     // for the log
            System.exit(0);
        }).start();
    }

    static void check(String what, Object found, Object expected) {
        boolean ok = expected.equals(found);
        Log.i("CAMERATEST", (ok ? "ok    " + what : "FAIL  " + what + ": " + found + ", expected " + expected));
    }

    private void crash() throws Exception {
        if (getIntent().getStringExtra("crash").equals("old")) {
            while (!view.isAvailable()) SystemClock.sleep(20);
            android.hardware.Camera old = android.hardware.Camera.open(0);
            old.setPreviewTexture(view.getSurfaceTexture());
            old.startPreview();
            SystemClock.sleep(500);
            Runtime.getRuntime().halt(1);
        }
        CameraDevice device = open("0");
        SystemClock.sleep(500);
        Runtime.getRuntime().halt(1);
        device.close();
    }

    private void test(String mode) throws Exception {
        while (!view.isAvailable()) SystemClock.sleep(20);
        cameras = getSystemService(CameraManager.class);
        if (mode.equals("off")) {
            check("no cameras", cameras.getCameraIdList().length + " " + android.hardware.Camera.getNumberOfCameras(), "0 0");
            check("no feature", getPackageManager().hasSystemFeature("android.hardware.camera.any"), false);
            return;
        }
        if (mode.equals("ndk")) {
            // a manager, an empty list that is there, and no camera of any name (-10001: a wrong parameter)
            check("own code: no cameras", Ndk.look(), "manager 0 0 1 -10001 null -10001 null 0");
            check("  and those of Java are there", cameras.getCameraIdList().length, 2);
            return;
        }
        if (mode.equals("denied")) {
            check("without the permission", Old.fails(() -> open("0")) + " " + Old.fails(() -> android.hardware.Camera.open(0)), "SecurityException RuntimeException");
            check("  but the cameras are listed", cameras.getCameraIdList().length + " " + android.hardware.Camera.getNumberOfCameras(), "2 2");
            return;
        }
        check("two cameras", Arrays.toString(cameras.getCameraIdList()), "[0, 1]");
        if (mode.equals("none")) {
            // No window: the test pattern, so that an app that needs a camera goes on.
            check("a picture without a window", shoot("0", ImageFormat.JPEG, new Size(640, 480), 0) != null, true);
            return;
        }
        if (mode.startsWith("old")) {
            new Old(this, mode.charAt(3) - '0').test();
            return;
        }
        if (mode.startsWith("surface")) {
            new Views(this, mode.substring(7)).test();
            return;
        }
        if (mode.startsWith("zoom")) {
            new Zoom(this, mode.substring(4)).test();
            return;
        }
        boolean tall = getResources().getConfiguration().orientation == 1;
        for (String id : new String[] {mode}) {
            boolean front = id.equals("1");
            CameraCharacteristics it = cameras.getCameraCharacteristics(id);
            int sensor = it.get(CameraCharacteristics.SENSOR_ORIENTATION);
            check(id + " facing", it.get(CameraCharacteristics.LENS_FACING), front ? 0 : 1);
            check(id + " sensor", sensor, !tall ? 0 : front ? 270 : 90);
            for (int held : new int[] {0, 90, 270}) {
                turn(held);
                // What Android's documentation says apps have to do
                int turn = (sensor + (front ? held : 360 - held)) % 360;
                for (Size size : new Size[] {new Size(1920, 1080), new Size(640, 480)}) {
                    check(id + " JPEG " + size + " held at " + held, colours(shoot(id, ImageFormat.JPEG, size, turn), 0), UPRIGHT);
                    check(id + " YUV " + size + " held at " + held, colours(shoot(id, ImageFormat.YUV_420_888, size, 0), turn), UPRIGHT);
                }
            }
            turn(0);
            preview(id, front ? MIRRORED : UPRIGHT);
        }
        CameraDevice device = open(mode);
        try {
            ImageReader reader = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 3);
            reader.setOnImageAvailableListener(r -> { Image i = r.acquireLatestImage(); if (i != null) { frames++; i.close(); } }, handler);
            repeat(device, List.of(reader.getSurface()));
            SystemClock.sleep(1000);
            check("about 30 pictures a second (" + frames + ")", frames > 20 && frames < 40, true);
            new File(bus, "paused").createNewFile();
            SystemClock.sleep(300);
            int before = frames;
            SystemClock.sleep(600);
            check("none for an app that is not in front", frames - before, 0);
            new File(bus, "paused").delete();
            SystemClock.sleep(500);
            check("and again when it is", frames > before + 5, true);
        } finally {
            device.close();
        }
    }

    void turn(int degrees) throws Exception {
        java.nio.file.Files.write(new File(bus, "turn" + ++turns).toPath(), (degrees + "\n").getBytes());
        for (int i = 0; i < 100 && getDisplay().getRotation() * 90 != degrees; i++) SystemClock.sleep(30);
        SystemClock.sleep(150);
        check("turned to " + degrees, getDisplay().getRotation() * 90, degrees);
    }

    CameraDevice open(String id) throws Exception {
        if (cameras == null) cameras = getSystemService(CameraManager.class);
        events.clear();
        cameras.openCamera(id, new CameraDevice.StateCallback() {
            @Override public void onOpened(CameraDevice device) { events.add(device); }
            @Override public void onDisconnected(CameraDevice device) { events.add("disconnected"); }
            @Override public void onError(CameraDevice device, int error) { events.add("error " + error); }
        }, handler);
        return (CameraDevice) events.poll(5, TimeUnit.SECONDS);
    }

    CameraCaptureSession session(CameraDevice device, List<Surface> surfaces) throws Exception {
        device.createCaptureSession(surfaces, new CameraCaptureSession.StateCallback() {
            @Override public void onConfigured(CameraCaptureSession session) { events.add(session); }
            @Override public void onConfigureFailed(CameraCaptureSession session) { events.add("not configured"); }
        }, handler);
        return (CameraCaptureSession) events.poll(5, TimeUnit.SECONDS);
    }

    void repeat(CameraDevice device, List<Surface> surfaces) throws Exception {
        CaptureRequest.Builder request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
        for (Surface each : surfaces) request.addTarget(each);
        session(device, surfaces).setRepeatingRequest(request.build(), null, handler);
    }

    private Bitmap shoot(String id, int format, Size size, int turn) throws Exception { return shoot(id, format, size, turn, request -> {}); }

    /** The settings of the last picture. */
    TotalCaptureResult result;

    Bitmap shoot(String id, int format, Size size, int turn, java.util.function.Consumer<CaptureRequest.Builder> with) throws Exception {
        CameraDevice device = open(id);
        try (ImageReader reader = ImageReader.newInstance(size.getWidth(), size.getHeight(), format, 2)) {
            BlockingQueue<Object> taken = new LinkedBlockingQueue<>();
            reader.setOnImageAvailableListener(r -> taken.add(r.acquireNextImage()), handler);
            CaptureRequest.Builder request = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
            request.addTarget(reader.getSurface());
            request.set(CaptureRequest.JPEG_ORIENTATION, turn);
            with.accept(request);
            session(device, List.of(reader.getSurface())).capture(request.build(), new CameraCaptureSession.CaptureCallback() {
                @Override public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest r, TotalCaptureResult it) { result = it; taken.add(it); }
            }, handler);
            Object[] both = {taken.poll(5, TimeUnit.SECONDS), taken.poll(5, TimeUnit.SECONDS)};
            Image image = (Image) (both[0] instanceof Image ? both[0] : both[1]);
            if (image == null) throw new IllegalStateException("no picture from camera " + id);
            Bitmap picture = format == ImageFormat.JPEG ? jpeg(image) : yuv(image);
            image.close();
            return picture;
        } finally {
            device.close();
        }
    }

    private static Bitmap jpeg(Image image) {
        ByteBuffer from = image.getPlanes()[0].getBuffer();
        byte[] bytes = new byte[from.remaining()];
        from.get(bytes);
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
    }

    private static Bitmap yuv(Image image) {
        int w = image.getWidth(), h = image.getHeight();
        Bitmap picture = Bitmap.createBitmap(w / 16, h / 16, Bitmap.Config.ARGB_8888);
        for (int y = 0; y < h / 16; y++) for (int x = 0; x < w / 16; x++) {
            int[] of = new int[3];
            for (int i = 0; i < 3; i++) {
                Image.Plane plane = image.getPlanes()[i];
                int scale = i == 0 ? 16 : 8;
                of[i] = plane.getBuffer().get(y * scale * plane.getRowStride() + x * scale * plane.getPixelStride()) & 255;
            }
            double l = of[0], u = of[1] - 128, v = of[2] - 128;
            picture.setPixel(x, y, 255 << 24 | byteOf(l + 1.402 * v) << 16 | byteOf(l - .344 * u - .714 * v) << 8 | byteOf(l + 1.772 * u));
        }
        return picture;
    }

    private static int byteOf(double value) { return (int) Math.max(0, Math.min(255, value)); }

    private void preview(String id, String expected) throws Exception {
        SurfaceTexture texture = view.getSurfaceTexture();
        texture.setDefaultBufferSize(1280, 720);
        CameraDevice device = open(id);
        try {
            Surface surface = new Surface(texture);
            repeat(device, List.of(surface));
            SystemClock.sleep(800);
            check(id + " preview", colours(shown(), 0), expected);
        } finally {
            device.close();
        }
    }

    /** What the TextureView has. */
    Bitmap shown() throws Exception {
        Bitmap[] shown = new Bitmap[1];
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        runOnUiThread(() -> { shown[0] = view.getBitmap(); done.countDown(); });
        done.await(3, TimeUnit.SECONDS);
        return shown[0];
    }

    /** The colours of the four corners after turning the picture clockwise. */
    static String colours(Bitmap picture, int turn) {
        if (picture == null) return "nothing";
        Matrix matrix = new Matrix();
        matrix.setRotate(turn);
        Bitmap it = turn == 0 ? picture : Bitmap.createBitmap(picture, 0, 0, picture.getWidth(), picture.getHeight(), matrix, false);
        StringBuilder names = new StringBuilder();
        for (double y : new double[] {.25, .75}) for (double x : new double[] {.25, .75}) {
            int p = it.getPixel((int) (it.getWidth() * x), (int) (it.getHeight() * y)), r = p >> 16 & 255, g = p >> 8 & 255, b = p & 255;
            names.append(r > 170 && g > 170 && b < 110 ? "yellow " : r > 170 && g < 110 && b < 110 ? "red " : g > 140 && r < 110 && b < 110 ? "green "
                    : b > 170 && r < 110 && g < 110 ? "blue " : Integer.toHexString(p) + " ");
        }
        return names.toString().trim();
    }
}
