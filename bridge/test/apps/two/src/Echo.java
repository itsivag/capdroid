package dev.apkbox.apps.two;

import android.app.Service;
import android.app.PendingIntent;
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
                if (code == 2) {
                    boolean immutable = data.readInt() != 0;
                    Intent target = new Intent(Echo.this, Closed.class);
                    if (immutable) target.putExtra("answer", 43);
                    PendingIntent pending = PendingIntent.getActivity(Echo.this, immutable ? 2 : 1, target,
                            PendingIntent.FLAG_ONE_SHOT | (immutable ? PendingIntent.FLAG_IMMUTABLE : PendingIntent.FLAG_MUTABLE));
                    pending.writeToParcel(reply, 0);
                    return true;
                }
                reply.writeString("echo " + data.readString());
                return true;
            }
        };
    }
}
