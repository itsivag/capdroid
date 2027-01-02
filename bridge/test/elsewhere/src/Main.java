package dev.capdroid.elsewhere;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.util.Log;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

public final class Main extends Activity {
    private static final class To implements ServiceConnection {
        final LinkedBlockingQueue<Object> heard = new LinkedBlockingQueue<>();
        IBinder binder;
        @Override public void onServiceConnected(ComponentName n, IBinder b) { heard.add(b); }
        @Override public void onServiceDisconnected(ComponentName n) { heard.add("gone"); }
        Object next() throws InterruptedException {
            Object it = heard.poll(20, TimeUnit.SECONDS);
            if (it instanceof IBinder) binder = (IBinder) it;
            return it;
        }
        String ask(int what) throws Exception {
            Parcel data = Parcel.obtain(), reply = Parcel.obtain();
            binder.transact(what, data, reply, 0);
            return reply.readString();
        }
    }

    private static void check(String name, Object want, Object got) {
        Log.i("ELSEWHERE", (want.equals(got) ? "pass " : "FAIL ") + name + (want.equals(got) ? "" : " | expected " + want + " | got " + got));
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        new Thread(() -> {
            try { cases(); } catch (Throwable e) { Log.e("ELSEWHERE", "FAIL stopped", e); }
            Log.i("ELSEWHERE", "done");
        }).start();
    }

    private void cases() throws Exception {
        boolean phone = !getIntent().getBooleanExtra("alone", false);
        To other = new To();
        check("binds the other process", true, bindService(new Intent(this, Other.class), other, BIND_AUTO_CREATE));
        check("  hears of it", true, other.next() instanceof IBinder);
        String where = other.ask(1);
        check("  in another process", phone, !where.startsWith(Process.myPid() + " "));
        check("  with its name", phone ? getPackageName() + ":other" : getPackageName(), where.substring(where.indexOf(' ') + 1));
        check("  calls back to a service here", "home " + Process.myPid(), other.ask(2));
        unbindService(other);
        if (!phone) check("  unbinds", true, unbound());
        To again = new To();
        check("binds again after unbind", true, bindService(new Intent(this, Other.class), again, BIND_AUTO_CREATE));
        check("  hears of it", true, again.next() instanceof IBinder);
        check("  the same process answers", where, again.ask(1));
        if (phone) {
            Log.i("ELSEWHERE", "companion " + again.ask(1));
            Thread.sleep(1500);
        } else {
            unbindService(again);
            check("  unbinds after the fallback", true, unbound());
            To early = new To();
            check("binds, then unbinds before the fallback finishes", true, bindService(new Intent(this, Other.class), early, BIND_AUTO_CREATE));
            unbindService(early);
            check("  the early unbind does not leave the service bound", true, unbound());
            To last = new To();
            check("binds after the early unbind", true, bindService(new Intent(this, Other.class), last, BIND_AUTO_CREATE));
            check("  hears of it", true, last.next() instanceof IBinder);
            unbindService(last);
            check("  unbinds", true, unbound());
        }
    }

    /** The fallback runs the service here, so this process can see that unbind reached it. */
    private boolean unbound() throws InterruptedException {
        for (int i = 0; i < 40; i++) {
            if (!Other.bound) return true;
            Thread.sleep(50);
        }
        return !Other.bound;
    }
}
