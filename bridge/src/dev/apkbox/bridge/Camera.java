package dev.apkbox.bridge;

import android.content.pm.FeatureInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Point;
import android.hardware.camera2.CaptureRequest;
import android.hardware.display.DisplayManager;
import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.SystemClock;
import android.view.Display;
import android.view.Surface;
import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * A camera. apksim has none, and no camera service. This is one inside the app: Android's camera classes find it under the
 * service's name, and it puts pictures into the surfaces that the app gives it. There are two, on the back and on the front,
 * as many apps want one of them and CameraX wants both. They show the same.
 */
final class Camera {
    /** Where the pictures come from. */
    interface Source {
        /** What the camera sees now, upright, or null if there is none yet. It may be the same bitmap again. */
        Bitmap picture();
        void open();
        void close();
    }

    static final boolean TALK = System.getenv("APKBOX_CAMERA_LOG") != null; // for tests
    private static final String BACK = "0", FRONT = "1";
    private static final int PRIVATE = 34, YUV = 35, BLOB = 33; // the system's own names for formats
    static final int[][] SIZES = {{1920, 1080}, {1440, 1080}, {1280, 960}, {1280, 720}, {1024, 768}, {960, 720}, {800, 600}, {720, 480}, {640, 480}, {640, 360}, {352, 288}, {320, 240},
        {176, 144}};
    private static final int W = SIZES[0][0], H = SIZES[0][1], JPEG_BYTES = W * H * 3 / 2;
    private static final long FRAME = 1_000_000_000 / 30;
    private static final int LISTENER_PRESENT = 1;

    static final float MOST = 8; // zoom

    /** An app's camera. There is one at a time, for the old interface (OldCamera) and the new one together. */
    interface Client {
        /** Another has opened it. */
        void evicted();
    }

    static Source source;
    private static Client open;

    /** Makes this the camera's only client. */
    static void take(Client client) {
        Client before;
        synchronized (Camera.class) {
            before = open;
            open = client;
        }
        if (before != null) before.evicted();
        source.open();
    }

    static void leave(Client client) {
        source.close();
        synchronized (Camera.class) { if (open == client) open = null; }
    }

    static boolean allowed() { return Hidden.app().checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED; }

    /** What Android's camera service says when it refuses something. */
    private static RuntimeException refuse(int why, String what) { return (RuntimeException) Hidden.make(Hidden.type("android.os.ServiceSpecificException"), why, what); }
    private static final int DENIED = 1, WRONG = 3;

    /** An app's own code finds no camera, instead of a list that is not there. The library that is loaded first is the one for all. */
    static void withoutNdk(String folder) {
        try {
            Bridge.load(folder, "libcamera2ndk.so");
        } catch (LinkageError | RuntimeException | java.io.IOException e) {
            Bridge.log("there is no camera library for apps' own code", e);
        }
    }

    static void install(Source from) {
        source = from;
        Sockets.camera(Meta.class);
        Images.install();
        // apksim says that there is no camera service. Java treats this as a constant, so it is changed where it is kept.
        Class<?> global = Hidden.type("android.hardware.camera2.CameraManager$CameraManagerGlobal"), memory = Hidden.type("jdk.internal.misc.Unsafe");
        long where = ((Integer) Hidden.run(Hidden.field(global, "sCameraServiceDisabled"), "getOffset")).longValue();
        Hidden.call(memory, "putBoolean", Hidden.call(memory, "getUnsafe", null, new Class<?>[0]), new Class<?>[] {Object.class, long.class, boolean.class}, global, where, false);
        Binder ours = new Binder();
        ours.attachInterface((IInterface) proxy("android.hardware.ICameraService", Camera::service, ours), "android.hardware.ICameraService");
        @SuppressWarnings("unchecked") Map<String, IBinder> cache = (Map<String, IBinder>) Hidden.get(Hidden.type("android.os.ServiceManager"), "sCache", null);
        cache.put("media.camera", ours);
        Sockets.oldCamera(OldCamera.class);
        new Thread(Camera::tellFeatures, "apkbox-features").start();
    }

    private static final List<String> FEATURES = Arrays.asList("android.hardware.camera", "android.hardware.camera.any", "android.hardware.camera.front");

    /** Whether this is a feature that the phone has thanks to this class. */
    static boolean has(String feature) { return source != null && FEATURES.contains(feature); }

    /** Tells the app's own process, which gets a table of all of Android's features just before it loads the app. */
    private static void tellFeatures() {
        try {
            Class<?> type = Hidden.type("android.content.pm.SystemFeaturesCache");
            while (!(Boolean) Hidden.run(type, "hasInstance")) Thread.sleep(1);
            Object cache = Hidden.run(type, "getInstance");
            int[] versions = (int[]) Hidden.get(cache.getClass(), "mSdkFeatureVersions", cache);
            for (String name : FEATURES) {
                int at = (Integer) Hidden.run(android.content.pm.PackageManager.class, "maybeGetSdkFeatureIndex", name);
                if (at >= 0) versions[at] = 0;
            }
        } catch (LinkageError | RuntimeException | InterruptedException e) { // another version of Android, which asks the package manager
            Bridge.log("the table of features stays as it is", e);
        }
    }

    /** Adds them to the phone's list of features, a ParceledListSlice. */
    static Object addTo(Object features) {
        if (source == null) return features;
        List<FeatureInfo> all = new ArrayList<>();
        for (Object each : (List<?>) Hidden.run(features, "getList")) all.add((FeatureInfo) each);
        for (String name : FEATURES) {
            FeatureInfo feature = new FeatureInfo();
            feature.name = name;
            all.add(feature);
        }
        return Hidden.make(features.getClass(), all);
    }

    private static Object proxy(String type, Hooks.Handler handler, IBinder binder) {
        return Hooks.front(type, (method, args) -> {
            if (method.getName().equals("asBinder")) return binder;
            if (TALK) android.util.Log.i("apkbox-camera", type.replaceAll(".*[.]", "") + "." + method.getName() + " " + Arrays.toString(args));
            Object answer = handler.handle(method, args);
            return answer != null || !method.getReturnType().isPrimitive() ? answer : zero(method.getReturnType());
        });
    }

    private static Object zero(Class<?> type) { return type == void.class ? null : Array.get(Array.newInstance(type, 1), 0); }

    // The service

    private static Object service(Method method, Object[] args) {
        switch (method.getName()) {
            case "getNumberOfCameras": return 2;
            case "addListener": {
                Class<?> type = Hidden.type("android.hardware.CameraStatus");
                Object all = Array.newInstance(type, 2);
                for (String id : new String[] {BACK, FRONT}) {
                    Object status = Hidden.make(type);
                    Hidden.set(type, "cameraId", status, id);
                    Hidden.set(type, "status", status, LISTENER_PRESENT);
                    Hidden.set(type, "unavailablePhysicalCameras", status, new String[0]);
                    Hidden.set(type, "clientPackage", status, "");
                    Array.set(all, id.equals(BACK) ? 0 : 1, status);
                }
                return all;
            }
            case "getCameraCharacteristics":
            case "getSessionCharacteristics": return characteristics((String) args[0]);
            case "getCameraVendorTagDescriptor": return Hidden.make(Hidden.type("android.hardware.camera2.params.VendorTagDescriptor"));
            case "getCameraVendorTagCache": return Hidden.make(Hidden.type("android.hardware.camera2.params.VendorTagDescriptorCache"));
            case "getConcurrentCameraIds": return Array.newInstance(Hidden.type("android.hardware.camera2.utils.ConcurrentCameraIdCombination"), 0);
            case "createDefaultRequest": return request((Integer) args[1]);
            case "isSessionConfigurationWithParametersSupported": return true;
            case "connectDevice": {
                if (!allowed()) throw refuse(DENIED, "Caller \"" + Hidden.self() + "\" cannot open camera \"" + args[1] + "\" without camera permission");
                Device device = new Device(args[0], args[1].equals(FRONT));
                device.begin();
                return device.face;
            }
            // The Mac has no light
            case "setTorchMode":
            case "turnOnTorchWithStrengthLevel":
            case "getTorchStrengthLevel": throw refuse(WRONG, "Camera \"" + args[0] + "\" has no flashlight");
        }
        return null;
    }

    // How the phone is held. The Mac's camera stays upright. In a phone it would turn with the phone, and apps turn its
    // pictures back, so they are turned here first.

    /** How a picture has to be turned to be upright while the phone is held normally. Most phones have it this way. */
    static int turned(boolean front) {
        Point size = new Point();
        Display display = display();
        display.getRealSize(size);
        boolean tall = size.y > size.x == (display.getRotation() % 2 == 0);
        return !tall ? 0 : front ? 270 : 90;
    }

    /** How the display is turned, in degrees. */
    static int held() { return display().getRotation() * 90; }

    private static Display display() { return Hidden.app().getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY); }

    private static Object characteristics(String id) {
        Object it = Meta.make();
        Meta.set(it, "info.supportedHardwareLevel", 2); // LEGACY, as nothing can be set by hand. CameraX then shows the preview in a TextureView, which the graphics chip draws here
        Meta.set(it, "lens.facing", id.equals(FRONT) ? 0 : 1);
        Meta.set(it, "sensor.orientation", turned(id.equals(FRONT)));
        Meta.set(it, "flash.info.available", 0);
        Meta.set(it, "request.availableCapabilities", 0); // BACKWARD_COMPATIBLE
        Meta.set(it, "request.partialResultCount", 1);
        Meta.set(it, "request.pipelineMaxDepth", 4);
        Meta.set(it, "request.maxNumOutputStreams", 0, 3, 1);
        Meta.set(it, "request.maxNumInputStreams", 0);
        Meta.set(it, "sensor.info.activeArraySize", 0, 0, W, H);
        Meta.set(it, "sensor.info.preCorrectionActiveArraySize", 0, 0, W, H);
        Meta.set(it, "sensor.info.pixelArraySize", W, H);
        Meta.set(it, "sensor.info.physicalSize", 3.6f, 2.025f);
        Meta.set(it, "sensor.info.timestampSource", 0);
        Meta.set(it, "sensor.info.colorFilterArrangement", 0);
        Meta.set(it, "sensor.info.exposureTimeRange", 1_000_000L, FRAME);
        Meta.set(it, "sensor.info.maxFrameDuration", 1_000_000_000L);
        Meta.set(it, "sensor.info.sensitivityRange", 100, 800);
        Meta.set(it, "sensor.availableTestPatternModes", 0);
        Meta.set(it, "lens.info.availableApertures", 2f);
        Meta.set(it, "lens.info.availableFocalLengths", 3f);
        Meta.set(it, "lens.info.availableFilterDensities", 0f);
        Meta.set(it, "lens.info.availableOpticalStabilization", 0);
        Meta.set(it, "lens.info.minimumFocusDistance", 0f);
        Meta.set(it, "lens.info.hyperfocalDistance", 0f);
        Meta.set(it, "control.aeAvailableModes", 0, 1);
        Meta.set(it, "control.aeAvailableAntibandingModes", 3);
        Meta.set(it, "control.aeAvailableTargetFpsRanges", 15, 30, 30, 30);
        Meta.set(it, "control.aeCompensationRange", 0, 0);
        Meta.set(it, "control.aeCompensationStep", 0, 1);
        Meta.set(it, "control.aeLockAvailable", 0);
        Meta.set(it, "control.awbLockAvailable", 0);
        Meta.set(it, "control.afAvailableModes", 0);
        Meta.set(it, "control.awbAvailableModes", 0, 1);
        Meta.set(it, "control.availableModes", 0, 1);
        Meta.set(it, "control.availableEffects", 0);
        Meta.set(it, "control.availableSceneModes", 0);
        Meta.set(it, "control.availableVideoStabilizationModes", 0);
        Meta.set(it, "control.maxRegions", 0, 0, 0);
        Meta.set(it, "control.zoomRatioRange", 1f, MOST);
        Meta.set(it, "colorCorrection.availableAberrationModes", 0);
        Meta.set(it, "edge.availableEdgeModes", 0, 1);
        Meta.set(it, "hotPixel.availableHotPixelModes", 0, 1);
        Meta.set(it, "noiseReduction.availableNoiseReductionModes", 0, 1);
        Meta.set(it, "tonemap.availableToneMapModes", 1);
        Meta.set(it, "statistics.info.availableFaceDetectModes", 0);
        Meta.set(it, "statistics.info.maxFaceCount", 0);
        Meta.set(it, "statistics.info.availableHotPixelMapModes", 0);
        Meta.set(it, "statistics.info.availableLensShadingMapModes", 0);
        Meta.set(it, "scaler.availableMaxDigitalZoom", MOST);
        Meta.set(it, "scaler.croppingType", 1);
        Meta.set(it, "sync.maxLatency", -1);
        Meta.set(it, "jpeg.availableThumbnailSizes", 0, 0, 160, 120);
        List<Number> configurations = new ArrayList<>(), durations = new ArrayList<>(), stalls = new ArrayList<>();
        for (int format : new int[] {PRIVATE, YUV, BLOB}) {
            for (int[] size : SIZES) {
                configurations.addAll(Arrays.asList(format, size[0], size[1], 0));
                durations.addAll(Arrays.asList(format, size[0], size[1], FRAME));
                stalls.addAll(Arrays.asList(format, size[0], size[1], format == BLOB ? FRAME : 0L));
            }
        }
        Meta.set(it, "scaler.availableStreamConfigurations", configurations.toArray(new Number[0]));
        Meta.set(it, "scaler.availableMinFrameDurations", durations.toArray(new Number[0]));
        Meta.set(it, "scaler.availableStallDurations", stalls.toArray(new Number[0]));
        String[] requests = {"control.mode", "control.captureIntent", "control.aeMode", "control.aeAntibandingMode", "control.aeLock", "control.aeExposureCompensation",
            "control.aePrecaptureTrigger", "control.aeTargetFpsRange", "control.afMode", "control.afTrigger", "control.awbMode", "control.awbLock", "control.effectMode",
            "control.sceneMode", "control.videoStabilizationMode", "control.zoomRatio", "flash.mode", "jpeg.orientation", "jpeg.quality", "jpeg.thumbnailQuality",
            "jpeg.thumbnailSize", "scaler.cropRegion", "statistics.faceDetectMode", "lens.focalLength", "edge.mode", "noiseReduction.mode"};
        String[] results = Arrays.copyOf(requests, requests.length + 6);
        String[] more = {"control.aeState", "control.afState", "control.awbState", "flash.state", "sensor.timestamp", "lens.state"};
        System.arraycopy(more, 0, results, requests.length, more.length);
        Meta.set(it, "request.availableRequestKeys", boxed(Meta.names(requests)));
        Meta.set(it, "request.availableResultKeys", boxed(Meta.names(results)));
        Meta.set(it, "request.availableCharacteristicsKeys", boxed(Meta.tags(it)));
        return it;
    }

    private static Number[] boxed(int[] all) { return Arrays.stream(all).boxed().toArray(Number[]::new); }

    /** What a request says before the app changes it. */
    private static Object request(int template) {
        Object it = Meta.make();
        Meta.set(it, "control.mode", 1);
        Meta.set(it, "control.captureIntent", template);
        Meta.set(it, "control.aeMode", 1);
        Meta.set(it, "control.aeAntibandingMode", 3);
        Meta.set(it, "control.aeLock", 0);
        Meta.set(it, "control.aeExposureCompensation", 0);
        Meta.set(it, "control.aePrecaptureTrigger", 0);
        Meta.set(it, "control.aeTargetFpsRange", template == 3 ? 30 : 15, 30);
        Meta.set(it, "control.afMode", 0);
        Meta.set(it, "control.afTrigger", 0);
        Meta.set(it, "control.awbMode", 1);
        Meta.set(it, "control.awbLock", 0);
        Meta.set(it, "control.effectMode", 0);
        Meta.set(it, "control.sceneMode", 0);
        Meta.set(it, "control.videoStabilizationMode", 0);
        Meta.set(it, "control.zoomRatio", 1f);
        Meta.set(it, "flash.mode", 0);
        Meta.set(it, "jpeg.orientation", 0);
        Meta.set(it, "jpeg.quality", 95);
        Meta.set(it, "jpeg.thumbnailQuality", 85);
        Meta.set(it, "jpeg.thumbnailSize", 0, 0);
        Meta.set(it, "scaler.cropRegion", 0, 0, W, H);
        Meta.set(it, "statistics.faceDetectMode", 0);
        Meta.set(it, "lens.focalLength", 3f);
        Meta.set(it, "edge.mode", 1);
        Meta.set(it, "noiseReduction.mode", 1);
        return it;
    }

    /** An app zooms with CONTROL_ZOOM_RATIO, or with a part of the sensor (SCALER_CROP_REGION), or a part of what the first leaves. The settings get what is used. */
    private static Output.Zoom zoom(Object settings) {
        float ratio = Math.max(1, Math.min(MOST, Meta.number(settings, "control.zoomRatio", 1)));
        int[] part = Meta.ints(settings, "scaler.cropRegion"); // x, y, width, height
        if (part == null || part.length != 4) part = new int[] {0, 0, W, H};
        int w = Math.max((int) (W / MOST), Math.min(W, part[2])), h = Math.max((int) (H / MOST), Math.min(H, part[3]));
        int x = Math.max(0, Math.min(W - w, part[0])), y = Math.max(0, Math.min(H - h, part[1]));
        Meta.set(settings, "control.zoomRatio", ratio);
        Meta.set(settings, "scaler.cropRegion", x, y, w, h);
        float whole = Math.max(1 / MOST, Math.min(w / (float) W, h / (float) H) / ratio);
        return new Output.Zoom(whole, .5f + ((x + w / 2f) / W - .5f) / ratio, .5f + ((y + h / 2f) / H - .5f) / ratio);
    }

    // The camera, while an app has it open

    private static final class Capture {
        final int id, index;
        final long frame;
        final CaptureRequest request;
        final int[] streams, surfaces;
        Capture(int id, int index, long frame, CaptureRequest request) {
            this.id = id;
            this.index = index;
            this.frame = frame;
            this.request = request;
            streams = (int[]) Hidden.get(CaptureRequest.class, "mStreamIdxArray", request);
            surfaces = (int[]) Hidden.get(CaptureRequest.class, "mSurfaceIdxArray", request);
        }
        /** For news that are about no picture. */
        Capture(int id) {
            this.id = id;
            index = 0;
            frame = -1;
            request = null;
            streams = surfaces = null;
        }
        /** The same again. Android has taken the numbers out of the request by now. */
        Capture(Capture again, long frame) {
            id = again.id;
            index = again.index;
            this.frame = frame;
            request = again.request;
            streams = again.streams;
            surfaces = again.surfaces;
        }
    }

    private static final class Device implements Client {
        final Binder binder = new Binder();
        final Object app; // hears about every picture
        final boolean front;
        final Object face = proxy("android.hardware.camera2.ICameraDeviceUser", this::handle, binder);
        final Map<Integer, List<Output>> streams = new TreeMap<>();
        final ArrayDeque<Capture> waiting = new ArrayDeque<>();
        Object[] repeating;
        int repeatingId = -1, nextStream, nextRequest;
        long nextFrame, lastRepeating = -1;
        volatile boolean ended;
        boolean busy;

        Device(Object app, boolean front) {
            this.app = app;
            this.front = front;
        }

        void begin() {
            Camera.take(this);
            Thread thread = new Thread(this::run, "apkbox-camera");
            thread.setDaemon(true);
            thread.start();
        }

        private Object handle(Method method, Object[] args) {
            switch (method.getName()) {
                case "disconnect": disconnect(); return null;
                case "getCaptureResultMetadataQueue": return Hidden.make(Hidden.type("android.hardware.common.fmq.MQDescriptor"));
                case "createDefaultRequest": return request((Integer) args[0]);
                case "getCameraInfo": return characteristics(front ? FRONT : BACK);
                case "isSessionConfigurationSupported":
                case "isPrimaryClient": return true;
                case "createStream": return add(args[0]);
                case "deleteStream": remove((Integer) args[0]); return null;
                case "finalizeOutputConfigurations":
                case "updateOutputConfiguration": set((Integer) args[0], args[1]); return null;
                case "endConfigure": return new int[0];
                case "configureStreams": return configure(args[0]);
                case "submitRequest": return submit(new Object[] {args[0]}, (Boolean) args[1]);
                case "submitRequestList": return submit((Object[]) args[0], (Boolean) args[1]);
                case "cancelRequest": synchronized (this) { return stop(); }
                case "flush": return flush();
                case "waitUntilIdle": idle(); return null;
                case "prepare":
                case "prepare2": tell("onPrepared", args[0]); return null;
            }
            return null;
        }

        void disconnect() {
            synchronized (this) {
                if (ended) return;
                ended = true;
                notifyAll();
            }
            Camera.leave(this);
        }

        @Override public void evicted() {
            disconnect();
            tell("onDeviceError", 0, extras(new Capture(-1))); // ERROR_CAMERA_DISCONNECTED
        }

        private synchronized int add(Object configuration) {
            set(nextStream, configuration);
            return nextStream++;
        }

        @SuppressWarnings("unchecked") private void set(int id, Object configuration) {
            List<Output> outputs = new ArrayList<>();
            for (Surface each : (List<Surface>) Hidden.run(configuration, "getSurfaces")) outputs.add(Output.of(each, front));
            List<Output> before;
            synchronized (this) { before = streams.put(id, outputs); }
            if (before != null) before.forEach(Output::leave);
        }

        private void remove(int id) {
            List<Output> outputs;
            synchronized (this) { outputs = streams.remove(id); }
            if (outputs != null) outputs.forEach(Output::leave);
        }

        private Object configure(Object wanted) {
            Class<?> type = wanted.getClass();
            int[] gone = (int[]) Hidden.get(type, "deletedStreamIds", wanted);
            if (gone != null) for (int id : gone) remove(id);
            Object session = Hidden.get(type, "sessionConfigurationDelta", wanted);
            List<?> added = session == null ? new ArrayList<>() : (List<?>) Hidden.run(session, "getOutputConfigurations");
            Object answer = Hidden.make(Hidden.type("android.hardware.camera2.utils.OutputAndInputStreamIds"));
            Hidden.set(answer.getClass(), "outputStreamIds", answer, added.stream().mapToInt(this::add).toArray());
            Hidden.set(answer.getClass(), "offlineStreamIds", answer, new int[0]);
            Hidden.set(answer.getClass(), "inputStreamId", answer, -1);
            return answer;
        }

        private synchronized Object submit(Object[] requests, boolean repeat) {
            int id = nextRequest++;
            long last;
            if (repeat) {
                last = stop();
                repeating = new Capture[requests.length];
                for (int i = 0; i < requests.length; i++) repeating[i] = new Capture(id, i, 0, (CaptureRequest) requests[i]);
                repeatingId = id;
            } else {
                for (int i = 0; i < requests.length; i++) waiting.add(new Capture(id, i, nextFrame++, (CaptureRequest) requests[i]));
                last = nextFrame - 1;
            }
            notifyAll();
            return Hidden.make(Hidden.type("android.hardware.camera2.utils.SubmitInfo"), id, last);
        }

        /** Ends the repeating request. Returns its last picture's number. */
        private long stop() {
            long last = repeating == null ? -1 : lastRepeating;
            repeating = null;
            repeatingId = -1;
            lastRepeating = -1;
            return last;
        }

        private long flush() {
            long last;
            synchronized (this) { last = stop(); }
            idle();
            return last;
        }

        private synchronized void idle() {
            while (!ended && (busy || !waiting.isEmpty())) {
                try {
                    wait(1000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }

        private void run() {
            long due = SystemClock.elapsedRealtimeNanos();
            int turn = 0;
            boolean told = true; // that it is idle
            for (;;) {
                Capture now = null;
                boolean quiet = false;
                synchronized (this) {
                    busy = false;
                    notifyAll();
                    if (ended) break;
                    if (!waiting.isEmpty()) {
                        now = waiting.poll();
                    } else if (repeating != null) {
                        Capture next = (Capture) repeating[turn++ % repeating.length];
                        lastRepeating = nextFrame;
                        now = new Capture(next, nextFrame++);
                    } else if (told) {
                        try {
                            wait();
                        } catch (InterruptedException e) {
                            return;
                        }
                        continue;
                    } else {
                        quiet = true;
                    }
                    busy = now != null;
                }
                if (quiet) {
                    told = true;
                    tell("onDeviceIdle");
                    continue;
                }
                told = false;
                // The Mac's camera takes a moment to start, and gives nothing while another app is on the screen.
                for (int i = 0; i < 500 && !ended && source.picture() == null; i++) SystemClock.sleep(10);
                try {
                    take(now);
                } catch (RuntimeException e) { // the app has taken a surface away: it hears that the picture failed
                    Bridge.log("a picture failed", e);
                    tell("onDeviceError", 3, extras(now)); // ERROR_CAMERA_REQUEST
                }
                due = Math.max(due + FRAME, SystemClock.elapsedRealtimeNanos() - FRAME);
                long rest = due - SystemClock.elapsedRealtimeNanos();
                if (rest > 0) SystemClock.sleep(rest / 1_000_000);
            }
            synchronized (this) { streams.values().forEach(each -> each.forEach(Output::leave)); }
        }

        private void take(Capture now) {
            long time = System.nanoTime();
            Object settings = Hidden.run(now.request, "getNativeCopy");
            Output.Zoom zoom = zoom(settings);
            Bitmap scene = source.picture();
            tell("onCaptureStarted", extras(now), time);
            for (int i = 0; now.streams != null && i < now.streams.length; i++) {
                List<Output> outputs;
                synchronized (this) { outputs = streams.get(now.streams[i]); }
                if (outputs != null && now.surfaces[i] < outputs.size()) put(outputs.get(now.surfaces[i]), scene, zoom, time, settings);
            }
            Object result = request(1);
            Meta.addAll(result, settings);
            Meta.set(result, "flash.mode", 0); // whatever was asked for
            Meta.set(result, "sensor.timestamp", time);
            Meta.set(result, "control.aeState", 2); // CONVERGED
            Meta.set(result, "control.awbState", 2);
            Meta.set(result, "control.afState", 0);
            Meta.set(result, "flash.state", 0);
            Meta.set(result, "lens.state", 0);
            Class<?> info = Hidden.type("android.hardware.camera2.CameraMetadataInfo");
            tell("onResultReceived", Hidden.call(info, "metadata", null, new Class<?>[] {result.getClass()}, result), extras(now),
                 Array.newInstance(Hidden.type("android.hardware.camera2.impl.PhysicalCaptureResultInfo"), 0));
        }

        private void put(Output to, Bitmap scene, Output.Zoom zoom, long time, Object settings) {
            if (TALK) android.util.Log.i("apkbox-camera", "picture " + to.w + "x" + to.h + (to.images == null ? " to draw" : " in format " + to.images.format));
            if (scene == null) return;
            if (to.images == null) to.show(scene, zoom, to.turnBack());
            else to.fill(scene, zoom, time, Meta.get(settings, "jpeg.orientation", 0), Meta.get(settings, "jpeg.quality", 95));
        }

        private Object extras(Capture of) {
            Object it = Hidden.make(Hidden.type("android.hardware.camera2.impl.CaptureResultExtras"), of.id, of.index, 0, 0, of.frame, 1, -1, null, -1L, -1L, -1L, false, 0L);
            Hidden.set(it.getClass(), "multiResConcurrentReadersStartInfo", it, Array.newInstance(Hidden.type("android.hardware.camera2.impl.MultiResConcurrentReadersStartInfo"), 0));
            return it;
        }

        private void tell(String what, Object... more) {
            try {
                Hidden.run(app, what, more);
            } catch (RuntimeException e) {
                Bridge.log("the camera could not tell the app: " + what, e);
            }
        }
    }

    /** The Mac's camera, which the phone's window has. See screen/camera.swift, also for what is where in the memory. */
    static final class Window implements Source {
        private static final int HEAD = 4096, SLOT = 1920 * 1080 * 4, BYTES = HEAD + 3 * SLOT, ON = 1, NONE = 2;
        private final String door, name;
        private final Source pattern = new Pattern();
        private int line = -1, seen;
        private ByteBuffer memory;
        private Bitmap picture;
        private int[] colours;

        Window(String door, String name) {
            this.door = door;
            this.name = name;
        }

        @Override public synchronized void open() {
            int fd = name == null ? -1 : Sockets.connect(door);
            if (fd < 0) return;     // there is no window
            int[] file = Sockets.write(fd, Arrays.copyOf(name.getBytes(java.nio.charset.StandardCharsets.UTF_8), 128), 128) ? Sockets.take(fd, 1) : null;
            if (file != null) {
                memory = Sockets.map(file[0], BYTES);
                Sockets.close(file[0]);
            }
            if (memory == null) {
                Sockets.close(fd);
                return;
            }
            memory.order(java.nio.ByteOrder.LITTLE_ENDIAN);
            line = fd;
            seen = 0;
        }

        @Override public synchronized void close() {
            if (line < 0) return;
            Sockets.close(line);    // the window turns the camera off
            Sockets.unshare(memory);
            line = -1;
            memory = null;
        }

        @Override public synchronized Bitmap picture() {
            if (line < 0 || memory.getInt(0) == NONE) return pattern.picture();
            if (memory.getInt(0) != ON) return null;
            int now = memory.getInt(4);
            if (now == seen) return picture;
            int w = memory.getInt(8), h = memory.getInt(12), slot = memory.getInt(16);
            if (w <= 0 || h <= 0 || (long) w * h * 4 > SLOT || slot < 0 || slot > 2) return null;
            if (picture == null || picture.getWidth() != w || picture.getHeight() != h) picture = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            memory.position(HEAD + slot * SLOT).limit(HEAD + slot * SLOT + w * h * 4);
            if (Output.blueFirst) {
                picture.copyPixelsFromBuffer(memory);
            } else { // Android's order. The window's bytes, read as little-endian numbers, are the numbers of Android's colours
                if (colours == null || colours.length != w * h) colours = new int[w * h];
                memory.slice().order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(colours);
                picture.setPixels(colours, 0, w, 0, 0, w, h);
            }
            memory.clear();
            seen = now;
            return picture;
        }
    }

    /** Colours that move, without a window or the Mac's camera. */
    static final class Pattern implements Source {
        private int n;
        @Override public void open() {}
        @Override public void close() {}
        private Bitmap picture;
        @Override public Bitmap picture() {
            int w = 1280, h = 720;
            if (picture == null) picture = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(picture);
            Paint paint = new Paint();
            int[] colors = {0xffffffff, 0xffffff00, 0xff00ffff, 0xff00ff00, 0xffff00ff, 0xffff0000, 0xff0000ff, 0xff000000};
            for (int i = 0; i < 8; i++) {
                paint.setColor(colors[i]);
                canvas.drawRect(w * i / 8f, 0, w * (i + 1) / 8f, h, paint);
            }
            paint.setColor(0xff808080);
            float x = w * (n++ % 60) / 60f;
            canvas.drawRect(x, h * 0.45f, x + w / 12f, h * 0.55f, paint);
            return picture;
        }
    }
}
