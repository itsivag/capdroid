package life;

import android.app.Activity;
import android.app.Application;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.function.BooleanSupplier;

/** What happened, in order, and what should have. */
final class Trace {
    static Application app;
    static volatile boolean callbacks;
    static final List<Activity> alive = new ArrayList<>(); // from onCreate to onDestroy, oldest first
    private static final List<String> seen = new ArrayList<>();
    static final Handler main = new Handler(Looper.getMainLooper());
    static int failed;

    static void add(String what) {
        Log.i("LIFE", what);
        synchronized (seen) { seen.add(what); }
    }

    static String name(Activity a) { String n = a.getClass().getSimpleName(); return n.isEmpty() ? "?" : n; }

    static String take() {
        synchronized (seen) {
            String all = String.join(" ", seen);
            seen.clear();
            return all;
        }
    }

    private static String peek() { synchronized (seen) { return String.join(" ", seen); } }

    interface Work { void run() throws Exception; }

    static void onMain(Work work) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        Exception[] error = new Exception[1];
        main.post(() -> {
            try { work.run(); } catch (Exception e) { error[0] = e; }
            done.countDown();
        });
        done.await();
        if (error[0] != null) throw error[0];
    }

    static boolean until(BooleanSupplier it, int ms) throws InterruptedException {
        for (long end = System.nanoTime() + ms * 1000000L; !it.getAsBoolean(); Thread.sleep(5)) if (System.nanoTime() > end) return false;
        return true;
    }

    static void report(String name, boolean ok, String more) {
        if (!ok) failed++;
        Log.i("LIFETEST", (ok ? "pass " : "FAIL ") + name + (ok ? "" : more));
    }

    /** A difference from Android that stays. */
    static void known(String name, boolean ok) { Log.i("LIFETEST", (ok ? "pass " : "differs ") + name); }

    static void check(String name, BooleanSupplier it) throws Exception { report(name, until(it, 4000), ""); }

    static void same(String name, Object expected, Object got) { report(name, expected.equals(got), " | expected " + expected + " | got " + got); }

    /** What happens because of the work, in this order and nothing more. Alternatives are separated by a bar. */
    static void expect(String name, String expected, Work work) throws Exception {
        String early = take();
        if (!early.isEmpty()) report(name + " (before it)", false, " | late: " + early);
        try { work.run(); } catch (Exception e) { report(name, false, " | " + Log.getStackTraceString(e)); return; }
        String[] any = expected.split(" \\| ");
        until(() -> { String now = peek(); for (String each : any) if (each.equals(now)) return true; return false; }, 3000);
        Thread.sleep(80);
        String got = take();
        boolean ok = false;
        for (String each : any) ok |= each.equals(got);
        report(name, ok, "\n    expected " + expected + "\n    got      " + got);
    }

    static boolean has(String name) { synchronized (alive) { return alive.stream().anyMatch(it -> name(it).equals(name)); } }

    static Activity find(String name) {
        synchronized (alive) {
            for (int i = alive.size() - 1; i >= 0; i--) if (name(alive.get(i)).equals(name)) return alive.get(i);
        }
        throw new IllegalStateException("no activity " + name);
    }
}
