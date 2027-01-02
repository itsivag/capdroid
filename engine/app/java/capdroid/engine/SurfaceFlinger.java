package capdroid.engine;

import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;

/** The finished picture of the screen, which crates/surface draws. CapDroid's window gets it by these names. */
class SurfaceFlinger {
    static final boolean sRgba = true;

    static void configure() {}

    /** The first number changes with every picture. */
    static String stats() {
        return "latches=" + shown() + " avg_ms=0";
    }

    /** The buffers that have a picture from here, each with a number of its own: only what has changed is drawn into them. */
    private static final Map<Long, WeakReference<ByteBuffer>> known = new HashMap<>();
    private static long last;

    private static synchronized long id(ByteBuffer of) {
        known.values().removeIf(each -> each.get() == null);
        for (Map.Entry<Long, WeakReference<ByteBuffer>> each : known.entrySet()) {
            if (each.getValue().get() == of) {
                return each.getKey();
            }
        }
        known.put(++last, new WeakReference<>(of));
        return last;
    }

    private static synchronized void forget(ByteBuffer buffer) {
        known.values().removeIf(each -> each.get() == buffer);
    }

    /**
     * The picture that shown() has counted last. What the app drew since then comes with the next one. Nobody else may write into a buffer
     * that is given here again.
     */
    static String nativeCapture(ByteBuffer to) {
        return capture(to, true);
    }

    /** With `shown`, what the display shows. Otherwise, all that was drawn until now. */
    static String capture(ByteBuffer to, boolean shown) {
        int[] size = DeviceConfiguration.displaySizePx();
        if (!shown) {
            forget(to);
        }
        return to.capacity() < size[0] * size[1] * 4 || !draw(to, size[0], size[1], shown, shown ? id(to) : 0) ? null : size[0] + " " + size[1] + " 0";
    }

    static byte[] png() {
        int[] size = DeviceConfiguration.displaySizePx();
        return picture(size[0], size[1]);
    }

    private static native boolean draw(ByteBuffer to, int width, int height, boolean shown, long id);

    /** What is on the screen now, as a PNG file. */
    private static native byte[] picture(int width, int height);

    /** How often the screen has changed. */
    static native long shown();

    /** Waits until shown() is no longer `seen`, for at most so many milliseconds, and returns it. */
    static native long waitShown(long seen, int ms);

    /** Ends the wait in waitShown() early: there is something else to look at, like the bars. */
    static native void nudge();

    /** The refreshes of the display in a second. */
    static native void rate(float rate);

    static native String layers();
}
