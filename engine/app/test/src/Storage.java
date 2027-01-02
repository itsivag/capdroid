package org.capdroid.test.first;

import android.app.Activity;
import android.app.usage.StorageStats;
import android.app.usage.StorageStatsManager;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Process;
import android.os.storage.StorageManager;
import android.util.Log;
import java.io.File;
import java.nio.file.Files;

/** Exercises the public Android API from an app worker, just like storage analytics. */
public final class Storage extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        new Thread(this::check, "storage stats fixture").start();
    }

    private void check() {
        try {
            StorageStatsManager manager = getSystemService(StorageStatsManager.class);
            var volume = StorageManager.UUID_DEFAULT;
            var user = Process.myUserHandle();
            StorageStats before = manager.queryStatsForPackage(volume, getPackageName(), user);
            require(before != null && before.getAppBytes() > 0, "own APK has real app bytes");
            File sample = new File(getCacheDir(), "fixture-size");
            byte[] data = new byte[16384];
            Files.write(sample.toPath(), data);
            StorageStats after = manager.queryStatsForPackage(volume, getPackageName(), user);
            require(after.getCacheBytes() >= before.getCacheBytes() + data.length, "cache bytes follow writes");
            require(after.getDataBytes() >= before.getDataBytes() + data.length && after.getDataBytes() >= after.getCacheBytes(), "data includes cache bytes");
            StorageStats uid = manager.queryStatsForUid(volume, Process.myUid());
            require(uid != null && uid.getCacheBytes() == after.getCacheBytes(), "own UID returns matching stats");
            try {
                manager.queryStatsForPackage(volume, "org.capdroid.not.installed", user);
                throw new AssertionError("missing package returned stats");
            } catch (PackageManager.NameNotFoundException expected) { require(true, "missing package throws"); }
            require(manager.getTotalBytes(volume) > 0 && manager.getFreeBytes(volume) > 0
                    && manager.getTotalBytes(volume) >= manager.getFreeBytes(volume), "internal volume has real capacity");
            Files.delete(sample.toPath());
            Log.i("STORAGETEST", "done");
        } catch (Throwable t) {
            Log.e("STORAGETEST", "FAIL", t);
        } finally { runOnUiThread(this::finish); }
    }

    private static void require(boolean value, String label) {
        if (!value) throw new AssertionError(label);
        Log.i("STORAGETEST", "pass " + label);
    }
}
