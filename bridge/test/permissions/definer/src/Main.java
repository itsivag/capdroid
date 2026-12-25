package dev.apkbox.definer;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.util.Log;

/** Says what it sees of the other app's permissions. */
public class Main extends Activity {
    @Override protected void onResume() {
        super.onResume();
        String out = getIntent().getStringExtra("number") + " asker";
        for (String each : new String[] {"android.permission.CAMERA", "android.permission.RECORD_AUDIO", "dev.apkbox.definer.CONTROL"})
            out += getPackageManager().checkPermission(each, "dev.apkbox.asker") == PackageManager.PERMISSION_GRANTED ? " yes" : " no";
        Log.i("DEFINER", out);
        finish();
    }
}
