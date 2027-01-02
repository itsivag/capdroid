package capdroid.engine;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.UnixSocketAddress;
import android.util.Log;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * The direct line between this app and CapDroid's window, at INSTANCE.screen in the bus folder. The window sends
 * touches, and the app's display goes back through shared memory as soon as something was drawn. The other end is
 * screen/direct.swift. Without this line the window asks for a PNG of every frame.
 */
final class ScreenLink {
    private static final int NEXT = 100, SHOW = 101, VOLUME = 102, NEW = 1, RGBA = 2, KNOWN = 4;
    private static final long LOOK = 500_000_000, QUIET = 3_000_000_000L, LOOK_QUIET = 15_000_000_000L;

    static void watch() {
        String bus = System.getenv("APKBOX_BUS");
        if (bus == null || bus.isEmpty()) {
            return;
        }
        Thread thread = new Thread(() -> listen(bus), "capdroid-screen");
        thread.setDaemon(true);
        thread.start();
    }

    private static void listen(String folder) {
        File socket = new File(folder, AppRunner.instance + ".screen");
        try {
            FileDescriptor door = Os.socket(OsConstants.AF_UNIX, OsConstants.SOCK_STREAM, 0);
            socket.delete();
            Os.bind(door, UnixSocketAddress.createFileSystem(socket.getPath()));
            Os.chmod(socket.getPath(), 0600);
            Os.listen(door, 4);
            for (;;) {
                FileDescriptor one = Os.accept(door, null);
                new ScreenLink(one).start();
            }
        } catch (ErrnoException | java.io.IOException | IllegalArgumentException e) {  // the last is for a path that is too long
            Log.e("capdroid", "no direct line to the window", e);
        }
    }

    private final FileDescriptor fd;
    private final int number;
    private boolean open = true, next = true;
    private int users = 2;
    private volatile long touched;

    private ScreenLink(FileDescriptor fd) {
        this.fd = fd;
        this.number = fd(fd);
    }

    private void start() {
        run("capdroid-touches", this::touches);
        run("capdroid-pictures", this::pictures);
    }

    private synchronized boolean note(int... numbers) {
        byte[] bytes = new byte[16];
        ByteBuffer it = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        for (int number : numbers) {
            it.putInt(number);
        }
        try {
            return open && Os.write(fd, bytes, 0, bytes.length) == bytes.length;
        } catch (ErrnoException | java.io.IOException e) {
            return false;
        }
    }

    private void run(String name, Runnable work) {
        Thread thread = new Thread(() -> {
            try {
                work.run();
            } catch (RuntimeException e) {
                Log.e("capdroid", "the direct line to the window ended", e);
            }
            synchronized (this) {
                open = false;
                notifyAll();
                SurfaceFlinger.nudge();
                try {
                    Os.shutdown(fd, OsConstants.SHUT_RDWR);
                } catch (ErrnoException ignored) {
                }
                if (--users == 0) {
                    try {
                        Os.close(fd);
                    } catch (ErrnoException ignored) {
                    }
                }
            }
        }, name);
        thread.setDaemon(true);
        thread.setPriority(Thread.MAX_PRIORITY);
        thread.start();
    }

    private void touches() {
        byte[] bytes = new byte[24];
        ByteBuffer it = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        try (FileInputStream in = new FileInputStream(fd)) {
            while (readFully(in, bytes)) {
                int kind = it.getInt(0);
                if (kind == NEXT) {
                    synchronized (this) {
                        next = true;
                        notifyAll();
                    }
                    continue;
                }
                if (kind == SHOW || kind == VOLUME) {
                    continue;
                }
                touched = System.nanoTime();
                long when = System.nanoTime() - it.getInt(20) * 1000L;
                InputDispatcher.get().hostPointerEvents(
                        new int[] {kind},
                        new float[] {it.getFloat(4), it.getFloat(8), it.getFloat(12), it.getFloat(16), 0, 0},
                        new long[] {when});
            }
        } catch (java.io.IOException e) {
            // the window left
        }
    }

    private void pictures() {
        ByteBuffer memory = null;
        ByteBuffer[] halves = new ByteBuffer[2];
        int file = -1;
        int width = 0, height = 0, half = 0, bars = 0;
        long last = -1, looked = 0, changed = 0, asked = 0;
        boolean sign = true, secret = false;
        try {
            while (true) {
                synchronized (this) {
                    while (open && !next) {
                        wait();
                    }
                    if (!open) {
                        return;
                    }
                }
                long now = SurfaceFlinger.shown();
                long time = System.nanoTime();
                int look = KNOWN;
                if (now != last || time - asked > 16_000_000) {
                    asked = time;
                }
                if (now == last && look == bars && time - looked < (secret || time - Math.max(changed, touched) < QUIET ? LOOK : LOOK_QUIET)) {
                    long quiet = time - Math.max(changed, touched);
                    SurfaceFlinger.waitShown(now, quiet < 500_000_000 ? 16 : quiet < QUIET ? 50 : secret ? 500 : 1000);
                    continue;
                }
                sign = now != last || look != bars || time - changed < QUIET;
                if (now != last) {
                    changed = time;
                }
                boolean changedNow = now != last;
                last = now;
                looked = time;

                int[] size = DeviceConfiguration.displaySizePx();
                int bytes = size[0] * size[1] * 4, flags = RGBA;
                boolean fresh = memory == null || size[0] != width || size[1] != height;
                if (fresh) {
                    if (memory != null) {
                        unshare(memory, file);
                    }
                    int[] made = new int[1];
                    memory = share(bytes * 2, made);
                    if (memory == null) {
                        throw new IllegalStateException("no shared memory");
                    }
                    file = made[0];
                    for (int i = 0; i < 2; i++) {
                        memory.position(bytes * i).limit(bytes * (i + 1));
                        halves[i] = memory.slice();
                        memory.clear();
                    }
                    width = size[0];
                    height = size[1];
                }
                half = 1 - half;
                String got = SurfaceFlinger.nativeCapture(halves[half]);
                if (got == null || !got.startsWith(width + " " + height + " ")) {
                    last = -1;
                    if (fresh) {
                        unshare(memory, file);
                        memory = null;
                    }
                    Thread.sleep(8);
                    continue;
                }
                if (!fresh && !changedNow && look == bars && same(halves[0], halves[1], bytes)) {
                    continue;
                }

                if (!sign) {
                    secret = true;
                }
                bars = look;
                synchronized (this) {
                    next = false;
                    if (!note(width, height, bytes * half, flags | look | (fresh ? NEW : 0)) || fresh && !give(number, file)) {
                        return;
                    }
                }
            }
        } catch (InterruptedException e) {
            // nobody does that
        } finally {
            if (memory != null) {
                unshare(memory, file);
            }
        }
    }

    private static native boolean same(ByteBuffer a, ByteBuffer b, int bytes);

    private static boolean readFully(FileInputStream in, byte[] bytes) throws java.io.IOException {
        int got = 0;
        while (got < bytes.length) {
            int n = in.read(bytes, got, bytes.length - got);
            if (n < 0) {
                return false;
            }
            got += n;
        }
        return true;
    }

    private static native int fd(FileDescriptor fd);

    private static native ByteBuffer share(int bytes, int[] file);

    private static native void unshare(ByteBuffer memory, int file);

    private static native boolean give(int socket, int file);
}
