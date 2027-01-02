package dev.apkbox.mictest;

/** AAudio, as the app's own code uses it. */
class Native {
    static { System.loadLibrary("mic"); }
    static native int record(String way, float[] into, int[] facts);
}
