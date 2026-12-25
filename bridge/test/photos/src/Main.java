package dev.apkbox.photos;

import android.app.Activity;
import android.app.RecoverableSecurityException;
import android.content.*;
import android.database.*;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.provider.MediaStore.Images.Media;
import android.util.Log;
import android.util.Size;
import java.io.*;
import java.util.*;

/** Three apps from one source: writer (may read photos), reader (all files access) and other (no permission). They take turns with files in a folder. */
public class Main extends Activity {
    interface Test { Object run() throws Exception; }
    ContentResolver to;
    File turns;
    final Uri images = Media.EXTERNAL_CONTENT_URI;
    final Set<String> heard = Collections.synchronizedSet(new HashSet<>());

    void check(String what, Object wanted, Test test) {
        Object got;
        try { got = test.run(); } catch (Throwable e) { got = e.getClass().getSimpleName() + " " + e.getMessage(); }
        boolean ok = wanted instanceof Class ? ("" + got).startsWith(((Class<?>) wanted).getSimpleName()) : Objects.equals("" + wanted, "" + got);
        Log.i("PHOTOS", (ok ? "ok    " : "FAIL  ") + what + (ok ? "" : ": " + got + ", not " + wanted));
    }

    void did(String turn) throws IOException { new File(turns, turn).createNewFile(); }
    void after(String turn) throws Exception {
        for (int i = 0; i < 160; i++) { if (new File(turns, turn).exists()) return; Thread.sleep(50); }
        Log.i("PHOTOS", "FAIL  waited for " + turn);
    }
    boolean hears(String uri) throws Exception { for (int i = 0; i < 100 && !heard.contains(uri); i++) Thread.sleep(50); return heard.contains(uri); }

    String one(Uri uri, String... columns) {
        try (Cursor c = to.query(uri, columns, null, null, null)) {
            if (!c.moveToFirst()) return "nothing";
            List<String> all = new ArrayList<>();
            for (String each : columns) all.add(c.getString(c.getColumnIndexOrThrow(each)));
            return String.join(" ", all);
        }
    }
    String names() {
        try (Cursor c = to.query(images, new String[] {"_display_name"}, null, null, "_display_name")) {
            List<String> all = new ArrayList<>();
            while (c.moveToNext()) all.add(c.getString(0));
            return all.toString();
        }
    }
    static Uri uri(File turns, String name) throws IOException { return Uri.parse(new String(java.nio.file.Files.readAllBytes(new File(turns, name).toPath()))); }

    byte[] jpeg(int color) {
        Bitmap b = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888);
        b.eraseColor(color);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.JPEG, 90, out);
        return out.toByteArray();
    }
    void write(Uri to, byte[] what) throws IOException { try (OutputStream out = this.to.openOutputStream(to, "w")) { out.write(what); } }
    int read(Uri uri) throws IOException { try (InputStream in = to.openInputStream(uri)) { return in.readAllBytes().length; } }
    ContentValues values(Object... all) {
        ContentValues v = new ContentValues();
        for (int i = 0; i < all.length; i += 2) v.put((String) all[i], all[i + 1].toString());
        return v;
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        to = getContentResolver();
        turns = new File(getIntent().getStringExtra("turns"));
        if (!getPackageName().endsWith("late")) to.registerContentObserver(images, true, new ContentObserver(new Handler(getMainLooper())) {
            @Override public void onChange(boolean self, Uri uri) { heard.add("" + uri); }
        });
        new Thread(() -> {
            try {
                if (getPackageName().endsWith("writer")) writer(); else if (getPackageName().endsWith("reader")) reader(); else if (getPackageName().endsWith("late")) late(); else other();
            } catch (Throwable e) { Log.i("PHOTOS", "FAIL  " + Log.getStackTraceString(e)); }
            Log.i("PHOTOS", "done");
            try {
                did(getPackageName());
                for (String each : new String[] {"writer", "reader", "other", "late"}) after("dev.apkbox.photos." + each);
            } catch (Exception e) { }
            android.os.Process.killProcess(android.os.Process.myPid());
        }).start();
    }

    void writer() throws Exception {
        after("reader ready"); after("other ready");
        Uri made = to.insert(images, values("_display_name", "red.jpg", "mime_type", "image/jpeg", "relative_path", "DCIM/Camera", "is_pending", 1));
        check("a new photo is not on the list before it is complete", "[drop.jpg]", this::names);
        byte[] red = jpeg(Color.RED);
        write(made, red);
        check("it is published", 1, () -> to.update(made, values("is_pending", 0), null, null));
        check("what the list says about it", "red.jpg DCIM/Camera/ Camera image/jpeg 640 480 " + red.length + " 0 " + getPackageName(),
                () -> one(made, "_display_name", "relative_path", "bucket_display_name", "mime_type", "width", "height", "_size", "is_pending", "owner_package_name"));
        check("its path leads to it", (long) red.length, () -> new File(one(made, "_data")).length());
        check("its path is on the app's storage", true, () -> one(made, "_data").startsWith(Environment.getExternalStorageDirectory() + "/DCIM/Camera/"));
        check("its thumbnail", "320x240 red", () -> { Bitmap b = to.loadThumbnail(made, new Size(320, 240), null).copy(Bitmap.Config.ARGB_8888, false); int p = b.getPixel(9, 9); return b.getWidth() + "x" + b.getHeight() + (Color.red(p) > 240 && Color.green(p) < 15 ? " red" : " " + Integer.toHexString(p)); });
        Uri twin = to.insert(images, values("_display_name", "red.jpg", "mime_type", "image/jpeg", "relative_path", "DCIM/Camera"));
        check("a second one of that name", "red (1).jpg", () -> one(twin, "_display_name"));
        check("deleting it", "1 nothing", () -> to.delete(twin, null, null) + " " + one(twin, "_id"));
        check("a folder that is not for photos", IllegalArgumentException.class, () -> to.insert(images, values("_display_name", "x.jpg", "relative_path", "Music/x")));
        check("a way out of the folder", IllegalArgumentException.class, () -> to.insert(images, values("_display_name", "x.jpg", "relative_path", "DCIM/../../x")));
        check("folders with counts", "Camera 1", () -> { try (Cursor c = to.query(images, new String[] {"bucket_display_name", "COUNT(*)"}, "relative_path=?) GROUP BY (bucket_id", new String[] {"DCIM/Camera/"}, null)) { c.moveToFirst(); return c.getString(0) + " " + c.getInt(1); } });
        check("a limit and an order", "red.jpg", () -> { Bundle b = new Bundle(); b.putInt(ContentResolver.QUERY_ARG_LIMIT, 1); b.putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, new String[] {"_id"}); b.putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, 1); try (Cursor c = to.query(images, new String[] {"_display_name"}, b, null)) { c.moveToFirst(); return c.getCount() == 1 ? c.getString(0) : c.getCount(); } });
        File direct = new File(Environment.getExternalStoragePublicDirectory("Pictures"), "direct.jpg");
        try (FileOutputStream out = new FileOutputStream(direct)) { out.write(red); }
        java.util.concurrent.CompletableFuture<Uri> scanned = new java.util.concurrent.CompletableFuture<>();
        android.media.MediaScannerConnection.scanFile(this, new String[] {direct.getPath()}, null, (p, u) -> scanned.complete(u));
        check("a file that the app wrote itself", "direct.jpg", () -> one(scanned.get(5, java.util.concurrent.TimeUnit.SECONDS), "_display_name"));
        direct.delete();
        java.nio.file.Files.write(new File(turns, "uri").toPath(), made.toString().getBytes());
        did("written");
        after("changed");
        check("another app's change arrives", "true blue.jpg", () -> hears("" + made) + " " + one(made, "_display_name"));
        after("own seen");
        grantUriPermission("dev.apkbox.photos.other", made, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        grantUriPermission("dev.apkbox.photos.late", made, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        did("granted");
        after("dropped");
        check("a photo from the Finder is noticed", true, () -> { for (int i = 0; i < 100; i++) { if (heard.size() > 0 && names().contains("finder.png")) return true; Thread.sleep(50); } return names(); });
        check("another app's photo may not be changed", RecoverableSecurityException.class, () -> { try (Cursor c = to.query(images, new String[] {"_id"}, "_display_name='finder.png'", null, null)) { c.moveToFirst(); return to.delete(ContentUris.withAppendedId(images, c.getLong(0)), null, null); } });
        for (String each : new String[] {"reader", "other", "late"}) after("dev.apkbox.photos." + each);
        File list = new File(java.nio.file.Files.readSymbolicLink(Environment.getExternalStoragePublicDirectory("Pictures").toPath()).toFile().getParentFile(), ".apkbox");
        check("the list is deleted while the app runs", "true [blue.jpg, drop.jpg, finder.png] new.jpg", () -> {
            boolean gone = true;
            for (File each : list.listFiles()) gone &= each.delete();
            return (gone && list.delete()) + " " + names() + " " + one(to.insert(images, values("_display_name", "new.jpg", "mime_type", "image/jpeg")), "_display_name");
        });
        check("Android's photo picker", false, () -> new Intent(MediaStore.ACTION_PICK_IMAGES).resolveActivity(getPackageManager()) != null); // no gallery on this phone
    }

    void reader() throws Exception {
        check("access to all files", true, Environment::isExternalStorageManager);
        check("photos that were there before", "[drop.jpg]", this::names);
        check("a turned photo", "640 480 90", () -> { try (Cursor c = to.query(images, new String[] {"width", "height", "orientation"}, null, null, null)) { c.moveToFirst(); return c.getInt(0) + " " + c.getInt(1) + " " + c.getInt(2); } });
        did("reader ready");
        after("written");
        Uri red = uri(turns, "uri");
        check("another app hears about a new photo", true, () -> hears("" + red));
        check("and sees and opens it", "red.jpg true", () -> one(red, "_display_name") + " " + (read(red) > 1000));
        check("renames it", "1 blue.jpg", () -> to.update(red, values("_display_name", "blue.jpg"), null, null) + " " + one(red, "_display_name"));
        write(red, jpeg(Color.BLUE));
        check("moves another to the trash and back", "[blue.jpg] [blue.jpg, drop.jpg]", () -> {
            Uri drop; try (Cursor c = to.query(images, new String[] {"_id"}, "_display_name='drop.jpg'", null, null)) { c.moveToFirst(); drop = ContentUris.withAppendedId(images, c.getLong(0)); }
            to.update(drop, values("is_trashed", 1), null, null); String without = names(); to.update(drop, values("is_trashed", 0), null, null); return without + " " + names(); });
        did("changed");
    }

    /** Has not used the photos before it is given one, as an app that asks for its first photo. */
    void late() throws Exception {
        after("granted");
        Uri given = uri(turns, "uri");
        check("the first photo that an app is given", true, () -> read(given) > 1000);
        check("no permission is kept yet", 0, () -> to.getPersistedUriPermissions().size());
        check("it keeps the permission", given + " true false", () -> {
            to.takePersistableUriPermission(given, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            UriPermission kept = to.getPersistedUriPermissions().get(0);
            return kept.getUri() + " " + kept.isReadPermission() + " " + kept.isWritePermission();
        });
        check("but not one that it was not given", SecurityException.class, () -> { to.takePersistableUriPermission(ContentUris.withAppendedId(images, 1), Intent.FLAG_GRANT_READ_URI_PERMISSION); return ""; });
        check("and gives it back", 0, () -> { to.releasePersistableUriPermission(given, Intent.FLAG_GRANT_READ_URI_PERMISSION); return to.getPersistedUriPermissions().size(); });
    }

    void other() throws Exception {
        check("a folder with own files stays", "[mine.txt]", () -> Arrays.toString(Environment.getExternalStoragePublicDirectory("Movies").list()));
        check("without the permission: no photos", "[]", this::names);
        did("other ready");
        after("written");
        Uri red = uri(turns, "uri");
        check("not even by its address", "nothing", () -> one(red, "_id"));
        check("nor its contents", FileNotFoundException.class, () -> read(red));
        after("changed");
        Uri own = to.insert(images, values("_display_name", "own.jpg", "mime_type", "image/jpeg"));
        write(own, jpeg(Color.GREEN));
        check("its own it sees", "[own.jpg]", this::names);
        did("own seen");
        after("granted");
        check("and one that it was given", "[blue.jpg, own.jpg] true", () -> names() + " " + (read(red) > 1000));
        check("which it may not change", RecoverableSecurityException.class, () -> to.delete(red, null, null));
        to.delete(own, null, null);
        did("other done");
    }
}
