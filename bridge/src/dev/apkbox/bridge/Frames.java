package dev.apkbox.bridge;

import android.view.Surface;
import java.nio.ByteBuffer;

/** The Mac's video codecs, and pictures in its memory. See video.c. A picture and a window have to be given back, exactly once. */
final class Frames {
    static native long openDecoder(boolean hevc);
    static native void closeDecoder(long decoder);
    static final int PICTURE = 0, REORDER = 1, FRESH = 2, HAS = 3;
    /** Takes parameter sets or a picture. Says in `result`: the picture or 0, how many may have to wait for an earlier one, whether it starts anew, whether there was one. */
    static native int decode(long decoder, ByteBuffer from, int offset, int size, long[] result);

    static native void drop(long picture);
    static final int WIDTH = 0, HEIGHT = 1, MATRIX = 2, TRANSFER = 3, PRIMARIES = 4, FULL = 5, ABOUT = 6;
    static native void describe(long picture, int[] result);
    /** Writes it as YUV 4:2:0. `planar`: U before V, or else both in turns. */
    static native void copy(long picture, ByteBuffer to, int stride, int lines, boolean planar);

    static native long openWindow(Surface surface);
    static native void closeWindow(long window);
    /** Puts it on a surface, turned clockwise, in this size or its own (0). `cut`: it keeps its shape, and the edges can be left out. Negative if that failed. */
    static native int show(long picture, long window, int matrix, int degrees, int width, int height, boolean cut, long time);
    /** Paints it, as pixels with red or blue first. */
    static native void draw(long picture, ByteBuffer to, int width, int height, int matrix, int degrees, boolean blueFirst);
}
