package dev.apkbox.older;

import android.app.Activity;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.os.Bundle;
import android.util.Log;

/** An app for an older Android: it has its permissions from the installation on, or it cannot ask for notifications itself. */
public class Main extends Activity {
    @Override protected void onResume() {
        super.onResume();
        NotificationManager notes = getSystemService(NotificationManager.class);
        Log.i("OLDER", getIntent().getStringExtra("number") + " camera " + (checkSelfPermission("android.permission.CAMERA") == 0 ? "yes" : "no") + " storage "
                + (checkSelfPermission("android.permission.READ_EXTERNAL_STORAGE") == 0 ? "yes" : "no") + " notes " + (notes.areNotificationsEnabled() ? "yes" : "no"));
        notes.createNotificationChannel(new NotificationChannel("a", "A", NotificationManager.IMPORTANCE_DEFAULT));
    }
}
