package dev.apkbox.onloadtest;

import android.util.Log;

/** Loads libraries without a JNI_OnLoad once something is drawn: the runtime's own must not run again then. */
public class Main extends android.app.Activity {
    static native boolean plain();
    static native int calls();

    static void say(String what, Object is) { Log.i("ONLOADTEST", what + "=" + is); }

    @Override protected void onCreate(android.os.Bundle state) {
        super.onCreate(state);
        android.view.View view = new android.view.View(this);
        setContentView(view);
        view.postDelayed(() -> {
            say("drawn", view.isHardwareAccelerated());
            System.loadLibrary("plain");
            say("plain", plain());
            System.loadLibrary("outer");
            say("calls", calls());
            view.postDelayed(() -> { say("done", true); System.exit(0); }, 300);
        }, 700);
    }
}
