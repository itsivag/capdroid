package dev.apkbox.pip;

import android.app.Application;
import android.content.pm.PackageManager;
import android.util.Log;

/** Some apps decide here what they can do. */
public class Early extends Application {
    @Override public void onCreate() {
        super.onCreate();
        Log.i("PIP", "Early " + getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE));
    }
}
