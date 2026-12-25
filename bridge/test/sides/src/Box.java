package sides;

import android.app.Application;
import android.app.Service;
import android.content.Intent;
import android.net.Uri;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import java.io.File;
import java.util.concurrent.Callable;

/** Says where it runs. */
public class Box extends Service {
    private static String how(Callable<Object> it) {
        try { return "" + it.call(); } catch (SecurityException e) { return "refused"; } catch (Exception e) { return "" + e; }
    }
    @Override public IBinder onBind(Intent intent) {
        return new Binder() {
            @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
                switch (code) {
                    case 1: reply.writeInt(Process.myPid()); return true;
                    case 2: reply.writeString(Application.getProcessName()); return true;
                    case 3: reply.writeString(Process.isIsolated() + " " + App.created + " " + Statics.provider + " " + ++Statics.count); return true;
                    case 4: reply.writeString(how(() -> getContentResolver().getType(Uri.parse("content://dev.apkbox.sides.p/x"))) + " "
                            + how(() -> { sendBroadcast(new Intent("x")); return "sent"; }) + " "
                            + how(() -> { startActivity(new Intent(Box.this, Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return "started"; }) + " "
                            + how(() -> new File(getFilesDir(), "secret").exists())); return true;
                    case 5: reply.writeString(new StringBuilder(data.readString()).reverse().toString()); return true;
                    case 6: new Thread(() -> { throw new IllegalStateException("on purpose"); }).start(); return true;
                }
                return false;
            }
        };
    }
}
