package org.capdroid.test.downloads;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.util.Log;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Uses the DownloadManager and says in the log what it gets; check.py serves the files and reads the log. */
public class Loads extends Activity {
    private final Set<Long> told = ConcurrentHashMap.newKeySet();
    private DownloadManager manager;
    private String web;

    private static void say(String what) {
        Log.i("DLTEST", what);
    }

    private static void check(String what, Object wanted, Object got) {
        say(Objects.equals("" + wanted, "" + got) ? "ok " + what : "FAIL " + what + ": " + got + ", not " + wanted);
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        manager = getSystemService(DownloadManager.class);
        web = getIntent().getStringExtra("web");
        registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                told.add(intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1));
            }
        }, new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE), RECEIVER_EXPORTED);
        new Thread(() -> {
            try {
                if (getIntent().hasExtra("again")) {
                    again();
                } else {
                    first();
                }
            } catch (Throwable e) {
                say("FAIL " + Log.getStackTraceString(e).replace("\n", " | "));
            }
            say("done");
        }).start();
    }

    private static File place(String name) {
        return new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), name);
    }

    private long get(String path, String name) {
        return manager.enqueue(new DownloadManager.Request(Uri.parse(web + path)).setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
                .addRequestHeader("X-Test", "yes"));
    }

    private String column(long id, String column) {
        try (Cursor c = manager.query(new DownloadManager.Query().setFilterById(id))) {
            return c.moveToFirst() ? c.getString(c.getColumnIndexOrThrow(column)) : "gone";
        }
    }

    private String state(long id) {
        try (Cursor c = manager.query(new DownloadManager.Query().setFilterById(id))) {
            return c.moveToFirst() ? c.getInt(c.getColumnIndexOrThrow("status")) + " " + c.getInt(c.getColumnIndexOrThrow("reason")) : "gone";
        }
    }

    /** The status and reason once it is over, and the broadcast has arrived. */
    private String end(long id) throws InterruptedException {
        for (int i = 0; i < 100 && !told.contains(id); i++) {
            Thread.sleep(50);
        }
        check("broadcast for " + id, true, told.contains(id));
        return state(id);
    }

    private String read(long id) throws Exception {
        try (var in = new ParcelFileDescriptor.AutoCloseInputStream(manager.openDownloadedFile(id))) {
            return new String(in.readAllBytes());
        }
    }

    private void first() throws Exception {
        long missing = get("/missing", "missing.txt");
        check("404", "16 404", end(missing));
        check("404 leaves no file", false, place("missing.txt").exists());

        long moved = get("/moved", "moved.txt");
        check("redirect", "8 0", end(moved));
        check("redirect keeps the headers", "X-Test=yes", read(moved));
        long loop = get("/loop", "loop.txt");
        check("endless redirect", "16 1005", end(loop));

        long same = get("/echo", "moved.txt");
        check("same name", "8 0", end(same));
        check("same name gets -1", Uri.fromFile(place("moved-1.txt")), column(same, "local_uri"));
        check("the first stays", "X-Test=yes", read(moved));

        check("remove", 1, manager.remove(same));
        check("removed row", "gone", state(same));
        check("removed file", false, place("moved-1.txt").exists());

        long running = get("/endless", "endless.txt");
        for (int i = 0; i < 100 && !place("endless.txt").exists(); i++) {
            Thread.sleep(50);
        }
        check("running", true, place("endless.txt").exists());
        check("remove while running", 1, manager.remove(running));
        Thread.sleep(500);
        check("its file is gone", false, place("endless.txt").exists());

        try (FileOutputStream out = new FileOutputStream(place("made.txt"))) {
            out.write("made here".getBytes());
        }
        long made = manager.addCompletedDownload("Made", "by hand", false, "text/plain", place("made.txt").getPath(), 9, false);
        check("completed download", "8 0", state(made));
        check("its address", "content://downloads/all_downloads/" + made, manager.getUriForDownloadedFile(made));
        check("its type", "text/plain", manager.getMimeTypeForDownloadedFile(made));
        check("its content", "made here", read(made));

        long slow = get("/slow", "slow.txt");
        for (int i = 0; i < 100 && !place("slow.txt").exists(); i++) {
            Thread.sleep(50);
        }
        try (FileOutputStream out = openFileOutput("slow", MODE_PRIVATE)) {
            out.write(("" + slow).getBytes());
        }
    }

    /** After the app was killed in the middle of "slow". */
    private void again() throws Exception {
        long slow;
        try (FileInputStream in = openFileInput("slow")) {
            slow = Long.parseLong(new String(in.readAllBytes()));
        }
        check("interrupted download ends", "8 0", end(slow));
        check("whole", "first half, second half", read(slow));
        check("under its own name", Uri.fromFile(place("slow.txt")), column(slow, "local_uri"));
        check("no second file", false, place("slow-1.txt").exists());
    }
}
