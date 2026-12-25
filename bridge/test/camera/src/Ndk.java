package dev.apkbox.cameratest;

/** The cameras as the app's own code sees them: a library that is linked to libcamera2ndk.so. */
class Ndk {
    static { System.loadLibrary("ndk"); }
    static native String look();
}
