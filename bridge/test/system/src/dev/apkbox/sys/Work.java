package dev.apkbox.sys;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

public class Work extends Service {
    @Override public int onStartCommand(Intent intent, int flags, int id) {
        App.say("service for " + intent.getStringExtra("from"));
        stopSelf();
        return START_NOT_STICKY;
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}
