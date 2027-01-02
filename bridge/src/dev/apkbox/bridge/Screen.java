package dev.apkbox.bridge;

import android.os.SystemClock;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * The direct line between this app and capdroid's window, at INSTANCE.screen in the bus folder. The window sends touches,
 * which go where apksim puts those from its own window: nobody waits for the app to handle them. The app's display goes
 * to the window through shared memory as soon as something was drawn. (apksim's control socket answers a touch when the
 * app is done with it, and packs every picture as a PNG.)
 *
 * From the window, 24 bytes each: a kind of touch as in apksim's InputDispatcher, x, y, two more numbers, and how many
 * microseconds ago it happened. Mouse has three kinds more. NEXT says that the last picture is copied, and SHOW that the user swiped from an edge
 * where a bar is hidden (x is 1 for the status bar, 2 for the navigation bar). VOLUME sets a stream (x) to y. To the window, 16 bytes each: width,
 * height, where in the memory the picture starts, and flags. With NEW, the memory's file follows. The flags also say how
 * the bars are: see Bars. If the width is 0, it is about the volume: which one, how loud, and of how much, negative if
 * the panel should not come up. If the width is -1, the height says how many rectangles follow, 16 bytes each (left, top, right,
 * bottom): there, the gesture for Back belongs to the app. See Exclusion.
 */
final class Screen {
    private static final int NEXT = 100, SHOW = 101, VOLUME = 102, NEW = 1, RGBA = 2;
    // Now and then without a sign that anything was drawn, but rarely once all is quiet: macOS keeps the memory that the graphics card
    // needed, some hundred MB, for as long as it has work.
    private static final long LOOK = 500_000_000, QUIET = 3_000_000_000L, LOOK_QUIET = 15_000_000_000L;

    static void watch(String folder, String name) {
        Thread thread = new Thread(() -> {
            int door = Sockets.listen(new File(folder, name + ".screen").getPath());
            if (door < 0) { Bridge.log("no direct line to the window: error " + -door, null); return; }
            for (int fd; (fd = Sockets.accept(door)) >= 0; ) if (fd > 0) new Screen(fd).start();
        }, "apkbox-screen");
        thread.setDaemon(true);
        thread.start();
    }

    private final int fd;
    private final Class<?> flinger = Hidden.type("com.droidsim.ui.SurfaceFlinger");
    private static Class<?> called;             // the engine's SurfaceFlinger, if its wait can be ended early
    private boolean open = true, next = true;
    private int users = 2;                      // of the socket; the last one closes it
    private volatile long touched;
    private final Bars.Heard heard = (stream, now, most, show) -> note(0, stream << 16 | now, show ? most : -most, 0);

    private Screen(int fd) { this.fd = fd; }

    /** The bars may be different now. Without this, the window would learn it with the next picture, or up to a second later. */
    static void look() {
        Class<?> flinger = called;
        if (flinger != null) Hidden.run(flinger, "nudge");
    }

    private void start() {
        run("apkbox-touches", this::touches);
        run("apkbox-pictures", this::pictures);
        Bars.heard.add(heard);
    }

    private synchronized boolean note(int... numbers) {
        byte[] bytes = new byte[16];
        ByteBuffer it = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        for (int number : numbers) it.putInt(number);
        return open && Sockets.write(fd, bytes, bytes.length);
    }

    private void run(String name, Runnable work) {
        Thread thread = new Thread(() -> {
            try {
                work.run();
            } catch (LinkageError | RuntimeException e) { // a new version of apksim, perhaps: the window has another way
                Bridge.log("the direct line to the window ended", e);
            }
            synchronized (this) {
                open = false;
                notifyAll();
                look();
                Sockets.shut(fd);
                if (--users == 0) { Bars.heard.remove(heard); Sockets.close(fd); }
            }
        }, name);
        thread.setDaemon(true);
        thread.setPriority(Thread.MAX_PRIORITY);
        thread.start();
    }

    private void touches() {
        Object dispatcher = Hidden.run(Hidden.type("com.droidsim.wm.InputDispatcher"), "get");
        byte[] bytes = new byte[24];
        ByteBuffer it = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        while (Sockets.read(fd, bytes, bytes.length)) {
            int kind = it.getInt(0);
            if (kind == NEXT) {
                synchronized (this) { next = true; notifyAll(); }
                continue;
            }
            if (kind == SHOW) { Bars.show((int) it.getFloat(4)); continue; }
            if (kind == VOLUME) { Bars.setVolume((int) it.getFloat(4), (int) it.getFloat(8)); continue; }
            touched = System.nanoTime();
            if (kind >= Mouse.SECONDARY && kind <= Mouse.LEAVE) { Mouse.act(kind, it.getFloat(4), it.getFloat(8)); continue; }
            long when = (Long) Hidden.run(SystemClock.class, "uptimeNanos") - it.getInt(20) * 1000L;
            Hidden.run(dispatcher, "hostPointerEvents", new int[] {kind},
                       new float[] {it.getFloat(4), it.getFloat(8), it.getFloat(12), it.getFloat(16), 0, 0}, new long[] {when});
        }
    }

    private synchronized void keep(java.util.List<android.graphics.Rect> areas) {
        note(-1, areas.size(), 0, 0);
        for (android.graphics.Rect each : areas) note(each.left, each.top, each.right, each.bottom);
    }

    /** Changes when a window drew something, moved, came or went. */
    private String drawn() {
        String all = (String) Hidden.run(flinger, "stats");
        int from = all.indexOf("latches="), to = all.indexOf(" avg_");
        return from < 0 || to < from ? all : all.substring(from, to);
    }

    /**
     * Until the display shows something else than `shown`, or look() is called. Not for long at first: what the bars show can change a moment
     * after the last picture. `still` is for how long nothing has happened.
     */
    private void rest(Object shown, long still, boolean secret) throws InterruptedException {
        boolean quiet = still >= 500_000_000;
        if (shown == null) Thread.sleep(quiet ? 8 : 1);     // an engine that cannot say
        else Hidden.run(flinger, "waitShown", shown, !quiet ? 16 : still < QUIET || called == null ? 50 : secret ? 500 : 1000);
    }

    private void pictures() {
        Hidden.run(flinger, "configure");
        Class<?> device = Hidden.type("com.droidsim.am.DeviceConfiguration");
        ByteBuffer memory = null;
        ByteBuffer[] halves = new ByteBuffer[2];
        int[] file = {-1};
        int width = 0, height = 0, half = 0, bars = 0, look = 0;
        String last = "";
        java.util.List<android.graphics.Rect> kept = java.util.List.of();
        long looked = 0, changed = 0, asked = 0;
        boolean waits = false;
        for (java.lang.reflect.Method each : flinger.getDeclaredMethods()) {
            waits |= each.getName().equals("waitShown");
            if (each.getName().equals("nudge")) called = flinger;
        }
        boolean sign = true, secret = false; // secret: once something was drawn without a sign
        try {
            while (true) {
                synchronized (this) {
                    while (open && !next) wait();
                    if (!open) return;
                }
                Object shown = waits ? Hidden.run(flinger, "shown") : null;
                String now = drawn(); // before the picture, so that nothing drawn meanwhile is missed
                long time = System.nanoTime();
                if (!now.equals(last) || time - asked > 16_000_000) {
                    look = Bars.flags();
                    asked = time;
                    java.util.List<android.graphics.Rect> areas = Bars.excluded();
                    if (!areas.equals(kept)) keep(kept = areas);
                }
                if (now.equals(last) && look == bars && time - looked < (secret || time - Math.max(changed, touched) < QUIET ? LOOK : LOOK_QUIET)) {
                    rest(shown, time - Math.max(changed, touched), secret);
                    continue;
                }
                sign = !now.equals(last) || look != bars || time - changed < QUIET;
                if (!now.equals(last)) changed = time;
                last = now;
                looked = time;

                int[] size = (int[]) Hidden.run(device, "displaySizePx");
                int bytes = size[0] * size[1] * 4, flags = (Boolean) Hidden.get(flinger, "sRgba", null) ? RGBA : 0;
                boolean fresh = memory == null || size[0] != width || size[1] != height;
                if (fresh) {
                    if (memory != null) { Sockets.unshare(memory); Sockets.close(file[0]); }
                    memory = Sockets.share(bytes * 2, file);
                    if (memory == null) throw new IllegalStateException("no shared memory");
                    for (int i = 0; i < 2; i++) {
                        memory.position(bytes * i).limit(bytes * (i + 1));
                        halves[i] = memory.slice();
                        memory.clear();
                    }
                    width = size[0];
                    height = size[1];
                }
                half = 1 - half;
                String got = (String) Hidden.run(flinger, "nativeCapture", halves[half]);
                if (got == null || !got.startsWith(width + " " + height + " ")) { // it is turning, or not there yet
                    last = "";
                    if (fresh) { Sockets.unshare(memory); Sockets.close(file[0]); memory = null; }
                    Thread.sleep(8);
                    continue;
                }
                if (!fresh && look == bars && Sockets.same(halves[0], halves[1], bytes)) continue;

                if (!sign) secret = true;
                bars = look;
                synchronized (this) { // the file has to follow at once
                    next = false;
                    if (!note(width, height, bytes * half, flags | look | (fresh ? NEW : 0)) || fresh && !Sockets.give(fd, file)) return;
                }
            }
        } catch (InterruptedException e) {
            // nobody does that
        } finally {
            if (memory != null) { Sockets.unshare(memory); Sockets.close(file[0]); }
        }
    }
}
