package life;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Binder;
import android.os.IBinder;

public class Srv extends Service {
    static volatile int ticks;
    private boolean ended;
    private static void add(String what) { Trace.add("Srv." + what); }
    @Override public void onCreate() {
        super.onCreate();
        add("create");
        new Thread(() -> { while (!ended) { ticks++; try { Thread.sleep(10); } catch (InterruptedException e) { return; } } }).start();
    }
    @Override public int onStartCommand(Intent intent, int flags, int id) {
        add("command" + id);
        if (intent.getBooleanExtra("front", false)) {
            getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel("c", "c", NotificationManager.IMPORTANCE_LOW));
            startForeground(1, new Notification.Builder(this, "c").setSmallIcon(android.R.drawable.ic_media_play).build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        }
        return START_NOT_STICKY;
    }
    @Override public IBinder onBind(Intent intent) { add("bind"); return new Binder(); }
    @Override public boolean onUnbind(Intent intent) { add("unbind"); return true; }
    @Override public void onRebind(Intent intent) { add("rebind"); }
    @Override public void onDestroy() { super.onDestroy(); ended = true; add("destroy"); }
}
