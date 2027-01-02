package dev.capdroid.elsewhere;

import android.app.Service;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

public final class Other extends Service {
    static volatile boolean bound, unbound;

    @Override public boolean onUnbind(Intent intent) {
        bound = false;
        unbound = true;
        android.util.Log.i("ELSEWHERE", "other unbound");
        return super.onUnbind(intent);
    }

    @Override public IBinder onBind(Intent intent) {
        bound = true;
        unbound = false;
        return new Binder() {
            @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws android.os.RemoteException {
                if (code == 1) {
                    reply.writeString(Process.myPid() + " " + getApplicationInfo().processName);
                    return true;
                }
                if (code == 2) {
                    reply.writeString(home());
                    return true;
                }
                return super.onTransact(code, data, reply, flags);
            }
        };
    }

    /** Bind a non-exported service that lives in the default process, from this companion. */
    private String home() {
        LinkedBlockingQueue<IBinder> heard = new LinkedBlockingQueue<>();
        ServiceConnection connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName n, IBinder b) { heard.add(b); }
            @Override public void onServiceDisconnected(ComponentName n) {}
        };
        if (!bindService(new Intent(this, Home.class), connection, BIND_AUTO_CREATE)) return "refused";
        try {
            IBinder binder = heard.poll(15, TimeUnit.SECONDS);
            if (binder == null) return "silent";
            Parcel data = Parcel.obtain(), reply = Parcel.obtain();
            binder.transact(1, data, reply, 0);
            String answer = reply.readString();
            unbindService(connection);
            return answer;
        } catch (Exception e) {
            return e.toString();
        }
    }
}
