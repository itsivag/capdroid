package dev.apkbox.bridge;

import android.content.Intent;
import android.content.UriPermission;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Which app may open which documents: what the user chose for it in the Picker, and what it passed on. All apps share
 * the list (grants.db in .apkbox of the folder APKBOX_FILES), so the provider's app finds it there, too, and it outlives the
 * phone. An app has a document until it ends, or for good once it says so (takePersistableUriPermission).
 */
final class Access {
    private static final int READ = Grants.READ, WRITE = Grants.WRITE, KEEP = Grants.KEEP, PREFIX = Grants.PREFIX;

    private static SQLiteDatabase db;
    private static long opened;

    private static synchronized SQLiteDatabase db() {
        File file = new File(Documents.folder, ".apkbox/grants.db");
        if (db != null && Photos.inode(file) == opened) return db;
        file.getParentFile().mkdirs();
        SQLiteDatabase open = SQLiteDatabase.openOrCreateDatabase(file, null);
        open.rawQuery("PRAGMA busy_timeout=10000", null).moveToFirst();
        // `flags` is what it may do now, with KEEP if it may keep that; `kept` is what it keeps, since `since`.
        open.execSQL("CREATE TABLE IF NOT EXISTS grants (app TEXT, uri TEXT, flags INTEGER, kept INTEGER DEFAULT 0, given INTEGER, since INTEGER, own INTEGER DEFAULT 0, PRIMARY KEY (app, uri))");
        opened = Photos.inode(file);
        return db = open;
    }

    /** What this app had before it started. It may be running because another app has just given it something. */
    private static String before() { return "given<" + Photos.started() + "-(CASE own WHEN 1 THEN 0 ELSE 60000 END)"; }

    private static final java.util.concurrent.CountDownLatch begun = new java.util.concurrent.CountDownLatch(1);
    private static volatile Thread starting;

    /** The app has just started: what it had only until its end is over. */
    static void start() {
        starting = Thread.currentThread();
        try {
            begin();
        } finally {
            begun.countDown();
        }
    }

    /** Before the app asks for anyone's files: until start() is done, it would find what it lost, and not what it kept. */
    static void ready() {
        if (begun.getCount() == 0 || !Documents.on() || Thread.currentThread() == starting) return;
        try {
            if (begun.await(5, java.util.concurrent.TimeUnit.SECONDS)) return;
            Bridge.log("what the app may open is not known yet", null);
            begun.countDown();  // not again
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void begin() {
        if (!Documents.on() || !new File(Documents.folder, ".apkbox/grants.db").exists()) return;
        Object[] self = {Hidden.self()};
        db().execSQL("DELETE FROM grants WHERE app=? AND kept=0 AND " + before(), self);
        db().execSQL("UPDATE grants SET flags=kept | " + KEEP + " | (flags & " + PREFIX + ") WHERE app=? AND " + before(), self);
        try (Cursor c = db().rawQuery("SELECT uri FROM grants WHERE app=?", new String[] {Hidden.self()})) {
            while (c.moveToNext()) meet(Uri.parse(c.getString(0)));
        }
    }

    /** Who may open a document may also see the app that has it. */
    private static void meet(Uri uri) {
        android.content.pm.ProviderInfo info = Documents.AUTHORITY.equals(uri.getAuthority()) ? null : Grants.provider(uri);
        if (info != null && !info.packageName.equals(Hidden.self())) Apps.met(info.packageName);
    }

    static void give(String app, Uri uri, int flags) {
        if (!Documents.on() || (flags & (READ | WRITE)) == 0) return;
        Object[] row = {app, uri.toString(), app, uri.toString(), app, uri.toString(), app, uri.toString(), System.currentTimeMillis(), app.equals(Hidden.self()) ? 1 : 0};
        String old = " FROM grants WHERE app=? AND uri=?), 0)";
        db().execSQL("INSERT OR REPLACE INTO grants (app, uri, flags, kept, since, given, own) VALUES (?, ?, " + (flags & (READ | WRITE | KEEP | PREFIX)) + " | ifnull((SELECT flags" + old
                + ", ifnull((SELECT kept" + old + ", ifnull((SELECT since" + old + ", ?, ?)", row);
        if (app.equals(Hidden.self())) meet(uri);
    }

    /** What an app may do with a document: READ, WRITE, KEEP, PREFIX. */
    static int flags(String app, Uri uri) {
        if (!Documents.on() || app == null || uri.getAuthority() == null) return 0;
        int all = 0;
        try (Cursor c = db().rawQuery("SELECT uri, flags FROM grants WHERE app=? AND uri LIKE ?", new String[] {app, "content://" + uri.getAuthority() + "/%"})) {
            while (c.moveToNext()) {
                Uri given = Uri.parse(c.getString(0));
                if ((c.getInt(1) & PREFIX) == 0 ? uri.equals(given) : Grants.under(uri, given)) all |= c.getInt(1);
            }
        }
        return all;
    }

    static boolean may(String app, Uri uri, int flags) { return (flags & (READ | WRITE | KEEP) & ~flags(app, uri)) == 0; }

    /** Whether an app has anything of a provider. */
    static boolean reaches(String app, String authorities) {
        if (!Documents.on()) return false;
        for (String each : authorities.split(";")) {
            try (Cursor c = db().rawQuery("SELECT 1 FROM grants WHERE app=? AND uri LIKE ?", new String[] {app, "content://" + each + "/%"})) {
                if (c.moveToFirst()) return true;
            }
        }
        return false;
    }

    /** Takes back an address and what is below it, from one app or from all. */
    static void revoke(Uri uri, String app, int flags) {
        if (!Documents.on()) return;
        int left = ~(flags & (READ | WRITE));
        List<Object[]> hit = new ArrayList<>();
        try (Cursor c = db().rawQuery("SELECT app, uri FROM grants WHERE uri LIKE ?", new String[] {"content://" + uri.getAuthority() + "/%"})) {
            while (c.moveToNext()) if ((app == null || app.equals(c.getString(0))) && Grants.under(Uri.parse(c.getString(1)), uri)) hit.add(new Object[] {c.getString(0), c.getString(1)});
        }
        for (Object[] row : hit) db().execSQL("UPDATE grants SET flags=flags & " + left + ", kept=kept & " + left + " WHERE app=? AND uri=?", row);
        if (!hit.isEmpty()) db().execSQL("DELETE FROM grants WHERE flags & " + (READ | WRITE) + "=0");
    }

    /** In front of Android's service for what apps keep. apksim, which forgets it, only hears of what is not ours. */
    static Object keep(Method method, Object[] args) {
        Object photos = Photos.keep(method, args);
        if (!Documents.on()) return photos;
        ready();
        switch (method.getName()) {
            case "takePersistableUriPermission":    // address, flags, app or null, user
            case "releasePersistableUriPermission": {
                Uri uri = (Uri) args[0];
                if (photos != null || Photos.AUTHORITY.equals(uri.getAuthority())) return photos;
                int how = (Integer) args[1] & (READ | WRITE);
                Object[] row = {Hidden.self(), uri.toString()};
                boolean take = method.getName().startsWith("take");
                try (Cursor c = db().rawQuery("SELECT flags, kept FROM grants WHERE app=? AND uri=?", new String[] {Hidden.self(), uri.toString()})) {
                    if (!c.moveToFirst() || take && (c.getInt(0) & (how | KEEP)) != (how | KEEP)) {
                        throw new SecurityException("No " + (take ? "persistable " : "") + "permission grants found for UID " + android.os.Process.myUid() + " and Uri " + uri);
                    }
                }
                // What it only has because it kept it goes at once.
                db().execSQL("UPDATE grants SET kept=" + (take ? "kept | " + how + ", since=" + System.currentTimeMillis() : "kept & ~" + how
                        + ", flags=CASE WHEN " + before() + " THEN flags & ~" + how + " ELSE flags END") + " WHERE app=? AND uri=?", row);
                return 0;   // it has no result, but null would mean that apksim is to go on
            }
            case "getUriPermissions": {     // app, given to it, only those that are kept
                if (!Hidden.self().equals(args[0]) || !(Boolean) args[1]) return photos;
                List<Object> all = new ArrayList<>();
                if (photos != null) all.addAll((List<?>) Hidden.run(photos, "getList"));
                try (Cursor c = db().rawQuery("SELECT uri, kept, since FROM grants WHERE app=? AND kept!=0", new String[] {Hidden.self()})) {
                    while (c.moveToNext()) {
                        Uri uri = Uri.parse(c.getString(0));
                        if (!Documents.AUTHORITY.equals(uri.getAuthority()) && Grants.provider(uri) == null) continue;  // its app is gone
                        all.add(Hidden.make(UriPermission.class, uri, c.getInt(1), c.getLong(2)));
                    }
                }
                return Hidden.make(Hidden.type("android.content.pm.ParceledListSlice"), all);
            }
            default: return photos;
        }
    }
}
