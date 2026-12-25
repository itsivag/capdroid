package dev.apkbox.bridge;

import android.graphics.ImageFormat;
import android.media.Image;
import android.media.ImageReader;
import android.view.Surface;
import java.lang.ref.WeakReference;
import java.lang.reflect.Array;
import java.lang.reflect.Executable;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * The pictures of an ImageReader. In apksim, only what draws can put a picture into one: its surface takes no YUV and no JPEG.
 * So those two kinds of ImageReader get their pictures from here. loader.c asks here first, for every ImageReader, and goes on
 * with apksim's own function for the others.
 */
final class Images {
    private static final Map<ImageReader, Images> readers = new WeakHashMap<>();
    private static final Map<Surface, Images> surfaces = new WeakHashMap<>();
    private static final Class<?> imageType = Hidden.type("android.media.ImageReader$SurfaceImage"), planeType = Hidden.type("android.media.ImageReader$SurfaceImage$SurfacePlane");
    private static final int OK = 0, NONE = 1, TOO_MANY = 2, NOT_OURS = -1; // the first three are ImageReader's

    final int format, w, h; // as in ImageFormat
    private final WeakReference<ImageReader> reader;
    private final int most;
    private final ArrayDeque<Frame> ready = new ArrayDeque<>(), free = new ArrayDeque<>();
    private final Map<Long, Frame> taken = new HashMap<>(); // that the app has
    private long next = 1;
    private boolean closed;

    private static final class Frame {
        ByteBuffer bytes;
        int length;
        long time;
    }

    private Images(ImageReader reader) {
        this.reader = new WeakReference<>(reader);
        format = reader.getImageFormat();
        w = reader.getWidth();
        h = reader.getHeight();
        most = reader.getMaxImages();
    }

    static void install() {
        String[][] all = {{"nativeGetSurface"}, {"nativeImageSetup"}, {"nativeReleaseImage"}, {"nativeClose"}, {"nativeDetachImage"}};
        String[] image = {"nativeCreatePlanes", "nativeGetWidth", "nativeGetHeight", "nativeGetFormat", "nativeGetFenceFd", "nativeGetHardwareBuffer"};
        Class<?>[][] takes = {{}, {Image.class}, {Image.class}, {}, {Image.class, boolean.class}, {int.class, int.class, long.class}, {}, {}, {int.class}, {}, {}};
        long[] methods = new long[takes.length];
        for (int i = 0; i < methods.length; i++) {
            Object method = i < all.length ? Hidden.method(ImageReader.class, all[i][0], takes[i]) : Hidden.method(imageType, image[i - all.length], takes[i]);
            methods[i] = (Long) Hidden.get(Executable.class, "artMethod", method);
        }
        if (!Sockets.images(Images.class, methods)) throw new IllegalStateException("ImageReader is different in this version");
    }

    /** The pictures that go to a surface, or null if it is one to draw on. */
    static Images of(Surface surface) {
        synchronized (readers) { return surfaces.get(surface); }
    }

    /** Where to write the next picture of this many bytes. Null if the app still has all that it asked for: then this picture is left out. */
    synchronized ByteBuffer begin(int bytes) {
        if (closed || ready.size() + taken.size() >= most) return null;
        Frame frame = free.poll();
        if (frame == null) frame = new Frame();
        if (frame.bytes == null || frame.bytes.capacity() < bytes) frame.bytes = ByteBuffer.allocateDirect(bytes);
        frame.length = bytes;
        now = frame;
        return frame.bytes;
    }
    private Frame now;

    void end(long time) {
        synchronized (this) {
            now.time = time;
            ready.add(now);
            now = null;
        }
        ImageReader to = reader.get();
        if (to != null) Hidden.call(ImageReader.class, "postEventFromNative", null, new Class<?>[] {Object.class}, new WeakReference<>(to));
    }

    // Called by loader.c

    static void made(ImageReader reader, Surface surface) {
        int format = reader.getImageFormat();
        if (format != ImageFormat.YUV_420_888 && format != ImageFormat.JPEG) return;
        synchronized (readers) {
            Images images = readers.computeIfAbsent(reader, Images::new);
            surfaces.put(surface, images);
        }
    }

    private static Images of(Object reader) {
        synchronized (readers) { return readers.get(reader); }
    }
    private static Images from(Object image) { return of(Hidden.get(imageType, "this$0", image)); }
    private static long id(Object image) { return (Long) Hidden.get(imageType, "mNativeBuffer", image); }

    static int setup(Object reader, Object image) {
        Images from = of(reader);
        if (from == null) return NOT_OURS;
        synchronized (from) {
            if (from.taken.size() >= from.most) return TOO_MANY;
            Frame frame = from.ready.poll();
            if (frame == null) return NONE;
            long id = from.next++;
            from.taken.put(id, frame);
            Hidden.set(imageType, "mNativeBuffer", image, id);
            Hidden.set(imageType, "mTimestamp", image, frame.time);
            return OK;
        }
    }

    static boolean release(Object reader, Object image) {
        Images from = of(reader);
        if (from == null) return false;
        synchronized (from) {
            Frame frame = from.taken.remove(id(image));
            if (frame != null) from.free.add(frame);
            Hidden.set(imageType, "mNativeBuffer", image, 0L);
        }
        return true;
    }

    static void close(Object reader) {
        Images from = of(reader);
        if (from == null) return;
        synchronized (from) {
            from.closed = true;
            from.ready.clear();
            from.free.clear();
            from.taken.clear();
        }
    }

    static boolean ours(Object reader) { return of(reader) != null; }

    static Object planes(Object image) {
        Images from = from(image);
        if (from == null) return null;
        Frame frame;
        synchronized (from) { frame = from.taken.get(id(image)); }
        if (frame == null) throw new IllegalStateException("Image is already closed");
        int size = from.w * from.h;
        // The image frees its buffers when it is closed, so it gets its own buffers for our memory
        if (from.format == ImageFormat.JPEG) return planes(image, new int[] {0, 0}, frame, new int[] {0, frame.length});
        return planes(image, new int[] {from.w, 1, from.w, 2, from.w, 2}, frame, new int[] {0, size, size, size / 2 - 1, size + 1, size / 2 - 1});
    }

    private static Object planes(Object image, int[] strides, Frame frame, int[] parts) {
        Object all = Array.newInstance(planeType, strides.length / 2);
        for (int i = 0; i < strides.length; i += 2) {
            Array.set(all, i / 2, Hidden.make(planeType, image, strides[i], strides[i + 1], Sockets.part(frame.bytes, parts[i], parts[i + 1])));
        }
        return all;
    }

    /** The width, height, format and fence, in this order. */
    static int about(Object image, int what) {
        Images from = from(image);
        if (from == null) return Integer.MIN_VALUE;
        return what == 0 ? from.w : what == 1 ? from.h : what == 2 ? from.format : -1;
    }
}
