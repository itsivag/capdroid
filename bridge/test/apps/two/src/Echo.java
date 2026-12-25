package dev.apkbox.apps.two;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ResultReceiver;

public class Echo extends Service {
    @Override public int onStartCommand(Intent intent, int flags, int id) {
        ResultReceiver to = intent.getParcelableExtra("to");
        if (to != null) to.send(1, new Bundle());
        stopSelf(id);
        return START_NOT_STICKY;
    }
    @Override public IBinder onBind(Intent intent) {
        return new Binder() {
            @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
                reply.writeString("echo " + data.readString());
                return true;
            }
        };
    }
}
