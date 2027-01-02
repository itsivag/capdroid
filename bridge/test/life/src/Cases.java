package life;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityManager.RunningAppProcessInfo;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.IBinder;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Leads the app through its cases and compares what the activities saw with what Android does. Without the bridge (no
 * APKBOX_INSTANCE) it shows what apksim does by itself.
 */
final class Cases {
    static final boolean bridge = System.getenv("APKBOX_INSTANCE") != null;
    private static final String FIRST = ".create %.start %.postCreate %.resume %.postResume %.top+", LAST = "%.stop %.destroy";

    /** Every % stands for the activity's name. */
    private static String of(String name, String what) { return (what.startsWith(".") ? name : "") + what.replace("%", name); }
    static String up(String name) { return of(name, FIRST); }
    private static String leaves(String name) { return of(name, "%.top- %.leave %.pause"); }
    private static String ends(String name) { return of(name, "%.top- %.pause"); }
    private static String gone(String name) { return of(name, LAST); }
    private static String stops(String name) { return of(name, "%.stop %.save"); }
    private static String back(String name) { return of(name, "%.restart %.start %.resume %.postResume %.top+"); }
    static String again(String name) { return of(name, "%.top- %.pause %.stop %.save ") + remade(name); }
    static String remade(String name) { return of(name, "%.destroy ") + restored(name); }
    static String restored(String name) { return of(name, "%.create %.start %.restore %.postCreate %.resume %.postResume %.top+"); }

    static Trace.Work start(String from, String to, int flags) {
        return () -> Trace.onMain(() -> Trace.find(from).startActivity(new Intent().setClassName(Trace.app, "life.Acts$" + to).setFlags(flags)));
    }
    static Trace.Work start(String from, String to) { return start(from, to, 0); }
    static Trace.Work finish(String name) { return () -> Trace.onMain(() -> Trace.find(name).finish()); }

    static Acts.Logged act(String name) { return (Acts.Logged) Trace.find(name); }

    /** A method of an object of the engine's: apksim's, or our own, which has all its classes in one package. */
    private static Object sim(String type, String method, Object... args) throws Exception {
        Object known = Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "activity");
        boolean own = known.getClass().getName().startsWith("capdroid.");
        Class<?> c = known.getClass().getClassLoader().loadClass(own ? "capdroid.engine." + type.substring(type.indexOf('.') + 1) : "com.droidsim." + type);
        Method get = c.getDeclaredMethod("get");
        get.setAccessible(true);
        Object it = get.invoke(null);
        for (Method m : c.getDeclaredMethods()) {
            if (m.getName().equals(method) && m.getParameterCount() == args.length) { m.setAccessible(true); return m.invoke(it, args); }
        }
        throw new NoSuchMethodException(method);
    }
    static Trace.Work rotate(String to) { return () -> sim("wm.DisplayController", "rotate", to); }
    private static Trace.Work night(boolean on) { return () -> sim("wm.DisplayController", "setNight", on, on ? 2 : 1, "test", true); }
    static Trace.Work key(String name) { return () -> sim("wm.InputDispatcher", "keyPress", Arrays.asList(name)); }

    /** Asks the bridge, as capdroid does, and waits for it. */
    static void ask(String request) throws Exception {
        LocalSocket s = new LocalSocket();
        s.connect(new LocalSocketAddress(System.getenv("APKBOX_BUS") + "/" + System.getenv("APKBOX_INSTANCE") + ".tray", LocalSocketAddress.Namespace.FILESYSTEM));
        byte[] bytes = request.getBytes(StandardCharsets.UTF_8);
        s.getOutputStream().write(ByteBuffer.allocate(4 + bytes.length).putInt(bytes.length).put(bytes).array());
        while (s.getInputStream().read() >= 0) { }
        s.close();
    }
    static Trace.Work home() { return () -> ask("background\t1"); }
    static Trace.Work show() { return () -> ask("foreground"); }

    static int importance() {
        RunningAppProcessInfo info = new RunningAppProcessInfo();
        ActivityManager.getMyMemoryState(info);
        return info.importance;
    }

    static void run(Intent first) {
        try {
            String mode = first.getStringExtra("mode");
            if ("die".equals(mode)) Death.before();
            else if ("idle".equals(mode)) return;
            else {
                all(first);
                if (Trace.failed == 0) Log.i("LIFETEST", "all passed");
                Log.i("LIFETEST", "done");
                if (!bridge) Trace.expect("back on the root activity", ends("A") + " A.stop A.save", key("BACK"));
            }
        } catch (Throwable e) {
            Log.e("LIFETEST", "FAIL stopped", e);
            Log.i("LIFETEST", "done");
        }
    }

    private static void all(Intent first) throws Exception {
        Trace.same("cold start", "App.attach First.create Prov.create App.create " + up("A"), settle());
        Trace.same("intent extras of the start", "v", first.getStringExtra("k"));
        Trace.check("focus after the start", () -> act("A").focus);

        // Between activities
        Trace.expect("A starts B", leaves("A") + " " + up("B") + " " + stops("A"), start("A", "B"));
        Trace.same("paused, not finishing", "falsefalse", act("A").pausing);
        Trace.expect("B finishes", ends("B") + " " + back("A") + " " + gone("B"), finish("B"));
        start("A", "B").run();
        settle();
        Trace.check("B has focus", () -> act("B").focus);
        Trace.expect("Back from B", ends("B") + " " + back("A") + " " + gone("B"), key("BACK"));
        Trace.expect("translucent T over A", leaves("A") + " " + up("T"), start("A", "T"));
        Trace.expect("T finishes", ends("T") + " A.resume A.postResume A.top+ " + gone("T"), finish("T"));
        Trace.expect("finish() in onCreate", leaves("A") + " F.create F.destroy A.resume A.postResume A.top+ | " + leaves("A") + " F.create A.resume A.postResume A.top+ F.destroy", start("A", "F"));
        Trace.onMain(() -> act("A").startActivityForResult(new Intent(act("A"), Acts.R.class), 3));
        settle();
        Trace.expect("result", ends("R") + " A.restart A.start A.result3,-1,hello A.resume A.postResume A.top+ " + gone("R"), finish("R"));
        Trace.expect("three at once", "", () -> { start("A", "B").run(); settle(); start("B", "T").run(); settle(); });
        Trace.expect("opaque C over T over B", leaves("T") + " " + up("C") + " " + stops("B") + " " + stops("T") + " | " + leaves("T") + " " + up("C") + " " + stops("T") + " " + stops("B"), start("T", "C"));
        Trace.expect("back to T, and B behind it", ends("C") + " T.restart T.start T.resume T.postResume T.top+ B.restart B.start " + gone("C") + " | " + ends("C") + " T.restart T.start T.resume T.postResume B.restart B.start T.top+ " + gone("C") + " | "
                + ends("C") + " B.restart B.start T.restart T.start T.resume T.postResume T.top+ " + gone("C") + " | " + ends("C") + " T.restart T.start T.resume T.postResume T.top+ " + gone("C") + " B.restart B.start", finish("C"));
        Trace.expect("back to B", ends("T") + " B.resume B.postResume B.top+ " + gone("T"), finish("T"));

        // Launch modes and flags. The stack is A B.
        Trace.expect("to C", leaves("B") + " " + up("C") + " " + stops("B"), start("B", "C"));
        Trace.expect("CLEAR_TOP | SINGLE_TOP", ends("C") + " B.restart B.start B.new B.resume B.postResume B.top+ " + gone("C") + " | " + leaves("C") + " B.restart B.start B.new B.resume B.postResume B.top+ " + gone("C"),
                start("C", "B", Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        start("B", "C").run();
        settle();
        Trace.expect("REORDER_TO_FRONT", leaves("C") + " A.restart A.start A.new A.resume A.postResume A.top+ " + stops("C"), start("C", "A", Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        Trace.expect("back to C", "", () -> { start("A", "B", Intent.FLAG_ACTIVITY_REORDER_TO_FRONT).run(); settle(); finish("C").run(); settle(); });
        Trace.expect("CLEAR_TOP, standard", "", () -> { start("B", "C").run(); settle(); Activity old = Trace.find("B"); start("C", "B", Intent.FLAG_ACTIVITY_CLEAR_TOP).run(); settle();
            Trace.report("  makes a new B", Trace.find("B") != old && old.isDestroyed() && act("B").resumedTop, ""); });
        Trace.expect("singleTop from below", leaves("B") + " " + up("Top") + " " + stops("B"), start("B", "Top"));
        Trace.expect("singleTop again", ends("Top") + " Top.new Top.resume Top.postResume Top.top+", start("Top", "Top"));
        finish("Top").run();
        settle();
        Trace.expect("singleTask", leaves("B") + " " + up("Task") + " " + stops("B"), start("B", "Task"));
        start("Task", "C").run();
        settle();
        Trace.expect("singleTask again", ends("C") + " Task.restart Task.start Task.new Task.resume Task.postResume Task.top+ " + gone("C") + " | " + leaves("C") + " Task.restart Task.start Task.new Task.resume Task.postResume Task.top+ " + gone("C"), start("C", "Task"));
        finish("Task").run();
        settle();
        Trace.expect("singleInstance", leaves("B") + " " + up("One") + " " + stops("B"), start("B", "One"));
        Trace.known("  is a task of its own", act("One").getTaskId() != act("B").getTaskId());
        finish("One").run();
        settle();
        start("B", "R", Intent.FLAG_ACTIVITY_NO_HISTORY).run();
        settle();
        Trace.expect("NO_HISTORY", leaves("R") + " " + up("C") + " " + gone("R") + " | " + leaves("R") + " " + up("C") + " " + stops("R") + " R.destroy", start("R", "C"));
        finish("C").run();
        settle();

        // Configuration. The stack is A B.
        act("B").kept = 42;
        Trace.expect("rotation", again("B"), rotate("90"));
        Trace.same("  its saved state", "create42 42", act("B").saved + " " + act("B").kept);
        Trace.same("  and its kept object", "kept object", act("B").object);
        Trace.expect("return to A, which was rotated meanwhile", ends("B") + " " + remade("A") + " " + gone("B"), finish("B"));
        Trace.expect("rotation back", again("A"), rotate("0"));
        Trace.expect("night", again("A"), night(true));
        Trace.expect("day", again("A"), night(false));
        Trace.expect("recreate()", again("A"), () -> Trace.onMain(() -> act("A").recreate()));
        Trace.expect("resize, same resources", "A.config", () -> sim("wm.DisplayController", "resize", 1000, 1600));
        Trace.expect("locale", again("A"), () -> Trace.app.getSystemService(android.app.LocaleManager.class).setApplicationLocales(android.os.LocaleList.forLanguageTags("de")));
        start("A", "K").run();
        settle();
        Trace.expect("rotation, handled", "K.config", rotate("90"));
        Trace.expect("rotation back, handled", "K.config", rotate("0"));
        Trace.expect("night, handled", "K.config", night(true));
        Trace.expect("day, handled", "K.config", night(false));
        finish("K").run();
        settle();

        // Fragments and the callbacks around each step
        Trace.expect("with a fragment", leaves("A") + " V.create part.attach part.create part.view V.start part.start V.postCreate V.resume part.resume V.postResume V.top+ " + stops("A"), start("A", "V"));
        Trace.check("  it moves", () -> { Acts.V v = (Acts.V) act("V"); return v.surface && v.draws > 3 && v.steps > 3; });
        Trace.expect("  and ends", "V.top- part.pause V.pause " + back("A") + " part.stop V.stop part.destroyView part.destroy part.detach V.destroy", finish("V"));
        Trace.callbacks = true;
        Trace.expect("callbacks at the start", "A.top- A.leave (A.prePaused) (A.paused) A.pause (A.postPaused) (B.preCreated) (B.created) B.create (B.postCreated) (B.preStarted) (B.started) B.start (B.postStarted) B.postCreate "
                + "(B.preResumed) (B.resumed) B.resume B.postResume (B.postResumed) B.top+ (A.preStopped) (A.stopped) A.stop (A.postStopped) (A.preSaved) (A.saved) A.save (A.postSaved)", start("A", "B"));
        Trace.expect("callbacks at the end", "B.top- (B.prePaused) (B.paused) B.pause (B.postPaused) A.restart (A.preStarted) (A.started) A.start (A.postStarted) (A.preResumed) (A.resumed) A.resume A.postResume (A.postResumed) A.top+ "
                + "(B.preStopped) (B.stopped) B.stop (B.postStopped) (B.preDestroyed) (B.destroyed) B.destroy (B.postDestroyed)", finish("B"));
        Trace.callbacks = false;

        // Services
        ServiceConnection bound = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName n, IBinder b) { Trace.add("connected"); }
            @Override public void onServiceDisconnected(ComponentName n) { Trace.add("disconnected"); }
        };
        Intent srv = new Intent(Trace.app, Srv.class);
        Trace.expect("started and bound", "Srv.create Srv.command1 Srv.bind connected", () -> { Trace.app.startService(srv); Trace.app.bindService(srv, bound, Context.BIND_AUTO_CREATE); });
        Trace.expect("stopped, still bound", "", () -> Trace.app.stopService(srv));
        Trace.expect("unbound", "Srv.unbind Srv.destroy", () -> Trace.app.unbindService(bound));
        try { Class.forName("life.X").getMethod("cases").invoke(null); } catch (ClassNotFoundException e) { Log.i("LIFETEST", "(without androidx)"); }
        if (bridge) Away.all();
    }

    /** What happens until nothing has for a moment. */
    static String settle() throws InterruptedException {
        StringBuilder all = new StringBuilder();
        for (int quiet = 0; quiet < 12; Thread.sleep(10)) {
            String more = Trace.take();
            quiet = more.isEmpty() ? quiet + 1 : 0;
            if (!more.isEmpty()) all.append(all.length() == 0 ? "" : " ").append(more);
        }
        return all.toString();
    }
}
