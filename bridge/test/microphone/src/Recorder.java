package dev.apkbox.mictest;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

/** A foreground service, for the microphone by its manifest. */
public class Recorder extends Service {
    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public int onStartCommand(Intent intent, int flags, int id) {
        getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel("a", "a", NotificationManager.IMPORTANCE_LOW));
        startForeground(1, new Notification.Builder(this, "a").setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("Recording").build());
        return START_NOT_STICKY;
    }
}
