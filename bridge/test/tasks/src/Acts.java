package tasks;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Intent;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import java.io.BufferedReader;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Activities that write what happens to them into one file for all apps, and do what test.py tells them. */
public final class Acts {
    private static final String bus = System.getenv("APKBOX_BUS");
    private static final List<Activity> alive = new ArrayList<>();
    private static boolean listens;
    private static LocalSocket door; // closed if nothing refers to it

    public static class A extends Activity {
        void add(String what) {
            try (FileOutputStream out = new FileOutputStream(bus + "/trace", true)) {
                out.write((getPackageName().replaceAll(".*\\.", "") + "." + getClass().getSimpleName() + "." + what + "\n").getBytes());
            } catch (java.io.IOException e) {
                throw new IllegalStateException(e);
            }
        }
        @Override protected void onCreate(Bundle state) { super.onCreate(state); alive.add(this); add("create"); listen(this); }
        @Override protected void onStart() { super.onStart(); add("start"); }
        @Override protected void onRestart() { super.onRestart(); add("restart"); }
        @Override protected void onResume() { super.onResume(); add("resume"); }
        @Override protected void onPause() { super.onPause(); add("pause"); }
        @Override protected void onStop() { super.onStop(); add("stop"); }
        @Override protected void onNewIntent(Intent intent) { super.onNewIntent(intent); add("new"); }
        @Override protected void onActivityResult(int request, int result, Intent data) { add("result" + request + "," + result); }
        @Override protected void onDestroy() { super.onDestroy(); alive.remove(this); add("destroy"); }
    }
    public static final class B extends A { }
    public static final class C extends A { }
    public static final class Own extends A { }
    public static final class One extends A { }
    public static final class Doc extends A { }
    public static final class Into extends A { }
    public static final class Hid extends A { }

    private static synchronized void listen(Activity first) {
        if (listens) return;
        listens = true;
        String path = bus + "/" + first.getPackageName().replaceAll(".*\\.", "") + ".cmd";
        new java.io.File(path).delete();
        new Thread(() -> {
            try {
                door = new LocalSocket();
                door.bind(new LocalSocketAddress(path, LocalSocketAddress.Namespace.FILESYSTEM));
                LocalServerSocket server = new LocalServerSocket(door.getFileDescriptor());
                while (true) {
                    try (LocalSocket s = server.accept()) {
                        String[] words = new BufferedReader(new InputStreamReader(s.getInputStream())).readLine().split(" ");
                        CompletableFuture<String> answer = new CompletableFuture<>();
                        new Handler(Looper.getMainLooper()).post(() -> {
                            try { answer.complete("" + act(words)); } catch (Exception e) { answer.complete("" + e); }
                        });
                        s.getOutputStream().write((answer.get() + "\n").getBytes());
                    }
                }
            } catch (Exception e) {
                android.util.Log.e("TASKS", "commands ended", e);
            }
        }).start();
    }

    private static Activity find(String name) {
        for (int i = alive.size() - 1; i >= 0; i--) if (alive.get(i).getClass().getSimpleName().equals(name)) return alive.get(i);
        throw new IllegalStateException("no " + name);
    }

    /** "two.B" with flags in hexadecimal, and perhaps data. */
    private static Intent intent(String name, String flags, String data) {
        String[] parts = name.split("\\.");
        return new Intent().setClassName("dev.apkbox.tasks." + parts[0], "tasks.Acts$" + parts[1]).setFlags((int) Long.parseLong(flags, 16)).setData(data == null ? null : Uri.parse(data));
    }

    private static Object act(String[] w) throws Exception {
        Activity it = w.length > 1 && !w[1].equals("-") ? find(w[1]) : alive.get(alive.size() - 1);
        ActivityManager manager = it.getSystemService(ActivityManager.class);
        switch (w[0]) {
            case "start": it.startActivity(intent(w[2], w[3], w.length > 4 ? w[4] : null)); return "ok";
            case "app": it.getApplicationContext().startActivity(intent(w[2], w[3], null)); return "ok";
            case "result": it.startActivityForResult(intent(w[2], w[3], null), 5); return "ok";
            case "several": case "pending": {
                Intent[] all = new Intent[w.length - 3];
                for (int i = 0; i < all.length; i++) all[i] = intent(w[i + 3], i == 0 ? w[2] : "0", null);
                if (w[0].equals("several")) it.startActivities(all);
                else android.app.PendingIntent.getActivities(it, 1, all, android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT).send();
                return "ok";
            }
            case "finish": it.finish(); return "ok";
            case "remove": it.finishAndRemoveTask(); return "ok";
            case "affinity": it.finishAffinity(); return "ok";
            case "back": it.moveTaskToBack(true); return "ok";
            case "task": return it.getTaskId() + " " + it.isTaskRoot();
            case "tasks": { // the first is in front
                List<String> all = new ArrayList<>();
                for (ActivityManager.AppTask each : manager.getAppTasks()) all.add(each.getTaskInfo().topActivity.getShortClassName().replaceAll(".*\\$", "") + each.getTaskInfo().numActivities);
                return String.join(" ", all);
            }
            case "recent": return manager.getRecentTasks(9, 0).size() + " " + manager.getRunningTasks(9).size();
            case "front": case "end": for (ActivityManager.AppTask each : manager.getAppTasks()) {
                if (!each.getTaskInfo().topActivity.getClassName().endsWith("$" + w[2])) continue;
                if (w[0].equals("front")) each.moveToFront(); else each.finishAndRemoveTask();
                return "ok";
            } return "no such task";
        }
        return "what?";
    }
}
