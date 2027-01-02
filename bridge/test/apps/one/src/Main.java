package dev.apkbox.apps.one;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ResultReceiver;
import android.util.Log;
import android.widget.TextView;
import java.io.OutputStream;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Uses the other two apps in every way that Android has, and logs what came of it. phone.py does what a user would. */
public class Main extends Activity {
    private static final String TWO = "dev.apkbox.apps.two", THREE = "dev.apkbox.apps.three";
    static final BlockingQueue<String> chosen = new LinkedBlockingQueue<>();
    private final BlockingQueue<String> results = new LinkedBlockingQueue<>(), said = new LinkedBlockingQueue<>();
    private Handler other;
    private PackageManager packages;
    private volatile boolean resumed;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        TextView view = new TextView(this);
        view.setText("One shares and opens things");
        view.setTextSize(40);
        view.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        view.setPadding(0, 300, 0, 0);
        setContentView(view);
        packages = getPackageManager();
        HandlerThread thread = new HandlerThread("other");
        thread.start();
        other = new Handler(thread.getLooper());
        new Thread(() -> {
            try {
                String parts = getIntent().getStringExtra("parts");
                if (parts.contains("apps")) apps();
                if (parts.contains("screens")) screens();
                if (parts.contains("screens") || parts.contains("pending")) pending();
                if (parts.contains("links")) links();
                if (parts.contains("broadcasts")) broadcasts();
                if (parts.contains("background")) background();
                if (parts.contains("sheets")) sheets();
                if (parts.contains("files")) files();
                if (parts.contains("own")) own();
            } catch (Throwable e) {
                Log.e("APPSTEST", "FAIL stopped", e);
            }
            Log.i("APPSTEST", "done");
        }).start();
    }

    @Override protected void onResume() { super.onResume(); resumed = true; }
    @Override protected void onPause() { super.onPause(); resumed = false; }

    @Override protected void onActivityResult(int request, int code, Intent data) {
        Bundle all = data == null ? null : data.getExtras();
        results.add(request + ": " + code + " " + (data == null ? null : data.getDataString()) + (all == null ? "" : " " + all.getString("caller") + " " + all.getString("file")));
    }

    // Checking

    interface Work { Object run() throws Throwable; }

    private static void check(String what, String regex, Work work) {
        String got;
        try {
            got = "" + work.run();
        } catch (Throwable e) {
            got = e.getClass().getSimpleName() + ": " + e.getMessage();
        }
        Log.i("APPSTEST", (got.matches("(?s)" + regex) ? "pass " + what : "FAIL " + what + ": " + got + " instead of " + regex));
    }

    private static String wait(BlockingQueue<String> from) throws InterruptedException {
        String it = from.poll(12, TimeUnit.SECONDS);
        return it == null ? "nothing" : it;
    }

    private static String quiet(BlockingQueue<String> from) throws InterruptedException {
        String it = from.poll(700, TimeUnit.MILLISECONDS);
        return it == null ? "nothing" : it;
    }

    private static void phone(String what) { Log.i("APPSTEST", "phone " + what); }

    /** The same, and goes on once it is done. */
    private void await(String what) throws InterruptedException {
        java.io.File done = new java.io.File(getFilesDir(), what);
        phone(what);
        for (int i = 0; i < 400 && !done.exists(); i++) Thread.sleep(50);
    }

    private Intent to(String app, String name) { return new Intent().setComponent(new ComponentName(app, app + "." + name)).putExtra("to", back()).putExtra("word", "hello"); }

    /** The other app says through this what it got. It goes through a parcel, because others do not have this class. */
    private ResultReceiver back() {
        ResultReceiver own = new ResultReceiver(other) {
            @Override protected void onReceiveResult(int code, Bundle data) {
                said.add(data.containsKey("who") ? data.getString("who") : data.isEmpty() ? "started" : data.getString("how") + " | " + data.getString("referrer") + " | " + data.getString("caller") + " | " + data.getString("intent") + " | " + data.getString("file"));
            }
        };
        Parcel parcel = Parcel.obtain();
        own.writeToParcel(parcel, 0);
        parcel.setDataPosition(0);
        ResultReceiver plain = ResultReceiver.CREATOR.createFromParcel(parcel);
        parcel.recycle();
        return plain;
    }

    // The package manager

    private void apps() {
        check("sees an app that does not run", "2.0 2 Two", () -> packages.getPackageInfo(TWO, 0).versionName + " " + packages.getPackageInfo(TWO, 0).getLongVersionCode() + " " + packages.getApplicationLabel(packages.getApplicationInfo(TWO, 0)));
        check("loads its icon", "true", () -> packages.getApplicationIcon(TWO).getIntrinsicWidth() > 0);
        check("does not see one that its manifest does not name", "NameNotFoundException.*", () -> packages.getPackageInfo(THREE, 0));
        check("lists the apps it sees", "true false", () -> packages.getInstalledPackages(0).stream().anyMatch(p -> p.packageName.equals(TWO)) + " " + packages.getInstalledPackages(0).stream().anyMatch(p -> p.packageName.equals(THREE)));
        check("finds what opens the app", ".Main", () -> packages.getLaunchIntentForPackage(TWO).getComponent().getShortClassName());
        check("finds activities for an intent", "1 .Show", () -> packages.queryIntentActivities(new Intent("dev.apkbox.SHOW"), 0).size() + " " + new Intent("dev.apkbox.SHOW").resolveActivity(packages).getShortClassName());
        check("finds receivers", "3", () -> packages.queryBroadcastReceivers(new Intent("dev.apkbox.HEARD"), 0).size());
        check("finds a browser", "1 dev.apkbox.browser", () -> packages.queryIntentActivities(web("https://nobody.example/"), 0).size() + " " + web("https://nobody.example/").resolveActivity(packages).getPackageName());
        check("finds a provider by its authority", TWO, () -> packages.resolveContentProvider(TWO + ".facts", 0).packageName);
        check("knows its permissions", "0 -1", () -> packages.checkPermission("dev.apkbox.apps.one.SENDS", TWO) + " " + packages.checkPermission("android.permission.CAMERA", TWO));
    }

    private static Intent web(String url) { return new Intent(Intent.ACTION_VIEW, Uri.parse(url)); }

    // Activities

    private void screens() {
        String us = " \\| android-app://dev.apkbox.apps.one \\| ";
        check("starts an app's activity", "created Show as .Show" + us + "null null \\| null null hello null.*", () -> { startActivity(to(TWO, "Show")); return wait(said); });
        check("comes back when it finishes", "true", () -> { startActivity(to(TWO, "Show").putExtra("back", true)); wait(said); return front(); });
        check("gets a result", "1: 7 apkbox:answer dev.apkbox.apps.one .Main null", () -> { startActivityForResult(to(TWO, "Show").putExtra("answer", 7), 1); wait(said); return wait(results); });
        check("gets a result from an implicit intent", "2: -1 apkbox:answer.*", () -> { startActivityForResult(new Intent("dev.apkbox.SHOW").putExtra("answer", -1), 2); return wait(results); });
        check("finishing without a result cancels", "3: 0 null", () -> { startActivityForResult(to(TWO, "Show").putExtra("back", true), 3); wait(said); return wait(results); });
        check("starts an alias", "created Show as .Alias.*", () -> { startActivity(to(TWO, "Alias")); return wait(said); });
        check("a singleTask activity gets the second intent", "created Single.*new intent Single.*", () -> { startActivity(to(TWO, "Single")); String first = wait(said); startActivity(to(TWO, "Single")); return first + wait(said); });
        check("may not start what is not exported", "SecurityException: Permission Denial.*not exported.*", () -> { startActivity(to(TWO, "Closed")); return "started"; });
        check("may not start what needs a permission", "SecurityException: Permission Denial.*SECRET.*", () -> { startActivity(to(TWO, "Guarded")); return "started"; });
        check("a missing activity is not found", "ActivityNotFoundException.*", () -> { startActivity(to(TWO, "Nothing")); return "started"; });
        check("an unknown action is not found", "ActivityNotFoundException.*", () -> { startActivity(new Intent("dev.apkbox.NOTHING")); return "started"; });
        check("starts several, and creates the last one", "created Link.*nothing", () -> { startActivities(new Intent[] {to(TWO, "Show"), to(TWO, "Link")}); return wait(said) + quiet(said); });
        check("a pending intent opens an app", "created Show.*", () -> { PendingIntent.getActivity(this, 1, to(TWO, "Show"), PendingIntent.FLAG_IMMUTABLE).send(); return wait(said); });
        check("a pending intent brings a result", "4: 9 apkbox:answer.*", () -> {
            startIntentSenderForResult(PendingIntent.getActivity(this, 2, to(TWO, "Show").putExtra("answer", 9), PendingIntent.FLAG_IMMUTABLE).getIntentSender(), 4, null, 0, 0, 0);
            wait(said);
            return wait(results);
        });
        check("an app that ends cancels", "5: 0 null", () -> { startActivityForResult(to(TWO, "Show").putExtra("die", true), 5); wait(said); return wait(results); });
        check("starts it again after that", "created Show.*", () -> { startActivity(to(TWO, "Show").putExtra("back", true)); return wait(said); });
    }

    private void pending() throws Exception {
        IBinder[] service = new IBinder[1];
        CountDownLatch connected = new CountDownLatch(1);
        ServiceConnection connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder binder) { service[0] = binder; connected.countDown(); }
            @Override public void onServiceDisconnected(ComponentName name) {}
        };
        check("remote pending provider connects", "true", () -> bindService(to(TWO, "Echo"), connection, BIND_AUTO_CREATE) && connected.await(12, TimeUnit.SECONDS));
        if (service[0] == null) return;
        try {
            check("remote mutable pending intent returns result from private activity", "41: 42 apkbox:answer dev.apkbox.apps.one .Main null", () -> {
                PendingIntent token = remotePending(service[0], false);
                startIntentSenderForResult(token.getIntentSender(), 41, new Intent().putExtra("answer", 42), 0, 0, 0);
                return wait(results);
            });
            PendingIntent immutable = remotePending(service[0], true);
            check("remote immutable pending intent ignores fill and returns result", "42: 43 apkbox:answer dev.apkbox.apps.one .Main null", () -> {
                startIntentSenderForResult(immutable.getIntentSender(), 42, new Intent().putExtra("answer", 99), 0, 0, 0);
                return wait(results);
            });
            check("remote one-shot pending intent cannot be reused", "SendIntentException.*", () -> {
                startIntentSenderForResult(immutable.getIntentSender(), 43, null, 0, 0, 0);
                return "started";
            });
        } finally { unbindService(connection); }
    }

    private PendingIntent remotePending(IBinder service, boolean immutable) throws Exception {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInt(immutable ? 1 : 0);
            if (!service.transact(2, data, reply, 0)) throw new IllegalStateException("no pending intent");
            return PendingIntent.CREATOR.createFromParcel(reply);
        } finally { data.recycle(); reply.recycle(); }
    }

    private boolean front() throws InterruptedException {
        for (int i = 0; i < 50 && !resumed; i++) Thread.sleep(50);
        return resumed;
    }

    // Links

    private void links() {
        check("an App Link opens its app", "created Link.*VIEW https://two.example/a\\?b=c .*", () -> { startActivity(web("https://two.example/a?b=c").putExtra("to", back())); return wait(said); });
        check("a link with its own scheme opens its app", "created Link.*VIEW apkboxtwo:x .*", () -> { startActivity(web("apkboxtwo:x").putExtra("to", back())); return wait(said); });
        check("a web page opens in the browser", "ok", () -> { startActivity(web("https://nobody.example/page")); phone("browsed https://nobody.example/page"); return "ok"; });
        check("other links open nothing", ".*ActivityNotFoundException.*ActivityNotFoundException.*", () -> refused("mailto:a@nobody.example") + refused("nobody:x"));
        phone("link https://two.example/outside");
    }

    private String refused(String url) {
        try {
            startActivity(web(url));
            return "started";
        } catch (RuntimeException e) {
            return "" + e;
        }
    }

    // Broadcasts

    private void broadcasts() {
        Intent heard = new Intent("dev.apkbox.HEARD").putExtra("to", back());
        check("a broadcast reaches a class", TWO + ".Heard sent by null", () -> { sendBroadcast(to(TWO, "Heard")); return wait(said); });
        check("a broadcast for one app reaches its open receivers", TWO + ".Heard.*nothing", () -> { sendBroadcast(new Intent(heard).setPackage(TWO)); return wait(said) + quiet(said); });
        check("one for all starts only old apps", THREE + ".Heard.*nothing", () -> { sendBroadcast(heard); return wait(said) + quiet(said); });
        check("a receiver needs the permission that the sender asks for", TWO + ".Heard.*nothing", () -> {
            sendBroadcast(new Intent(heard).setPackage(TWO), "dev.apkbox.apps.one.SENDS");
            sendBroadcast(new Intent(heard).setPackage(THREE), "dev.apkbox.apps.one.SENDS");
            return wait(said) + quiet(said);
        });
        check("what is not exported does not hear", "nothing", () -> { sendBroadcast(to(TWO, "Deaf")); sendBroadcast(to(TWO, "Picky")); return quiet(said); });
        check("only Android says that it has started", "SecurityException.*", () -> { sendBroadcast(new Intent(Intent.ACTION_BOOT_COMPLETED)); return "sent"; });
        BroadcastReceiver own = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) { if (isOrderedBroadcast()) setResultData(getResultData() + " one"); }
        };
        IntentFilter filter = new IntentFilter("dev.apkbox.HEARD");
        filter.setPriority(5);
        registerReceiver(own, filter, null, other, RECEIVER_EXPORTED);
        Intent all = new Intent(heard).addFlags(0x01000000); // starts new apps, too
        check("an ordered one goes by priority", "3 x three two one", () -> ordered(all));
        check("a receiver can end it", "3 x three two", () -> ordered(new Intent(all).putExtra("stop", "two")));
        unregisterReceiver(own);
        check("a pending intent sends one", TWO + ".Heard.*", () -> { said.clear(); PendingIntent.getBroadcast(this, 3, to(TWO, "Heard"), PendingIntent.FLAG_IMMUTABLE).send(); return wait(said); });
    }

    private String ordered(Intent intent) throws InterruptedException {
        BlockingQueue<String> end = new LinkedBlockingQueue<>();
        sendOrderedBroadcast(intent, null, new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent it) { end.add(getResultCode() + " " + getResultData()); }
        }, other, 3, "x", null);
        return wait(end);
    }

    // The share sheet and "Open with"

    private void sheets() {
        PendingIntent choice = PendingIntent.getBroadcast(this, 4, new Intent("dev.apkbox.OWN").setPackage(getPackageName()), PendingIntent.FLAG_MUTABLE);
        Intent text = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Hello from One, which has a few things to say about sharing.").putExtra("to", back());
        check("the share sheet gives text to the app that is tapped", "created Share.*SEND null null Hello from One.* 6: 5 apkbox:answer.*", () -> {
            startActivityForResult(Intent.createChooser(new Intent(text).putExtra("answer", 5), null, choice.getIntentSender()), 6);
            phone("shot text");
            phone("tap Two takes it");
            return wait(said) + " " + wait(results);
        });
        check("and says which one it was", "own ComponentInfo.*two.Share.", () -> wait(chosen));
        check("closing it cancels", "7: 0 null", () -> { startActivityForResult(Intent.createChooser(text, "Say it"), 7); phone("tap Close"); return wait(results); });
        check("it copies text", "8: 0 null Hello from One.*", () -> {
            startActivityForResult(Intent.createChooser(text, null).putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, new ComponentName[] {new ComponentName(THREE, THREE + ".Share")}), 8);
            phone("lacks Three");
            phone("tap Copy");
            return wait(results) + " " + getSystemService(android.content.ClipboardManager.class).getPrimaryClip().getItemAt(0).getText();
        });
        Intent both = web("apkboxboth:x").putExtra("to", back());
        check("asks which app opens a link", "created Link.*", () -> { startActivity(both); phone("tap Three"); phone("shot open"); phone("tap Just once"); return wait(said); });
        check("asks again, and then always takes that one", "created Link.*created Link.*", () -> {
            startActivity(both);
            phone("tap Two");
            phone("tap Always");
            String first = wait(said);
            front();
            startActivity(both);
            return first + wait(said);
        });
    }

    // Files

    private void files() throws Exception {
        Uri picture = Uri.parse("content://" + getPackageName() + ".files/sun");
        Bitmap bitmap = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.drawColor(0xff4a90d9);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(0xffffc83d);
        canvas.drawCircle(300, 200, 110, paint);
        try (OutputStream out = openFileOutput("picture.png", 0)) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
        int two = packages.getPackageUid(TWO, 0);
        Intent send = new Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, picture).putExtra("to", back());
        check("another app reads a shared picture, but no other address", ".*\\d+ bytes: .PNG.* image/png, not others", () -> { startActivity(new Intent(send).setComponent(new ComponentName(TWO, TWO + ".Share")).putExtra("back", true)); return wait(said); });
        check("and no more once its activity has finished", "-1", () -> {
            front();
            int may = 0;
            for (int i = 0; i < 40 && (may = checkUriPermission(picture, 0, two, Intent.FLAG_GRANT_READ_URI_PERMISSION)) == 0; i++) Thread.sleep(50);
            return may;
        });
        check("without a grant it may not", ".*SecurityException.*", () -> { startActivity(to(TWO, "Show").putExtra(Intent.EXTRA_STREAM, picture)); return wait(said); });
        check("grants an address by hand", ".*bytes: .PNG.*", () -> { grantUriPermission(TWO, picture, Intent.FLAG_GRANT_READ_URI_PERMISSION); startActivity(to(TWO, "Show").putExtra(Intent.EXTRA_STREAM, picture)); return wait(said); });
        check("and takes that back", ".*SecurityException.*", () -> { revokeUriPermission(picture, Intent.FLAG_GRANT_READ_URI_PERMISSION); startActivity(to(TWO, "Show").putExtra(Intent.EXTRA_STREAM, picture)); return wait(said); });
        check("a bitmap goes along in an intent", ".*320 ffffc83d", () -> { startActivity(to(TWO, "Show").putExtra("picture", Bitmap.createBitmap(bitmap, 0, 0, 320, 240))); return wait(said); });
        check("shares a picture through the sheet", "created Share.*bytes: .PNG.*", () -> { startActivity(Intent.createChooser(send, null)); phone("shot image"); phone("tap Two takes it"); return wait(said); });
        check("saves a picture on the Mac", "9: 0 null", () -> { startActivityForResult(Intent.createChooser(send, null), 9); phone("tap Save to Downloads"); return wait(results); });
        phone("saved");
    }

    // Apps that do not run

    private void background() throws Exception {
        IBinder[] echo = new IBinder[1];
        CountDownLatch there = new CountDownLatch(1), gone = new CountDownLatch(1);
        ServiceConnection connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder binder) { echo[0] = binder; there.countDown(); }
            @Override public void onServiceDisconnected(ComponentName name) { gone.countDown(); }
        };
        check("connects to a service", "true true echo x", () -> bindService(to(TWO, "Echo"), connection, BIND_AUTO_CREATE) + " " + there.await(12, TimeUnit.SECONDS) + " " + echo(echo[0]));
        check("hears that its app ended", "true", () -> { phone("quit"); return gone.await(8, TimeUnit.SECONDS); });
        unbindService(connection);
        check("starts a service", "started", () -> { startService(to(TWO, "Echo")); return wait(said); });
        check("a service keeps its app until the user opens it", "started", () -> { startService(to(TWO, "Echo")); return wait(said); });
        await("opened");
        check("another app's activity opens on top of an open app", "10: 7 .*", () -> { startActivityForResult(to(TWO, "Show").putExtra("answer", 7), 10); wait(said); return wait(results); });
        await("stays");
        startService(to(TWO, "Echo"));
        wait(said);
        await("rested");    // nothing uses the app any more, so it ends
        check("reads a provider", "5000 row 4999", () -> {
            try (android.database.Cursor rows = getContentResolver().query(Uri.parse("content://" + TWO + ".facts/all"), null, null, null)) {
                rows.moveToLast();
                return rows.getCount() + " " + rows.getString(1).trim();
            }
        });
        check("knows the type of its data", "vnd.apkbox/fact", () -> getContentResolver().getType(Uri.parse("content://" + TWO + ".facts/1")));
    }

    // Broadcasts within one app, which apksim delivers

    private void own() throws Exception {
        BlockingQueue<String> got = new LinkedBlockingQueue<>();
        class Listener extends BroadcastReceiver {
            private final String name;
            private final boolean stops;
            Listener(String name, int priority, boolean stops, String permission, String... actions) {
                this.name = name;
                this.stops = stops;
                IntentFilter filter = new IntentFilter();
                filter.setPriority(priority);
                for (String each : actions) filter.addAction(each);
                registerReceiver(this, filter, permission, other, RECEIVER_NOT_EXPORTED);
            }
            @Override public void onReceive(Context context, Intent intent) {
                got.add(name + " " + intent.getAction().replaceAll(".*\\.", "") + (isInitialStickyBroadcast() ? " sticky" : ""));
                if (isOrderedBroadcast()) setResultData(getResultData() + name);
                if (stops) abortBroadcast();
            }
        }
        Listener low = new Listener("low", 1, false, null, "own.A", "own.B"), high = new Listener("high", 2, false, null, "own.A"), stop = new Listener("stop", 2, true, null, "own.B");
        check("own: registered receivers", "(low|high) A(low|high) A", () -> { sendBroadcast(new Intent("own.A")); return wait(got) + wait(got); });
        check("own: ordered by priority, with a result", "3 xhighlow", () -> ordered(new Intent("own.A")));
        check("own: aborted", "3 xstop", () -> ordered(new Intent("own.B")));
        got.clear();
        unregisterReceiver(low);
        unregisterReceiver(high);
        unregisterReceiver(stop);
        check("own: unregistered", "nothing", () -> { sendBroadcast(new Intent("own.A")); return quiet(got); });
        check("own: a class in the manifest", "own null", () -> { sendBroadcast(new Intent(this, Own.class)); return wait(chosen); });
        check("own: battery is there at once", "it BATTERY_CHANGED sticky", () -> { Listener it = new Listener("it", 0, false, null, Intent.ACTION_BATTERY_CHANGED); String said = wait(got); unregisterReceiver(it); return said; });
        if (!getIntent().getStringExtra("parts").contains("audit")) return;
        // What the system would say. apksim is silent about these, so they are not checks.
        Listener system = new Listener("it", 0, false, "dev.apkbox.apps.one.NOBODY", "own.C", Intent.ACTION_TIME_TICK, Intent.ACTION_LOCALE_CHANGED, Intent.ACTION_CONFIGURATION_CHANGED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_SCREEN_OFF, Intent.ACTION_SCREEN_ON);
        sendBroadcast(new Intent("own.C"));
        for (String each : new String[] {"permission", "night", "locale", "power", "minute"}) {
            phone(each);
            Log.i("APPSTEST", "pass (audit) own: " + each + ": " + (each.equals("minute") ? wait(got) + " " + wait(got) + " " + wait(got) : quiet(got) + " " + quiet(got)));
        }
        unregisterReceiver(system);
    }

    private static String echo(IBinder to) throws android.os.RemoteException {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        data.writeString("x");
        to.transact(1, data, reply, 0);
        return reply.readString();
    }
}
