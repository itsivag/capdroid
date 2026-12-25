package sides;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import java.io.File;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

public final class Main extends Activity {
    private static final class To implements ServiceConnection {
        final BlockingQueue<Object> heard = new LinkedBlockingQueue<>();
        IBinder box;
        @Override public void onServiceConnected(ComponentName n, IBinder b) { heard.add(b); }
        @Override public void onServiceDisconnected(ComponentName n) { heard.add("gone"); }
        @Override public void onBindingDied(ComponentName n) { heard.add("died"); }
        Object next(int seconds) throws InterruptedException { Object it = heard.poll(seconds, TimeUnit.SECONDS); if (it instanceof IBinder) box = (IBinder) it; return it; }
        Parcel ask(int what, String with) throws Exception {
            Parcel data = Parcel.obtain(), reply = Parcel.obtain();
            data.writeString(with);
            box.transact(what, data, reply, 0);
            return reply;
        }
        int pid() throws Exception { return ask(1, null).readInt(); }
        String say(int what) throws Exception { return ask(what, "abc").readString(); }
    }

    private static void check(String name, Object want, Object got) { Log.i("SIDES", (want.equals(got) ? "pass " : "FAIL ") + name + (want.equals(got) ? "" : " | expected " + want + " | got " + got)); }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        new Thread(() -> {
            try { cases(); } catch (Throwable e) { Log.e("SIDES", "FAIL stopped", e); }
            Log.i("SIDES", "done");
        }).start();
    }

    private void cases() throws Exception {
        boolean phone = !getIntent().getBooleanExtra("alone", false);
        new File(getFilesDir(), "secret").createNewFile();
        Intent box = new Intent(this, Box.class);
        To one = new To(), named = new To();
        long start = SystemClock.elapsedRealtime();
        check("connects", true, bindService(box, one, BIND_AUTO_CREATE));
        check("  hears of it", true, one.next(25) instanceof IBinder);
        Log.i("SIDES", "connected after " + (SystemClock.elapsedRealtime() - start) + " ms");
        check("  in a process of its own", phone, one.pid() != Process.myPid());
        bindService(new Intent(this, Named.class), named, BIND_AUTO_CREATE);
        named.next(5);
        check("a named process stays in the app's", Process.myPid(), named.pid());
        unbindService(named);
        if (!phone) { unbindService(one); return; }
        Log.i("SIDES", "side " + one.pid());
        check("  with its name", getPackageName() + ":box:sides.Box", one.say(2));
        check("  isolated, one Application, no provider, its own statics", "true 1 false 1", one.say(3));
        check("  may not use the app's things", "null refused refused false", one.say(4));
        check("  calls carry data", "cba", one.say(5));
        To two = new To(), third = new To();
        bindService(box, two, BIND_AUTO_CREATE);
        two.next(5);
        check("a second connection has the same process", one.pid(), two.pid());
        check("an instance has its own", true, bindIsolatedService(box, Context.BIND_AUTO_CREATE, "x1", getMainExecutor(), third));
        third.next(25);
        check("  another process", true, third.pid() != one.pid() && third.pid() != Process.myPid());
        check("  with its name", getPackageName() + ":box:sides.Box:x1", third.say(2));
        int before = one.pid();
        one.box.transact(6, Parcel.obtain(), null, IBinder.FLAG_ONEWAY);
        check("a crash is heard", "gone gone", one.next(10) + " " + two.next(10));
        check("  the other process goes on", "cba", third.say(5));
        check("  the service comes back", true, one.next(20) instanceof IBinder && two.next(20) instanceof IBinder);
        check("  in a new process", true, one.pid() != before && one.pid() == two.pid());
        int last = one.pid();
        unbindService(one);
        check("one connection keeps it", "cba", two.say(5));
        unbindService(two);
        unbindService(third);
        boolean there = true;
        for (int i = 0; i < 100 && there; i++) { Thread.sleep(100); try { android.system.Os.kill(last, 0); } catch (android.system.ErrnoException e) { there = false; } }
        check("it ends when nobody is connected", false, there);
        bindService(box, new To(), BIND_AUTO_CREATE); // for the end of the app
        Thread.sleep(3000);
    }
}
