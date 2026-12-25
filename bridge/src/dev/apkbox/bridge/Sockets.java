package dev.apkbox.bridge;

/** Unix sockets, from loader.c. Errors are negative numbers. */
final class Sockets {
    /** Lets the app's main thread go on, see loader.c. */
    static native void ready();
    static native int listen(String path);
    static native int accept(int fd);
    static native int connect(String path);
    static native int peer(int fd);
    static native boolean read(int fd, byte[] bytes, int n);
    static native boolean write(int fd, byte[] bytes, int n);
    /** Sends open files, which the other process gets as its own descriptors. */
    static native boolean give(int fd, int[] files);
    static native int[] take(int fd, int n);
    static native void shut(int fd);
    static native void close(int fd);

    /** Memory that another process can have too, once it is given this file. */
    static native java.nio.ByteBuffer share(int bytes, int[] file);
    static native java.nio.ByteBuffer map(int file, int bytes);
    static native void unshare(java.nio.ByteBuffer memory);
    static native boolean same(java.nio.ByteBuffer a, java.nio.ByteBuffer b, int bytes);

    /** Gives Android the native half of its camera classes, kept in this one. See Camera. */
    static native void camera(Class<?> settings);

    /** The same for android.hardware.Camera. See OldCamera. */
    static native void oldCamera(Class<?> calls);

    /** Puts Images in front of these native functions of ImageReader. See there. */
    static native boolean images(Class<?> images, long[] methods);
    /** From now on, this property has another value. `method` is SystemProperties.native_get(key, otherwise), as ART knows it. */
    static native boolean property(long method, String key, String value);
    static native void yuv(java.nio.ByteBuffer pixels, java.nio.ByteBuffer to, int w, int h, boolean blueFirst, boolean vFirst);
    /** The size of the pictures drawn on a surface from now on, whatever the app asked for. 0 by 0 for that again. */
    static native void resize(android.view.Surface surface, int w, int h);
    static native java.nio.ByteBuffer part(java.nio.ByteBuffer of, int from, int bytes);

    /** Makes File.getCanonicalPath name shared folders by where the app sees them. Pairs of that and the real place, all canonical. */
    static native boolean folders(String[] pairs);
}
