package dev.apkbox.bridge;

import android.view.Surface;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Puts decoded pictures on a surface, each at its time: what Android's SurfaceFlinger does with the time of a buffer. It also scales
 * them for a SurfaceView, as apksim shows a surface only in its own size.
 */
final class Painter {
    private static final class Work {
        Codec.Output output;
        boolean timed;
        long time; // of System.nanoTime(), or the picture's own if it is not timed
    }
    private static final int BUSY = -60; // as errno on the Mac: the surface has no room yet

    private final Codec codec;
    private final int degrees;
    private final ArrayDeque<Work> waiting = new ArrayDeque<>();
    private final Thread thread = new Thread(this::run, "apkbox-painter");
    private final Object paint = new Object();
    private long window;        // changes only while nothing is painted
    private Images images;      // or this, for an ImageReader that wants YUV
    private WeakReference<SurfaceView> view = new WeakReference<>(null);
    private Codec.Output shown; // stays, in case that the view changes its size
    private int width, height;  // that it was shown in
    private boolean closing, again;
    volatile boolean cut;
    private final View.OnLayoutChangeListener resized = (v, a, b, c, d, e, f, g, h) -> refresh();

    Painter(Codec codec, Surface surface, int degrees) {
        this.codec = codec;
        this.degrees = degrees;
        images = surface == null ? null : Images.of(surface);
        window = images != null ? 0 : open(surface);
        look(surface);
        thread.setDaemon(true);
        thread.setPriority(Thread.MAX_PRIORITY);
        thread.start();
    }

    private static long open(Surface surface) {
        long window = surface == null || !surface.isValid() ? 0 : Frames.openWindow(surface);
        if (window == 0) throw new IllegalArgumentException("The surface has been released");
        return window;
    }

    void moveTo(Surface surface) {
        Images reader = surface == null ? null : Images.of(surface);
        long to = reader != null ? 0 : open(surface), old;
        synchronized (paint) {
            images = reader;
            old = window;
            window = to;
            look(surface);
        }
        if (old != 0) Frames.closeWindow(old);
    }

    private void look(Surface surface) {
        SurfaceView old = view.get(), now = viewOf(surface);
        if (old == now) return;
        if (old != null) old.post(() -> old.removeOnLayoutChangeListener(resized));
        if (now != null) now.post(() -> now.addOnLayoutChangeListener(resized));
        view = new WeakReference<>(now);
    }

    /** The view that shows a surface, if it is a SurfaceView's. */
    static SurfaceView viewOf(Surface surface) {
        try {
            Object windows = Hidden.run(Hidden.type("android.view.WindowManagerGlobal"), "getInstance");
            for (Object root : ((List<?>) Hidden.get(windows.getClass(), "mViews", windows)).toArray()) {
                SurfaceView found = find((View) root, Hidden.get(Surface.class, "mNativeObject", surface));
                if (found != null) return found;
            }
        } catch (RuntimeException e) { // the views are changing just now
            Bridge.log("could not look for the view of a video", e);
        }
        return null;
    }
    private static SurfaceView find(View in, Object surface) {
        if (in instanceof SurfaceView && surface.equals(Hidden.get(Surface.class, "mNativeObject", ((SurfaceView) in).getHolder().getSurface()))) return (SurfaceView) in;
        if (!(in instanceof ViewGroup)) return null;
        ViewGroup group = (ViewGroup) in;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            SurfaceView found = child == null ? null : find(child, surface);
            if (found != null) return found;
        }
        return null;
    }

    synchronized void add(Codec.Output output, boolean timed, long time) {
        Work work = new Work();
        work.output = output;
        work.timed = timed;
        work.time = time;
        waiting.add(work);
        notifyAll();
    }

    /** Shows the last picture once more, if it needs another size now. */
    synchronized void refresh() {
        again = true;
        notifyAll();
    }

    private void run() {
        while (true) {
            Work now;
            synchronized (this) {
                while (true) {
                    now = waiting.peek();
                    if (now == null) {
                        if (closing || again) break;
                    } else {
                        long left = now.timed && !closing ? now.time - System.nanoTime() : 0;
                        if (left <= 0 || left > 1_000_000_000) break;   // Android shows a picture at once if its time is more than a second away
                        try { TimeUnit.NANOSECONDS.timedWait(this, left); } catch (InterruptedException ignored) { }
                        continue;
                    }
                    try { wait(); } catch (InterruptedException ignored) { }
                }
                again = false;
                if (now == null && closing) return;
                waiting.poll();
                Work next = waiting.peek();
                // Late, and the next one is due as well: nobody would see this one
                if (next != null && (closing || (now.timed && next.timed && next.time <= System.nanoTime()))) {
                    codec.painted(now.output, 0);
                    Codec.drop(now.output);
                    continue;
                }
            }
            if (now == null) {
                SurfaceView in = view.get();
                if (shown != null && in != null && (in.getWidth() != width || in.getHeight() != height)) paint(shown, 0);
                continue;
            }
            boolean there = paint(now.output, now.time);
            codec.painted(now.output, there ? System.nanoTime() : 0);
            if (shown != null) Codec.drop(shown);
            shown = now.output;
        }
    }

    private boolean paint(Codec.Output output, long time) {
        while (true) {
            int e;
            synchronized (paint) {
                if (images != null) e = give(output, time);
                else {
                    SurfaceView in = view.get();
                    width = in == null ? 0 : in.getWidth();
                    height = in == null ? 0 : in.getHeight();
                    e = Frames.show(output.picture, window, Decoder.matrix(output), degrees, width, height, cut, time);
                }
            }
            if (e != BUSY) return e >= 0;
            synchronized (this) {
                if (closing) return false;
                try { wait(5); } catch (InterruptedException ignored) { }
            }
        }
    }

    /** An app that reads the pictures gets every one: the codec waits until there is room. */
    private int give(Codec.Output output, long time) {
        int w = output.about[0], h = output.about[1];
        if (images.format != android.graphics.ImageFormat.YUV_420_888 || images.w != (w + 1 & ~1) || images.h != (h + 1 & ~1)) {
            Bridge.log("an ImageReader of " + images.w + "x" + images.h + " gets no pictures of " + w + "x" + h, null);
            return -1;
        }
        java.nio.ByteBuffer to = images.begin(images.w * images.h * 3 / 2);
        if (to == null) return BUSY;
        Frames.copy(output.picture, to, images.w, images.h, false);
        images.end(time);
        return 0;
    }

    /** Shows the last picture that waits, and lets go of the surface. */
    void close() {
        synchronized (this) {
            closing = true;
            notifyAll();
        }
        boolean interrupted = false;
        while (thread.isAlive()) {
            try { thread.join(); } catch (InterruptedException e) { interrupted = true; }
        }
        if (interrupted) Thread.currentThread().interrupt();
        SurfaceView in = view.get();
        if (in != null) in.post(() -> in.removeOnLayoutChangeListener(resized));
        if (shown != null) Codec.drop(shown);
        shown = null;
        if (window != 0) Frames.closeWindow(window);
        window = 0;
    }
}
