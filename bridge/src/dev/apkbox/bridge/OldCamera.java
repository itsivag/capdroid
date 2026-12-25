package dev.apkbox.bridge;

import android.graphics.Bitmap;
import android.graphics.SurfaceTexture;
import android.os.SystemClock;
import android.view.Surface;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The camera for apps that use android.hardware.Camera. Android has Java and native code for it; this is the native half, for
 * which apksim only says that there is no camera. oldcamera.c sends its calls here. The errors and their order are Android's
 * (android_hardware_Camera.cpp, and Camera2Client in its camera service).
 */
@SuppressWarnings("deprecation")
final class OldCamera implements Camera.Client {
    private static final Class<?> type = android.hardware.Camera.class;
    private static final Map<Long, OldCamera> all = new ConcurrentHashMap<>();
    private static final AtomicLong next = new AtomicLong(1);
    private static final int ERROR = 1, SHUTTER = 2, FOCUS = 4, PREVIEW = 0x10, RAW = 0x80, JPEG = 0x100; // CAMERA_MSG_ in Android
    private static final int EVICTED = 2, NO_ACCESS = -13;

    private final Object app; // a WeakReference to the app's object
    private final boolean front;
    private Map<String, String> settings = new LinkedHashMap<>();
    private Surface surface;
    private boolean ours; // the surface is made here, from a SurfaceTexture
    private Output output; // for the surface and the preview's size
    private int turn, taking; // clockwise for the preview; what the app wants to hear about its photo
    private boolean preview, callback, buffered, photo, ended;
    private int restriction;
    private final ArrayDeque<byte[]> buffers = new ArrayDeque<>();

    private OldCamera(Object app, boolean front) {
        this.app = app;
        this.front = front;
        StringBuilder sizes = new StringBuilder(), ratios = new StringBuilder("100");
        for (int[] size : Camera.SIZES) sizes.append(sizes.length() == 0 ? "" : ",").append(size[0]).append('x').append(size[1]);
        for (int ratio = 110; ratio <= Camera.MOST * 100; ratio += 10) ratios.append(',').append(ratio);
        String[] start = {
            "preview-size", "1280x720", "preview-size-values", sizes.toString(), "video-size", "1280x720", "video-size-values", sizes.toString(),
            "preferred-preview-size-for-video", "1280x720", "preview-format", "yuv420sp", "preview-format-values", "yuv420sp,yuv420p",
            "preview-frame-rate", "30", "preview-frame-rate-values", "15,30", "preview-fps-range", "15000,30000", "preview-fps-range-values", "(15000,30000),(30000,30000)",
            "picture-size", "1920x1080", "picture-size-values", sizes.toString(), "picture-format", "jpeg", "picture-format-values", "jpeg", "jpeg-quality", "95",
            "jpeg-thumbnail-width", "0", "jpeg-thumbnail-height", "0", "jpeg-thumbnail-quality", "85", "jpeg-thumbnail-size-values", "0x0", "rotation", "0",
            "focus-mode", "fixed", "focus-mode-values", "fixed", "focus-distances", "Infinity,Infinity,Infinity", "max-num-focus-areas", "0", "max-num-metering-areas", "0",
            "whitebalance", "auto", "whitebalance-values", "auto", "effect", "none", "effect-values", "none", "antibanding", "auto", "antibanding-values", "auto",
            "exposure-compensation", "0", "max-exposure-compensation", "0", "min-exposure-compensation", "0", "exposure-compensation-step", "0",
            "auto-exposure-lock-supported", "false", "auto-whitebalance-lock-supported", "false", "zoom-supported", "true", "smooth-zoom-supported", "false", "zoom", "0",
            "max-zoom", String.valueOf(ratios.toString().split(",").length - 1), "zoom-ratios", ratios.toString(), "focal-length", "3.0", "horizontal-view-angle", "61.9",
            "vertical-view-angle", "37.3", "max-num-detected-faces-hw", "0", "max-num-detected-faces-sw", "0", "video-stabilization-supported", "false", "recording-hint", "false",
            "video-snapshot-supported", "false"};
        for (int i = 0; i < start.length; i += 2) settings.put(start[i], start[i + 1]);
    }

    private static OldCamera of(android.hardware.Camera camera) {
        OldCamera it = all.get((Long) Hidden.get(type, "mNativeContext", camera));
        if (it == null) throw new RuntimeException("Camera is being used after Camera.release() was called");
        return it;
    }

    // What Android calls

    static int count() { return Camera.source == null ? 0 : 2; }

    static void info(int id, android.hardware.Camera.CameraInfo info) {
        if (id < 0 || id >= count()) throw new RuntimeException("Fail to get camera info");
        info.facing = id; // both are 0 for the back
        info.orientation = Camera.turned(id == 1);
        info.canDisableShutterSound = true;
    }

    static int open(android.hardware.Camera camera, Object weak, int id) {
        if (id < 0 || id >= count() || !Camera.allowed()) return NO_ACCESS;
        OldCamera it = new OldCamera(weak, id == 1);
        long number = next.getAndIncrement();
        all.put(number, it);
        Hidden.set(type, "mNativeContext", camera, number);
        Camera.take(it);
        Thread thread = new Thread(it::run, "apkbox-camera");
        thread.setDaemon(true);
        thread.start();
        return 0;
    }

    static void release(android.hardware.Camera camera) {
        OldCamera it = all.remove((Long) Hidden.get(type, "mNativeContext", camera));
        if (it != null) it.end();
    }

    private boolean end() {
        synchronized (this) {
            if (ended) return false;
            ended = true;
            notifyAll();
        }
        Camera.leave(this);
        return true;
    }

    @Override public void evicted() { if (end()) tell(ERROR, EVICTED, 0, null); }

    static void check(android.hardware.Camera camera) { of(camera); }

    static void surface(android.hardware.Camera camera, Surface surface) { of(camera).onto(surface, false); }
    static void texture(android.hardware.Camera camera, SurfaceTexture texture) throws IOException {
        OldCamera it = of(camera);
        if (texture != null && texture.isReleased()) throw new IOException("setPreviewTexture failed");
        it.onto(texture == null ? null : new Surface(texture), true);
    }
    private synchronized void onto(Surface now, boolean made) {
        forget();
        if (ours && surface != null) surface.release();
        surface = now;
        ours = made;
        notifyAll();
    }
    private void forget() {
        if (output != null) output.leave();
        output = null;
    }

    /** Only the system's own code uses this one. */
    static void callbackSurface(android.hardware.Camera camera, Surface surface) { if (surface != null) throw new RuntimeException("setPreviewCallbackSurface failed"); }

    static void start(android.hardware.Camera camera) {
        OldCamera it = of(camera);
        synchronized (it) {
            if (it.ended) throw new RuntimeException("startPreview failed");
            it.preview = true;
            it.notifyAll();
        }
    }
    static void stop(android.hardware.Camera camera) {
        OldCamera it = of(camera);
        synchronized (it) { it.preview = false; }
    }
    static boolean previews(android.hardware.Camera camera) {
        OldCamera it = of(camera);
        synchronized (it) { return it.preview && !it.ended; }
    }

    static void callback(android.hardware.Camera camera, boolean on, boolean buffered) {
        OldCamera it = of(camera);
        synchronized (it) {
            it.callback = on;
            it.buffered = buffered;
            if (!on || !buffered) it.buffers.clear();
        }
    }
    static void buffer(android.hardware.Camera camera, byte[] buffer, int what) {
        OldCamera it = of(camera);
        if (buffer != null && what == PREVIEW) synchronized (it) { it.buffers.add(buffer); }
    }

    /** A camera that needs no focusing says at once that it is done. */
    static void focus(android.hardware.Camera camera) {
        if (!previews(camera)) throw new RuntimeException("autoFocus failed");
        of(camera).tell(FOCUS, 1, 0, null);
    }
    static void focusMoves(android.hardware.Camera camera, int on) { of(camera); }

    static void take(android.hardware.Camera camera, int what) {
        OldCamera it = of(camera);
        synchronized (it) {
            if (!it.preview || it.ended || it.photo) throw new RuntimeException("takePicture failed");
            it.preview = false; // until the app starts it again
            it.photo = true;
            it.taking = what;
            it.notifyAll();
        }
    }

    static void turn(android.hardware.Camera camera, int degrees) {
        if (degrees < 0 || degrees > 270 || degrees % 90 != 0) throw new RuntimeException("set display orientation failed");
        of(camera).turn = degrees;
    }
    static boolean sound(android.hardware.Camera camera, boolean on) { of(camera); return true; } // there is none
    static void smoothZoom(android.hardware.Camera camera, int to) { of(camera); throw new RuntimeException("start smooth zoom failed"); }
    static void faces(android.hardware.Camera camera, int type) { of(camera); throw new IllegalArgumentException("invalid face detection type=" + type); }
    static void restrict(android.hardware.Camera camera, int mode) { of(camera).restriction = mode; }
    static int restriction(android.hardware.Camera camera) { return of(camera).restriction; }

    static String get(android.hardware.Camera camera) {
        OldCamera it = of(camera);
        StringBuilder text = new StringBuilder();
        synchronized (it) { it.settings.forEach((name, value) -> text.append(text.length() == 0 ? "" : ";").append(name).append('=').append(value)); }
        return text.toString();
    }

    static void set(android.hardware.Camera camera, String text) {
        OldCamera it = of(camera);
        synchronized (it) {
            Map<String, String> now = new LinkedHashMap<>(it.settings);
            for (String each : text.split(";")) {
                int at = each.indexOf('=');
                if (at > 0) now.put(each.substring(0, at), each.substring(at + 1));
            }
            for (String name : it.settings.keySet()) if (name.endsWith("-values") || name.startsWith("max-")) now.put(name, it.settings.get(name));
            if (it.ended || !it.fine(now, text)) throw new RuntimeException("setParameters failed");
            it.settings = now;
        }
    }

    /** Whether this camera can do that. */
    private boolean fine(Map<String, String> now, String text) {
        for (String name : now.keySet()) {
            String choice = now.get(name + "-values");
            if (choice != null && !name.equals("preview-frame-rate") && !name.equals("preview-fps-range") && !name.equals("video-size") && !Arrays.asList(choice.split(",")).contains(now.get(name))) return false;
        }
        if (!now.getOrDefault("flash-mode", "off").equals("off") || !now.getOrDefault("scene-mode", "auto").equals("auto")) return false;
        for (String none : new String[] {"focus-areas", "metering-areas"}) if (now.containsKey(none) && !now.get(none).startsWith("(0,0,0,0,0)")) return false;
        if (preview && !now.get("preview-size").equals(settings.get("preview-size"))) return false;
        try {
            String[] rates = now.get("preview-fps-range").split(",");
            int from = Integer.parseInt(rates[0].trim()), to = Integer.parseInt(rates[1].trim()), quality = Integer.parseInt(now.get("jpeg-quality"));
            int zoom = Integer.parseInt(now.get("zoom")), rotation = Integer.parseInt(now.get("rotation"));
            return from > 0 && from <= to && quality > 0 && quality <= 100 && zoom >= 0 && zoom <= Integer.parseInt(now.get("max-zoom"))
                && rotation >= 0 && rotation < 360 && rotation % 90 == 0 && Integer.parseInt(now.get("exposure-compensation")) == 0;
        } catch (RuntimeException e) { // not numbers
            return false;
        }
    }

    // The pictures

    private void tell(int what, int first, int second, Object more) { Hidden.run(type, "postEventFromNative", app, what, first, second, more); }

    private int number(String name) { return Integer.parseInt(settings.get(name)); }
    private int[] size(String name) { return Arrays.stream(settings.get(name).split("x")).mapToInt(Integer::parseInt).toArray(); }
    private Output.Zoom zoom() { return new Output.Zoom(100f / Integer.parseInt(settings.get("zoom-ratios").split(",")[number("zoom")]), .5f, .5f); }

    private void run() {
        for (long due = SystemClock.elapsedRealtimeNanos(); ; ) {
            boolean still;
            long frame;
            synchronized (this) {
                // As in Android, a preview without a surface begins once there is one
                while (!ended && !photo && (!preview || surface == null)) {
                    try {
                        wait();
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                if (ended) break;
                still = photo;
                frame = 1_000_000_000_000L / Integer.parseInt(settings.get("preview-fps-range").split(",")[1].trim());
            }
            // The Mac's camera takes a moment to start, and gives nothing while another app is on the screen
            Bitmap scene = Camera.source.picture();
            if (scene == null) {
                SystemClock.sleep(10);
                continue;
            }
            try {
                if (still) shoot(scene); else show(scene);
            } catch (RuntimeException e) { // the app has taken its surface away
                Bridge.log("a picture failed", e);
            }
            due = Math.max(due + frame, SystemClock.elapsedRealtimeNanos() - frame);
            long rest = due - SystemClock.elapsedRealtimeNanos();
            if (rest > 0) SystemClock.sleep(rest / 1_000_000);
        }
        synchronized (this) {
            if (surface != null) onto(null, false);
        }
    }

    private void show(Bitmap scene) {
        byte[] to = null;
        boolean wanted, planes;
        Output now;
        synchronized (this) {
            int[] size = size("preview-size");
            if (!preview || surface == null) return;
            if (output == null || output.w != size[0] || output.h != size[1]) {
                forget();
                output = new Output(surface, size[0], size[1], front);
            }
            now = output;
            if (Camera.TALK) android.util.Log.i("apkbox-camera", "old picture " + now.w + "x" + now.h);
            now.show(scene, zoom(), turn);
            planes = settings.get("preview-format").equals("yuv420p");
            wanted = callback && (!buffered || !buffers.isEmpty());
            if (wanted && buffered) to = buffers.poll();
            if (!buffered) callback = false; // Android asks again for each
        }
        if (!wanted) return;
        ByteBuffer nv21 = ByteBuffer.allocateDirect(now.w * now.h * 3 / 2);
        now.yuv(now.sensed(scene, zoom()), nv21, true);
        int bytes = planes ? yv12(now.w, now.h, nv21, null) : nv21.capacity();
        if (to == null && !buffered) to = new byte[bytes];
        if (to != null && to.length < bytes) to = null; // too small: Android gives the app nothing then
        if (to != null) {
            if (planes) yv12(now.w, now.h, nv21, to); else nv21.get(to, 0, bytes);
        }
        synchronized (this) { if (!preview) return; }
        tell(PREVIEW, 0, 0, to);
    }

    /** The other format that every camera has: each colour by itself, V first, and rows of a multiple of 16 bytes. Returns the size. */
    private static int yv12(int w, int h, ByteBuffer from, byte[] to) {
        int row = (w + 15) / 16 * 16, half = (row / 2 + 15) / 16 * 16, size = row * h + half * h;
        if (to == null) return size;
        for (int y = 0; y < h; y++) {
            from.position(y * w);
            from.get(to, y * row, w);
        }
        for (int y = 0; y < h / 2; y++) for (int x = 0; x < w / 2; x++) {
            to[row * h + y * half + x] = from.get(w * h + y * w + x * 2);
            to[row * h + half * (h / 2) + y * half + x] = from.get(w * h + y * w + x * 2 + 1);
        }
        return size;
    }

    private void shoot(Bitmap scene) {
        int what, turned, quality;
        int[] size;
        Output.Zoom zoom;
        synchronized (this) {
            what = taking;
            size = size("picture-size");
            turned = number("rotation");
            quality = number("jpeg-quality");
            zoom = zoom();
        }
        if ((what & SHUTTER) != 0) tell(SHUTTER, 0, 0, null);
        if ((what & RAW) != 0) tell(RAW, 0, 0, null); // without data, as on most phones
        byte[] file = Output.jpeg(new Output(null, size[0], size[1], front).sensed(scene, zoom), turned, quality);
        synchronized (this) {
            photo = false; // the app may start the preview as soon as it hears of the picture
            if (ended) return;
        }
        if ((what & JPEG) != 0) tell(JPEG, 0, 0, file);
    }
}
