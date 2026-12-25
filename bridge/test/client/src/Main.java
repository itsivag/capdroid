package dev.apkbox.ipcclient;
import android.app.Activity; import android.content.*; import android.net.Uri; import android.os.*; import android.util.Log; import java.util.*; import java.util.concurrent.*;
public class Main extends Activity {
    static final String S = "dev.apkbox.ipcserver";
    interface Work { Object go() throws Throwable; }
    interface Put { void in(Parcel p); }
    static void check(String what, String want, Work work) {
        String got;
        try { got = "" + work.go(); } catch (Throwable e) { got = e.getClass().getSimpleName() + ": " + e.getMessage(); }
        Log.i("IPCTEST", (got.matches(want) ? "pass " : "FAIL ") + what + (got.matches(want) ? "" : ": " + got + " instead of " + want));
    }
    static Parcel call(IBinder b, int code, Put put) throws RemoteException {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        d.writeInterfaceToken("dev.apkbox.IEcho"); if (put != null) put.in(d);
        b.transact(code, d, r, 0); r.readException(); return r;
    }
    final BlockingQueue<Object> events = new LinkedBlockingQueue<>();
    final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName n, IBinder b) { events.add(b); }
        @Override public void onServiceDisconnected(ComponentName n) { events.add("disconnected " + n.getShortClassName() + " main=" + (Looper.myLooper() == Looper.getMainLooper())); }
    };
    static Intent echo(String name) { return new Intent().setClassName(S, S + "." + name); }
    @Override public void onCreate(Bundle b) { super.onCreate(b); new Thread(this::run).start(); }
    void run() {
        try { test(); } catch (Throwable e) { Log.i("IPCTEST", "FAIL stopped", e); }
        Log.i("IPCTEST", "done");
    }
    void test() throws Throwable {
        check("sees the other app", "1.7 2\\d{4}", () -> { var i = getPackageManager().getPackageInfo(S, 0); return i.versionName + " " + i.applicationInfo.uid; });
        check("does not see a missing app", "NameNotFoundException.*", () -> getPackageManager().getPackageInfo("no.such.app", 0));
        check("connects by class name", "true", () -> bindService(echo("Echo"), connection, BIND_AUTO_CREATE));
        IBinder it = (IBinder) events.poll(5, TimeUnit.SECONDS);
        if (it == null) throw new Exception("never connected");
        check("gets a reply from another process", "hi from (?!" + android.os.Process.myPid() + ")\\d+", () -> call(it, 1, p -> p.writeString("hi")).readString());
        check("is called back while it waits", "callback said pong", () -> call(it, 2, p -> p.writeStrongBinder(new Binder() {
            @Override protected boolean onTransact(int c, Parcel d, Parcel r, int f) { r.writeString(d.readString().replace("ping", "pong")); return true; } })).readString());
        check("is known to the service by its package", "other dev.apkbox.ipcclient", () -> call(it, 3, null).readString());
        check("gets the service's exception", "IllegalStateException: on purpose", () -> call(it, 4, null));
        check("sends without waiting, in order", "500 true", () -> { for (int i = 0; i < 500; i++) { Parcel p = Parcel.obtain(); p.writeInterfaceToken("dev.apkbox.IEcho"); p.writeInt(i); it.transact(5, p, null, IBinder.FLAG_ONEWAY); } Thread.sleep(400); return call(it, 6, null).readString(); });
        check("sends and gets 700 KB", "true", () -> { byte[] x = new byte[700_000]; new Random(1).nextBytes(x); return Arrays.equals(x, call(it, 7, p -> p.writeByteArray(x)).createByteArray()); });
        check("gets its own object back as itself", "true", () -> { Binder mine = new Binder(); return call(it, 8, p -> p.writeStrongBinder(mine)).readStrongBinder() == mine; });
        check("the same remote object stays the same", "true", () -> { IBinder o = call(it, 12, null).readStrongBinder(); return call(it, 8, p -> p.writeStrongBinder(o)).readStrongBinder() == o; });
        check("sends objects inside other data", "deep true 60 42", () -> { Bundle x = new Bundle(); x.putString("s", "deep"); x.putBinder("b", new Binder()); IBinder[] l = new IBinder[60]; for (int i = 0; i < 60; i++) l[i] = i % 7 == 0 ? null : new Binder(); return call(it, 9, p -> { p.writeBundle(x); p.writeBinderArray(l); p.writeInt(42); }).readString(); });
        check("unknown calls return false", "false", () -> { Parcel d = Parcel.obtain(), r = Parcel.obtain(); return it.transact(77, d, r, 0); });
        check("many threads at once", "2000", () -> { ExecutorService pool = Executors.newFixedThreadPool(8); List<Future<Boolean>> all = new ArrayList<>(); for (int i = 0; i < 2000; i++) { String s = "n" + i; all.add(pool.submit(() -> call(it, 1, p -> p.writeString(s)).readString().startsWith(s + " "))); } int n = 0; for (var f : all) if (f.get(10, TimeUnit.SECONDS)) n++; pool.shutdown(); return n; });
        check("connects by action, to a Messenger", "31 kept", () -> { BlockingQueue<Object> q = new LinkedBlockingQueue<>(); ServiceConnection c = new ServiceConnection() { @Override public void onServiceConnected(ComponentName n, IBinder b) { q.add(b); } @Override public void onServiceDisconnected(ComponentName n) {} };
            if (!bindService(new Intent("dev.apkbox.ECHO").setPackage(S).putExtra("kind", "messenger").setType("a/b").setTypeAndNormalize(null), c, BIND_AUTO_CREATE)) return "not bound";
            Messenger m = new Messenger((IBinder) q.poll(5, TimeUnit.SECONDS)); HandlerThread t = new HandlerThread("t"); t.start(); BlockingQueue<String> a = new LinkedBlockingQueue<>();
            Message msg = Message.obtain(null, 30); Bundle x = new Bundle(); x.putString("k", "kept"); msg.setData(x); msg.replyTo = new Messenger(new Handler(t.getLooper()) { @Override public void handleMessage(Message r) { a.add(r.what + " " + r.getData().getString("k")); } }); m.send(msg); return a.poll(5, TimeUnit.SECONDS); });
        check("cannot use a private service", "SecurityException.*|false", () -> { boolean ok = bindService(echo("Closed"), connection, BIND_AUTO_CREATE); return ok ? "connected: " + events.poll(1, TimeUnit.SECONDS) : false; });
        check("cannot use a service without its permission", "SecurityException.*|false", () -> { boolean ok = bindService(echo("Guarded"), connection, BIND_AUTO_CREATE); return ok ? "connected: " + events.poll(1, TimeUnit.SECONDS) : false; });
        check("the service sees which permissions it has", "0/0 -1/-1 0/0 0/0 -1/-1 -1/-1", () -> call(it, 14, null).readString());
        check("starts a service", ".*Echo.*", () -> startService(echo("Echo")));
        check("sends a broadcast", "hello unbound \\d", () -> { sendBroadcast(echo("Heard").putExtra("word", "hello")); Thread.sleep(400); return call(it, 10, null).readString(); });
        check("calls a content provider", "m:a:dev.apkbox.ipcclient", () -> getContentResolver().call(Uri.parse("content://" + S + ".facts"), "m", "a", null).getString("fact"));
        check("frees objects the other app no longer uses", "true", () -> { List<java.lang.ref.WeakReference<Binder>> all = new ArrayList<>(); for (int i = 0; i < 300; i++) { Binder o = new Binder(); all.add(new java.lang.ref.WeakReference<>(o)); call(it, 8, p -> p.writeStrongBinder(o)); }
            for (int i = 0; i < 30; i++) { call(it, 13, null); System.gc(); Thread.sleep(50); if (all.stream().filter(r -> r.get() != null).count() <= 2) return true; } return all.stream().filter(r -> r.get() != null).count() + " left"; });
        long t0 = System.nanoTime(); for (int i = 0; i < 2000; i++) call(it, 1, p -> p.writeString("x")); Log.i("IPCTEST", "time per call: " + (System.nanoTime() - t0) / 2000 / 1000 + " µs");
        CountDownLatch died = new CountDownLatch(1); it.linkToDeath(died::countDown, 0);
        call(it, 99, null);
        check("hears that the other app died", "true", () -> died.await(3, TimeUnit.SECONDS));
        check("is told it is disconnected", "disconnected .Echo main=true", () -> events.poll(3, TimeUnit.SECONDS));
        check("calls then fail as on Android", "DeadObjectException.*", () -> call(it, 1, p -> p.writeString("x")));
        check("the dead object says so", "false false", () -> it.isBinderAlive() + " " + it.pingBinder());
    }
}
