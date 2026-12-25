package dev.apkbox.bridge;

import android.Manifest.permission;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.app.RecoverableSecurityException;
import android.app.RemoteAction;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Point;
import android.graphics.drawable.Icon;
import android.media.ExifInterface;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.webkit.MimeTypeMap;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Android's list of photos and videos (MediaStore), which all apps on the phone share. The photos are ordinary files in
 * the folder APKBOX_PHOTOS. What a file cannot say about itself, such as its number and the app it belongs to, is in a
 * database next to them. Every app has its own copy of this provider, working on the same folder: nobody has to run
 * for the others. Before it answers, it looks for files that came or went, such as those dropped in from the Finder.
 * With APKBOX_FILES, the list also has the files of any kind in its folders Download and Documents: see Documents.
 */
final class Photos extends ContentProvider {
    static final String AUTHORITY = MediaStore.AUTHORITY;
    private static final List<String> TOP = Arrays.asList("DCIM", "Pictures", "Movies");
    private static final List<String> OTHER = Arrays.asList("Download", "Documents");  // for files of any kind
    private static final int DOWNLOAD = 9;  // stands for the collection Downloads
    private static final int IMAGE = 1, VIDEO = 3, READ = Intent.FLAG_GRANT_READ_URI_PERMISSION, WRITE = Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
    private static final long SETTLE = 3000; // ms after which a file that did not change is taken for complete

    private static final boolean TALK = System.getenv("APKBOX_PHOTOS_LOG") != null;  // to see what an app asks for
    private static File folder;             // the photos
    private static final Map<String, String> places = new HashMap<>(); // where this app sees each of the shared folders
    private static final Map<String, File> homes = new LinkedHashMap<>();   // where they are: TOP, and OTHER if files are shared
    private static Photos it;

    // Setting up

    /** Before the app runs: puts the shared folders on its storage. Folders in which the app has files stay as they are. */
    static void install() {
        String path = System.getenv("APKBOX_PHOTOS");
        if (path == null) return;
        File shared = new File(path), card = Environment.getExternalStorageDirectory();
        String files = System.getenv("APKBOX_FILES");
        for (String each : TOP) homes.put(each, new File(shared, each));
        if (files != null) for (String each : OTHER) homes.put(each, new File(files, each));
        List<String> links = new ArrayList<>();
        try {
            for (Map.Entry<String, File> each : homes.entrySet()) {
                File from = new File(card, each.getKey()), to = each.getValue();
                to.mkdirs();
                if (!to.isDirectory()) throw new IllegalStateException("cannot use " + to);
                boolean linked = link(from, to);
                places.put(each.getKey(), (linked ? from : to).getPath());
                if (linked) links.addAll(Arrays.asList(card.getCanonicalPath() + "/" + each.getKey(), to.getCanonicalPath()));
            }
            // Without this the download manager refuses to write to a link, so then downloads stay in the app's own folder.
            if (!Sockets.folders(links.toArray(new String[0])) && files != null) {
                Bridge.log("downloads are not shared", null);
                for (String each : OTHER) if (Files.isSymbolicLink(new File(card, each).toPath())) Files.delete(new File(card, each).toPath());
                for (String each : OTHER) places.put(each, homes.get(each).getPath());
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        folder = shared;
    }

    /** The file that a path on the list means. */
    private static File at(String path) {
        int cut = path.indexOf('/');
        return cut < 0 ? homes.get(path) : new File(homes.get(path.substring(0, cut)), path.substring(cut + 1));
    }

    /** The shared folders by name, or none. For Documents. */
    static Map<String, File> homes() { return on() && homes.containsKey("Download") ? homes : java.util.Collections.emptyMap(); }

    private static boolean other(String path) { return OTHER.contains(path.substring(0, path.indexOf('/'))); }

    private static boolean link(File from, File to) {
        try {
            if (Files.isSymbolicLink(from.toPath())) {
                if (Files.readSymbolicLink(from.toPath()).equals(to.toPath())) return true;
                Files.delete(from.toPath());        // from when the photos were in another folder
            } else if (from.exists()) {
                String[] in = from.list();
                if (in == null || in.length > 0) return false;
                Files.delete(from.toPath());        // refuses if something is in it after all
            }
            from.getParentFile().mkdirs();
            Files.createSymbolicLink(from.toPath(), to.toPath());
            return true;
        } catch (IOException e) {
            Bridge.log("the shared photos are not in " + from, e);
            return false;
        }
    }

    static boolean on() { return folder != null; }

    /** What the activity manager says when the app asks for the provider. */
    static synchronized Object holder() {
        ProviderInfo info = new ProviderInfo();
        info.authority = AUTHORITY;
        info.name = Photos.class.getName();
        info.packageName = "com.android.providers.media.module";
        info.applicationInfo = new android.content.pm.ApplicationInfo(Hidden.info());
        info.exported = info.grantUriPermissions = true;
        if (it == null) {
            Photos made = new Photos();
            made.attachInfo(Hidden.app() != null ? Hidden.app() : (android.content.Context) Hidden.run(Hidden.process(), "getSystemContext"), info);
            it = made;
        }
        return Hidden.holder(info, ((android.os.IInterface) Hidden.run(it, "getIContentProvider")).asBinder());
    }

    @Override public boolean onCreate() { return true; }

    private SQLiteDatabase db;
    private long opened;    // the list's file

    private synchronized SQLiteDatabase db() {
        File own = new File(folder, ".apkbox"), file = new File(own, "library.db");
        // The user may delete the folder while apps run. What is still being read keeps the old list, so it is not closed here.
        if (db != null && (db.isDbLockedByCurrentThread() || inode(file) == opened)) return db;
        own.mkdirs();
        SQLiteDatabase open = SQLiteDatabase.openOrCreateDatabase(file, null);
        open.rawQuery("PRAGMA busy_timeout=10000", null).moveToFirst();
        open.beginTransaction();    // one app at a time
        try {
            open.execSQL("CREATE TABLE IF NOT EXISTS files (_id INTEGER PRIMARY KEY AUTOINCREMENT, path TEXT UNIQUE, seen INTEGER, settled INTEGER DEFAULT 1,"
                    + " media_type INTEGER, mime_type TEXT, _display_name TEXT, title TEXT, relative_path TEXT, bucket_id INTEGER, bucket_display_name TEXT, _size INTEGER,"
                    + " date_added INTEGER, date_modified INTEGER, datetaken INTEGER, date_expires INTEGER, width INTEGER, height INTEGER, orientation INTEGER, duration INTEGER,"
                    + " is_pending INTEGER DEFAULT 0, is_trashed INTEGER DEFAULT 0, is_favorite INTEGER DEFAULT 0, owner_package_name TEXT, description TEXT, isprivate INTEGER,"
                    + " generation_added INTEGER, generation_modified INTEGER)");
            open.execSQL("CREATE TABLE IF NOT EXISTS folders (path TEXT PRIMARY KEY, seen INTEGER)");
            open.execSQL("CREATE TABLE IF NOT EXISTS grants (app TEXT, id INTEGER, flags INTEGER, given INTEGER, PRIMARY KEY (app, id))");
            open.execSQL("CREATE TABLE IF NOT EXISTS about (generation INTEGER, version TEXT)");
            open.execSQL("INSERT INTO about SELECT 1, ? WHERE NOT EXISTS (SELECT 1 FROM about)", new Object[] {UUID.randomUUID().toString()});
            // An app may open what it was given until it ends, unless it was given for longer.
            // Those for the time that the app ran before. It may be running because it was just given one.
            open.execSQL("DELETE FROM grants WHERE app=? AND flags & " + Grants.KEEP + "=0 AND given<?", new Object[] {self(), started() - 60000});
            open.setTransactionSuccessful();
        } finally {
            open.endTransaction();
        }
        opened = inode(file);
        looked = 0;
        return db = open;
    }

    static long inode(File file) {
        try {
            return android.system.Os.stat(file.getPath()).st_ino;
        } catch (android.system.ErrnoException e) {
            return 0;
        }
    }

    private static String self() { return Hidden.self(); }

    static long started() { return System.currentTimeMillis() - (android.os.SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime()); }

    private long number(String sql, Object... args) {
        String[] texts = new String[args.length];
        for (int i = 0; i < args.length; i++) texts[i] = "" + args[i];
        try (Cursor found = db().rawQuery(sql, texts)) {
            return found.moveToFirst() ? found.getLong(0) : 0;
        }
    }

    /** Counts the changes. In a transaction. */
    private long next() {
        db().execSQL("UPDATE about SET generation=generation+1");
        return number("SELECT generation FROM about");
    }

    // The files

    private long looked, took;

    /** Brings the list up to date with the folder. Only folders that changed are read. With very many folders, not for every question. */
    private synchronized void refresh(boolean now) {
        db();
        long start = System.nanoTime();
        if (!now && looked != 0 && took > 2000000 && start - looked < 300000000) return;
        looked = start;
        Map<String, Long> known = new HashMap<>();
        try (Cursor all = db().rawQuery("SELECT path, seen FROM folders", null)) {
            while (all.moveToNext()) known.put(all.getString(0), all.getLong(1));
        }
        List<String> changed = new ArrayList<>(), gone = new ArrayList<>();
        for (Map.Entry<String, Long> each : known.entrySet()) {
            File at = at(each.getKey());
            if (!at.isDirectory()) gone.add(each.getKey());
            else if (date(at) != each.getValue()) changed.add(each.getKey());
        }
        for (String top : homes.keySet()) if (!known.containsKey(top)) changed.add(top);
        List<String> unsettled = new ArrayList<>();
        try (Cursor all = db().rawQuery("SELECT path FROM files WHERE settled=0", null)) {
            while (all.moveToNext()) unsettled.add(all.getString(0));
        }
        for (String each : writing) if (!unsettled.contains(each)) unsettled.add(each);
        took = System.nanoTime() - start;
        if (TALK) android.util.Log.i("apkbox-photos", "looked at " + known.size() + " folders in " + took / 1000 + " us");
        if (changed.isEmpty() && gone.isEmpty() && unsettled.isEmpty()) return;
        Set<Uri> news = new LinkedHashSet<>();
        db().beginTransaction();
        try {
            for (String path : gone) {
                forget(path, null, news);
                db().delete("folders", "path=?", new String[] {path});
            }
            for (String path : changed) read(path, known, news);
            for (String path : unsettled) if (at(path).isFile()) see(path, null, news);
            db().setTransactionSuccessful();
        } finally {
            db().endTransaction();
        }
        tell(news);
    }

    private static long date(File of) {
        try {
            return Files.getLastModifiedTime(of.toPath()).to(TimeUnit.NANOSECONDS);
        } catch (IOException e) {
            return -1;
        }
    }

    private void read(String path, Map<String, Long> known, Set<Uri> news) {
        File at = at(path);
        long date = date(at);   // before reading, so that what comes meanwhile counts as new
        File[] in = at.listFiles();
        if (in == null) return;
        Set<String> names = new HashSet<>();
        for (File each : in) names.add(each.getName());
        forget(path, names, news);
        boolean hidden = names.contains(".nomedia");
        for (File each : in) {
            String name = each.getName(), below = path + "/" + name;
            if (name.startsWith(".") || hidden) continue;   // an app's unfinished and deleted photos have such names, and are in the list already
            if (other(below) && Files.isSymbolicLink(each.toPath())) continue; // it may lead out of the folder
            if (!each.isDirectory()) see(below, null, news);
            else if (!known.containsKey(below) && !Files.isSymbolicLink(each.toPath())) read(below, known, news);
        }
        db().execSQL("INSERT OR REPLACE INTO folders VALUES (?, ?)", new Object[] {path, date});
    }

    /** Takes what is no longer in a folder off the list. */
    private void forget(String path, Set<String> left, Set<Uri> news) {
        try (Cursor all = db().rawQuery("SELECT _id, path, media_type FROM files WHERE path LIKE ? ESCAPE '\\'", new String[] {path.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "/%"})) {
            while (all.moveToNext()) {
                String name = all.getString(1).substring(path.length() + 1);
                if (left != null && (name.contains("/") || left.contains(name))) continue;
                drop(all.getLong(0));
                add(news, all.getLong(0), all.getInt(2));
            }
        }
    }

    private void drop(long id) {
        db().delete("files", "_id=" + id, null);
        db().delete("grants", "id=" + id, null);
        next();
    }

    private static String type(String name) {
        int dot = name.lastIndexOf('.');
        String type = dot < 0 ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(dot + 1).toLowerCase(Locale.ROOT));
        return type == null ? "" : type;
    }

    private static int kind(String type) { return type == null ? 0 : type.startsWith("image/") ? IMAGE : type.startsWith("video/") ? VIDEO : 0; }

    /** Android's number for the kind of a file. */
    private static int media(String type) {
        return kind(type) != 0 ? kind(type) : type.startsWith("audio/") ? 2 : type.startsWith("text/") || type.matches("application/(pdf|rtf|epub.zip|msword|vnd\\.(ms-|openxmlformats|oasis).*)") ? 6 : 0;
    }

    /** Puts a file on the list, or what changed about it. Returns its number, or 0 if it is neither a photo or video nor in a folder for others. */
    private long see(String path, String owner, Set<Uri> news) {
        File file = at(path);
        String name = file.getName();
        long date = date(file), size = file.length(), id = 0;
        String type = type(name);
        try (Cursor known = db().rawQuery("SELECT _id, seen, _size, mime_type FROM files WHERE path=?", new String[] {path})) {
            if (known.moveToFirst()) {
                id = known.getLong(0);
                if (!known.isNull(3)) type = known.getString(3);
                if (known.getLong(1) == date && known.getLong(2) == size) {
                    if (System.currentTimeMillis() - date / 1000000 > SETTLE) db().execSQL("UPDATE files SET settled=1 WHERE _id=" + id);
                    return id;
                }
            }
        }
        if (kind(type) == 0 && !other(path) || date == -1) return 0;
        if (type.isEmpty()) type = "application/octet-stream";
        ContentValues row = new ContentValues();
        row.put("seen", date);
        row.put("settled", System.currentTimeMillis() - date / 1000000 > SETTLE ? 1 : 0);
        row.put("_size", size);
        row.put("date_modified", date / 1000000000);
        describe(file, kind(type), row);
        long generation = next();
        row.put("generation_modified", generation);
        if (id != 0) {
            db().update("files", row, "_id=" + id, null);
        } else {
            place(row, path, name);
            row.put("mime_type", type);
            row.put("media_type", media(type));
            row.put("date_added", System.currentTimeMillis() / 1000);
            row.put("generation_added", generation);
            row.put("owner_package_name", owner);
            id = db().insertOrThrow("files", null, row);
        }
        add(news, id, kind(type));
        return id;
    }

    /** What follows from where a file is, and its name as apps see it. */
    private static void place(ContentValues row, String path, String name) {
        String in = path.substring(0, path.lastIndexOf('/'));
        int dot = name.lastIndexOf('.');
        row.put("path", path);
        row.put("_display_name", name);
        row.put("title", dot > 0 ? name.substring(0, dot) : name);
        row.put("relative_path", in + "/");
        row.put("bucket_id", ("/storage/emulated/0/" + in).toLowerCase(Locale.ROOT).hashCode());    // as on a phone
        row.put("bucket_display_name", in.substring(in.lastIndexOf('/') + 1));
    }

    private static void describe(File file, int kind, ContentValues row) {
        Long taken = null;
        try {
            if (file.length() == 0) return;
            if (kind == IMAGE) {
                BitmapFactory.Options size = new BitmapFactory.Options();
                size.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(file.getPath(), size);
                if (size.outWidth > 0) {
                    row.put("width", size.outWidth);
                    row.put("height", size.outHeight);
                }
                ExifInterface exif = new ExifInterface(file.getPath());
                int turned = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0);
                row.put("orientation", turned == ExifInterface.ORIENTATION_ROTATE_90 ? 90 : turned == ExifInterface.ORIENTATION_ROTATE_180 ? 180 : turned == ExifInterface.ORIENTATION_ROTATE_270 ? 270 : 0);
                taken = (Long) Hidden.run(exif, "getDateTimeOriginal");
                if (taken == null || taken < 0) taken = (Long) Hidden.run(exif, "getDateTime");
            } else if (kind == VIDEO) {
                try (MediaMetadataRetriever video = new MediaMetadataRetriever()) {
                    video.setDataSource(file.getPath());
                    put(row, "width", video.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
                    put(row, "height", video.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
                    put(row, "orientation", video.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION));
                    put(row, "duration", video.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
                }
            }
        } catch (IOException | RuntimeException | LinkageError | AssertionError e) {
            // Not a complete file, or of a kind that this Android cannot read: the list has it without these.
        }
        row.put("datetaken", taken != null && taken > 0 ? taken : (Long) file.lastModified());
    }

    private static void put(ContentValues row, String name, String number) { if (number != null) row.put(name, Long.parseLong(number)); }

    // Telling about changes

    private static void add(Set<Uri> news, long id, int kind) {
        for (String volume : new String[] {"external", "external_primary"}) {
            if (kind == IMAGE || kind == VIDEO) news.add(Uri.parse("content://media/" + volume + (kind == VIDEO ? "/video" : "/images") + "/media/" + id));
            if (homes.containsKey("Download")) news.add(Uri.parse("content://media/" + volume + "/downloads/" + id));
            news.add(Uri.parse("content://media/" + volume + "/file/" + id));
        }
    }

    private static void tell(Set<Uri> news) {
        if (news.isEmpty() || Hidden.app() == null) return;
        Set<Uri> what = news;
        if (news.size() > 40) { // too many to name
            what = new LinkedHashSet<>();
            for (Uri each : news) what.add(Uri.parse(each.toString().replaceAll("/\\d+$", "")));
        }
        Hidden.app().getContentResolver().notifyChange(what, null, 0);
    }

    private static boolean watching;

    /** Somebody wants to hear about photos: those that come from outside, too. */
    static synchronized void watch() {
        if (watching || !on()) return;
        watching = true;
        Thread thread = new Thread(() -> {
            for (;;) {
                android.os.SystemClock.sleep(1500);
                try {
                    if (Hidden.app() == null) continue;
                    holder();
                    it.refresh(false);
                } catch (RuntimeException e) {
                    Bridge.log("could not look for new photos", e);
                }
            }
        }, "apkbox-photos");
        thread.setDaemon(true);
        thread.start();
    }

    // Who may do what

    static boolean holds(String what) {
        try {
            PackageInfo info = Hidden.app().getPackageManager().getPackageInfo(self(), PackageManager.GET_PERMISSIONS);
            return info.requestedPermissions != null && Arrays.asList(info.requestedPermissions).contains(what);
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private static boolean granted(String what) { return !Permits.limited() && Hidden.app().checkSelfPermission(what) == PackageManager.PERMISSION_GRANTED; }

    /** All photos and videos, the newest first, for the user to choose from: number, path in the folder, kind, length. */
    static Cursor all() {
        holder();
        it.refresh(true);
        return it.db().rawQuery("SELECT _id, path, media_type, duration FROM files WHERE media_type IN (" + IMAGE + ", " + VIDEO + ") AND is_trashed=0 AND is_pending=0"
                + " ORDER BY ifnull(datetaken, date_modified * 1000) DESC, _id DESC", null);
    }

    static File file(String path) { return new File(folder, path); }

    private static final long CHOSEN = Long.MAX_VALUE;  // the time of what the user gave the app to see, which it keeps when it ends

    static List<Long> chosen() {
        List<Long> all = new ArrayList<>();
        if (!on()) return all;
        holder();
        try (Cursor rows = it.db().rawQuery("SELECT id FROM grants WHERE app=? AND given=" + CHOSEN, new String[] {self()})) {
            while (rows.moveToNext()) all.add(rows.getLong(0));
        }
        return all;
    }

    /** The user chose which photos the app may see. */
    static void select(List<Long> ids) {
        if (!on() || ids.isEmpty() && chosen().isEmpty()) return;
        holder();
        it.db().execSQL("DELETE FROM grants WHERE app=? AND given=" + CHOSEN, new Object[] {self()});
        for (long id : ids) it.db().execSQL("INSERT OR REPLACE INTO grants VALUES (?, ?, " + READ + " | ifnull((SELECT flags FROM grants WHERE app=? AND id=?), 0), " + CHOSEN + ")", new Object[] {self(), id, self(), id});
    }

    /** "Access to all files". Android has the user turn it on in its settings; here an app has it if it asks for it. */
    private static boolean everything() { return Environment.isExternalStorageManager(); }

    /** The rows that this app may see, or with WRITE change. */
    private static String may(int how) {
        String own = "owner_package_name='" + self() + "' OR _id IN (SELECT id FROM grants WHERE app='" + self() + "' AND flags & " + how + "!=0)";
        if (everything()) return "1";
        int target = Hidden.info().targetSdkVersion;
        if (how == WRITE) return target < 30 && granted(permission.WRITE_EXTERNAL_STORAGE) ? "1" : own;
        boolean old = target < 33 && granted(permission.READ_EXTERNAL_STORAGE);
        if (old || granted(permission.READ_MEDIA_IMAGES)) own += " OR media_type=" + IMAGE;
        if (old || granted(permission.READ_MEDIA_VIDEO)) own += " OR media_type=" + VIDEO;
        if (old || granted(permission.READ_MEDIA_AUDIO)) own += " OR media_type=2";
        return own;
    }

    /** Lets another app open a photo, if this one may. */
    static void grant(Uri uri, String to, int flags) {
        long id = id(uri);
        if (!on() || id == 0) return;
        holder();
        for (int each : new int[] {READ, WRITE}) {
            if ((flags & each) != 0 && it.number("SELECT count(*) FROM files WHERE _id=? AND (" + may(each) + ")", id) == 0) {
                throw new SecurityException(self() + " does not have permission to " + uri);
            }
        }
        it.db().execSQL("INSERT OR REPLACE INTO grants VALUES (?, ?, ? | ifnull((SELECT flags FROM grants WHERE app=? AND id=?), 0), ?)", new Object[] {to, id, flags & (READ | WRITE), to, id, System.currentTimeMillis()});
    }

    /**
     * What an app may open for longer than it runs: it says so itself after it was given a photo. KEEP in the list means that
     * it did. For anything but photos the answer is null, and apksim, which forgets it, goes on.
     */
    static Object keep(java.lang.reflect.Method method, Object[] args) {
        if (!on()) return null;
        switch (method.getName()) {
            case "takePersistableUriPermission":    // address, flags, app or null, user
            case "releasePersistableUriPermission": {
                long id = AUTHORITY.equals(((Uri) args[0]).getAuthority()) ? id((Uri) args[0]) : 0;
                if (id == 0) return null;
                int how = (Integer) args[1] & (READ | WRITE);
                holder();
                boolean take = method.getName().startsWith("take");
                if (it.number("SELECT count(*) FROM grants WHERE app=? AND id=? AND flags & " + (take ? how : Grants.KEEP) + "!=0", self(), id) == 0) {
                    throw new SecurityException("No persistable permission grants found for " + args[0]);
                }
                it.db().execSQL("UPDATE grants SET flags=" + (take ? "flags | " : "flags & ~") + Grants.KEEP + " WHERE app=? AND id=?", new Object[] {self(), id});
                return 0;   // it has no result, but null would mean that apksim is to go on
            }
            case "getUriPermissions": {     // app, given to it, only those that are kept
                if (!self().equals(args[0]) || !(Boolean) args[1]) return null;
                holder();
                List<Object> all = new ArrayList<>();
                try (Cursor c = it.db().rawQuery("SELECT id, flags, given, media_type FROM grants JOIN files ON _id=id WHERE app=? AND flags & " + Grants.KEEP + "!=0", new String[] {self()})) {
                    while (c.moveToNext()) {
                        all.add(Hidden.make(android.content.UriPermission.class, uri(c.getLong(0), c.getInt(3)), c.getInt(1) & (READ | WRITE), c.getLong(2)));
                    }
                }
                return Hidden.make(Hidden.type("android.content.pm.ParceledListSlice"), all);
            }
            default: return null;
        }
    }

    static void revoke(Uri uri, String from) {
        if (!on() || id(uri) == 0) return;
        holder();
        it.db().execSQL("DELETE FROM grants WHERE id=? AND (? IS NULL OR app=?)", new Object[] {id(uri), from, from});
    }

    // Addresses

    private static long id(Uri uri) {
        try {
            return kindOf(uri) < 0 ? 0 : Math.max(0, ContentUris.parseId(uri));
        } catch (NumberFormatException | UnsupportedOperationException e) {
            return 0;
        }
    }

    /** IMAGE, VIDEO, DOWNLOAD, 0 for all, or -1 for other things, such as music. */
    private static int kindOf(Uri uri) {
        List<String> path = uri.getPathSegments();
        if (path.size() < 2 || !path.get(0).startsWith("external")) return -1;
        if (path.get(1).equals("file")) return 0;
        if (path.get(1).equals("downloads") && homes.containsKey("Download")) return DOWNLOAD;
        if (path.size() < 3 || !path.get(2).equals("media")) return -1;
        return path.get(1).equals("images") ? IMAGE : path.get(1).equals("video") ? VIDEO : -1;
    }

    private static Uri uri(long id, int kind) {
        return ContentUris.withAppendedId(kind == VIDEO ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI : kind == IMAGE ? MediaStore.Images.Media.EXTERNAL_CONTENT_URI : MediaStore.Files.getContentUri("external"), id);
    }

    // Asking

    private static final Map<String, String> made = new LinkedHashMap<>();     // columns that are not in the table as they are
    static {
        String[] own = {"_id", "media_type", "mime_type", "_display_name", "title", "relative_path", "bucket_id", "bucket_display_name", "_size", "date_added", "date_modified", "datetaken",
                "date_expires", "width", "height", "orientation", "duration", "is_pending", "is_trashed", "is_favorite", "owner_package_name", "description", "isprivate",
                "generation_added", "generation_modified"};
        for (String each : own) made.put(each, each);
        made.put("volume_name", "'external_primary'");
        made.put("is_download", "path LIKE 'Download/%'");
        made.put("group_id", "NULL");
        made.put("parent", "0");
        made.put("resolution", "width || '×' || height");
        made.put("_count", "1");
        for (String each : new String[] {"document_id", "instance_id", "original_document_id", "latitude", "longitude", "picasa_id", "mini_thumb_magic", "artist", "album", "album_artist", "author",
                "composer", "genre", "year", "track", "tags", "category", "language", "bookmark", "bitrate", "capture_framerate", "color_range", "color_standard", "color_transfer", "num_tracks",
                "cd_track_number", "compilation", "disc_number", "writer", "exposure_time", "f_number", "iso", "scene_capture_type", "xmp", "format", "storage_id", "download_uri", "referer_uri",
                "special_format", "_special_format", "oem_metadata", "inferred_date", "_user_id", "is_drm"}) made.put(each, "NULL");
    }

    private String table(String which) {
        StringBuilder all = new StringBuilder("(SELECT CASE");
        for (String top : homes.keySet()) all.append(" WHEN path LIKE '").append(top).append("/%' THEN ").append(android.database.DatabaseUtils.sqlEscapeString(places.get(top))).append(" || substr(path, ").append(top.length() + 1).append(")");
        all.append(" END AS _data");
        made.forEach((name, from) -> all.append(", ").append(from).append(" AS ").append(name));
        return all.append(" FROM files WHERE (").append(which).append("))").toString();
    }

    @Override public Cursor query(Uri uri, String[] columns, String where, String[] args, String order) {
        Bundle how = new Bundle();
        how.putString(ContentResolver.QUERY_ARG_SQL_SELECTION, where);
        how.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args);
        how.putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, order);
        return query(uri, columns, how, null);
    }

    @Override public Cursor query(Uri uri, String[] columns, Bundle asked, CancellationSignal stop) {
        Bundle how = asked == null ? new Bundle() : asked;
        int kind = kindOf(uri);
        if (kind < 0) return new MatrixCursor(columns == null ? new String[] {"_id", "_data"} : columns);
        refresh(false);
        String rows = "(" + may(READ) + ")";
        if (kind > 0) rows += kind == DOWNLOAD ? " AND path LIKE 'Download/%'" : " AND media_type=" + kind;
        long id = id(uri);
        if (id != 0) rows += " AND _id=" + id;
        String where = how.getString(ContentResolver.QUERY_ARG_SQL_SELECTION);
        rows += only("is_pending", how.getInt(MediaStore.QUERY_ARG_MATCH_PENDING), id != 0 || mentions(where, "is_pending") || "1".equals(uri.getQueryParameter("includePending")));
        rows += only("is_trashed", how.getInt(MediaStore.QUERY_ARG_MATCH_TRASHED), id != 0 || mentions(where, "is_trashed"));
        rows += only("is_favorite", how.getInt(MediaStore.QUERY_ARG_MATCH_FAVORITE), true);
        String group = how.getString(ContentResolver.QUERY_ARG_SQL_GROUP_BY), having = how.getString(ContentResolver.QUERY_ARG_SQL_HAVING), order = how.getString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER);
        String[] groups = how.getStringArray(ContentResolver.QUERY_ARG_GROUP_COLUMNS), sorts = how.getStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS);
        if (group == null && groups != null) group = String.join(",", groups);
        if (order == null && sorts != null && sorts.length > 0) {
            order = String.join(",", sorts);
            if (how.getInt(ContentResolver.QUERY_ARG_SORT_DIRECTION) == ContentResolver.QUERY_SORT_DIRECTION_DESCENDING) order += " DESC";
        }
        String limit = how.getString(ContentResolver.QUERY_ARG_SQL_LIMIT);
        if (limit == null) limit = uri.getQueryParameter("limit");
        if (limit == null && (how.containsKey(ContentResolver.QUERY_ARG_LIMIT) || how.containsKey(ContentResolver.QUERY_ARG_OFFSET))) {
            limit = how.getInt(ContentResolver.QUERY_ARG_LIMIT, -1) + " OFFSET " + how.getInt(ContentResolver.QUERY_ARG_OFFSET, 0);
        }
        String sql = "SELECT " + ("1".equals(uri.getQueryParameter("distinct")) ? "DISTINCT " : "") + (columns == null || columns.length == 0 ? "*" : String.join(", ", columns)) + " FROM " + table(rows)
                + (empty(where) ? "" : " WHERE (" + where + ")") + (empty(group) ? "" : " GROUP BY " + group) + (empty(having) ? "" : " HAVING " + having)
                + " ORDER BY " + (empty(order) ? "_id" : order) + (empty(limit) ? "" : " LIMIT " + limit);
        try {
            Cursor found = db().rawQuery(sql, how.getStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS), stop);
            found.getCount();   // now, not when the app is far from here
            if (TALK) android.util.Log.i("apkbox-photos", found.getCount() + " rows for " + uri + " " + java.util.Arrays.toString(columns) + " where " + where + " " + java.util.Arrays.toString(how.getStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS)) + " by " + order + " limit " + limit);
            found.setNotificationUri(Hidden.app().getContentResolver(), uri);
            return found;
        } catch (SQLiteException e) {
            if (("" + e.getMessage()).contains("no such column")) throw new IllegalArgumentException("Invalid column: " + e.getMessage(), e);
            throw e;
        }
    }

    private static boolean empty(String of) { return of == null || of.trim().isEmpty(); }
    private static boolean mentions(String where, String column) { return where != null && where.toLowerCase(Locale.ROOT).contains(column); }

    private static String only(String column, int how, boolean otherwise) {
        switch (how) {
            case MediaStore.MATCH_INCLUDE: return "";
            case MediaStore.MATCH_ONLY: return " AND " + column + "=1";
            case MediaStore.MATCH_EXCLUDE: return " AND " + column + "=0";
            default: return otherwise ? "" : " AND " + column + "=0";
        }
    }

    @Override public String getType(Uri uri) {
        int kind = kindOf(uri);
        if (kind < 0) return null;
        if (id(uri) == 0) return kind == IMAGE ? MediaStore.Images.Media.CONTENT_TYPE : kind == VIDEO ? MediaStore.Video.Media.CONTENT_TYPE : kind == DOWNLOAD ? MediaStore.Downloads.CONTENT_TYPE : null;
        try (Cursor found = db().rawQuery("SELECT mime_type FROM files WHERE _id=" + id(uri), null)) {
            return found.moveToFirst() ? found.getString(0) : null;
        }
    }

    // Changing

    private static final List<String> settable = Arrays.asList("title", "description", "datetaken", "isprivate", "is_favorite", "date_expires", "width", "height", "orientation", "duration");

    @Override public synchronized Uri insert(Uri uri, ContentValues values) {
        int kind = kindOf(uri);
        if (kind < 0 || id(uri) != 0) return null;
        ContentValues asked = values == null ? new ContentValues() : values;
        String data = asked.getAsString("_data");
        if (data != null) {     // how it was done before Android 10: the app writes the file itself
            String path = shared(data);
            if (path == null) return null;
            File file = at(path);
            try {
                file.getParentFile().mkdirs();
                file.createNewFile();
            } catch (IOException e) {
                return null;
            }
            return seen(path);
        }
        String name = asked.getAsString("_display_name"), type = asked.getAsString("mime_type");
        if (empty(name)) name = empty(asked.getAsString("title")) ? "" + System.currentTimeMillis() : asked.getAsString("title");
        boolean photos = kind == IMAGE || kind == VIDEO, any = kind == DOWNLOAD;
        if (empty(type) || photos && type.equals("application/octet-stream")) type = type(name);
        if (photos && (empty(type) || type.equals("application/octet-stream"))) type = kind == VIDEO ? "video/mp4" : "image/jpeg";
        if (kind(type) == 0 && !homes.containsKey("Download")) return null;
        if (empty(type)) type = "application/octet-stream";
        if (photos && kind(type) != kind) throw new IllegalArgumentException("MIME type " + type + " cannot be inserted into " + uri);
        kind = media(type);
        String place = asked.getAsString("relative_path");
        place = where(!empty(place) ? place : photos ? kind == VIDEO ? "Movies" : "Pictures" : "Download", any ? OTHER.subList(0, 1) : photos ? TOP : kind(type) == 0 ? OTHER : null);
        boolean pending = flag(asked, "is_pending");
        long now = System.currentTimeMillis();
        ContentValues row = new ContentValues();
        db().beginTransaction();
        try {
            File file = free(place, named(name, type), pending ? pending(now) : "");
            file.getParentFile().mkdirs();
            if (!file.createNewFile()) throw new IllegalStateException("cannot make " + file);
            String full = file.getName();
            place(row, place + "/" + full, pending ? full.substring(pending(now).length()) : full);
            for (String each : settable) if (asked.containsKey(each)) row.put(each, asked.getAsString(each));
            long generation = next();
            row.put("seen", date(file));
            row.put("settled", 0);
            row.put("_size", 0);
            row.put("mime_type", type);
            row.put("media_type", kind);
            row.put("date_added", now / 1000);
            row.put("date_modified", now / 1000);
            if (!row.containsKey("datetaken")) row.put("datetaken", now);
            row.put("is_pending", pending ? 1 : 0);
            if (pending) row.put("date_expires", now / 1000 + 7 * 86400);
            row.put("owner_package_name", self());
            row.put("generation_added", generation);
            row.put("generation_modified", generation);
            long id = db().insertOrThrow("files", null, row);
            db().setTransactionSuccessful();
            Set<Uri> news = new LinkedHashSet<>();
            add(news, id, kind);
            tell(news);
            return ContentUris.withAppendedId(uri, id);
        } catch (IOException e) {
            throw new IllegalStateException("cannot save " + name, e);
        } finally {
            db().endTransaction();
        }
    }

    private static boolean flag(ContentValues in, String name) {
        Object it = in.get(name);
        return it != null && !it.toString().equals("0") && !it.toString().equals("false");
    }

    private static String pending(long now) { return ".pending-" + (now / 1000 + 7 * 86400) + "-"; }

    /** A folder as an app names it, which has to be in one of the shared ones. */
    private static String where(String asked, java.util.Collection<String> allowed) {
        List<String> parts = new ArrayList<>();
        for (String each : asked.split("/")) {
            if (each.isEmpty() || each.equals(".")) continue;
            if (each.startsWith(".") || each.indexOf('\0') >= 0) throw new IllegalArgumentException("Invalid directory " + asked);
            parts.add(each);
        }
        if (allowed == null) allowed = homes.keySet();
        if (parts.isEmpty() || !allowed.contains(parts.get(0))) throw new IllegalArgumentException("Primary directory " + (parts.isEmpty() ? "" : parts.get(0)) + " not allowed; allowed directories are " + allowed);
        return String.join("/", parts);
    }

    /** The name with the ending that belongs to the type. */
    private static String named(String wanted, String type) {
        String name = wanted.replaceAll("[\\x00-\\x1f/\\\\:*?\"<>|\\x7f]", "_");
        while (name.startsWith(".")) name = "_" + name.substring(1);
        String ending = MimeTypeMap.getSingleton().getExtensionFromMimeType(type);
        return type(name).equals(type) || ending == null || type.equals("application/octet-stream") || name.toLowerCase(Locale.ROOT).endsWith("." + ending) ? name : name + "." + ending;
    }

    /** A file that does not exist yet: "photo.jpg", or else "photo (1).jpg". */
    private File free(String place, String name, String before) {
        int dot = name.lastIndexOf('.');
        String start = dot > 0 ? name.substring(0, dot) : name, end = dot > 0 ? name.substring(dot) : "";
        for (int i = 0; ; i++) {
            String each = i == 0 ? name : start + " (" + i + ")" + end;
            if (at(place + "/" + each).exists() || at(place + "/" + before + each).exists()) continue;
            if (number("SELECT count(*) FROM files WHERE relative_path=? AND _display_name=? AND is_trashed=0", place + "/", each) == 0) return at(place + "/" + before + each);
        }
    }

    /** The files that a call is about and this app sees; asks the user if there are some that it may not change. */
    private List<Long> chosen(Uri uri, String where, String[] args) {
        List<Long> all = new ArrayList<>();
        if (kindOf(uri) < 0) return all;
        try (Cursor found = query(uri, new String[] {"_id"}, where, args, null)) {
            while (found.moveToNext()) all.add(found.getLong(0));
        }
        if (all.isEmpty()) return all;
        String ids = all.toString().substring(1, all.toString().length() - 1);
        if (number("SELECT count(*) FROM files WHERE _id IN (" + ids + ") AND (" + may(WRITE) + ")") == all.size()) return all;
        String why = self() + " has no access to " + uri;
        if (Hidden.info().targetSdkVersion < 29) throw new SecurityException(why);
        List<Uri> uris = new ArrayList<>();
        for (long id : all) uris.add(uri(id, (int) number("SELECT media_type FROM files WHERE _id=" + id)));
        PendingIntent ask = ask("create_write_request", uris, null);
        throw new RecoverableSecurityException(new SecurityException(why), "Allow this app to change the photo?", new RemoteAction(Icon.createWithResource("android", android.R.drawable.ic_menu_edit), "Allow", "Allow", ask));
    }

    @Override public int delete(Uri uri, String where, String[] args) { return delete(chosen(uri, where, args)); }

    private synchronized int delete(List<Long> all) {
        Set<Uri> news = new LinkedHashSet<>();
        db().beginTransaction();
        try {
            for (long id : all) {
                try (Cursor row = db().rawQuery("SELECT path, media_type FROM files WHERE _id=" + id, null)) {
                    if (!row.moveToFirst()) continue;
                    Files.deleteIfExists(at(row.getString(0)).toPath());
                    add(news, id, row.getInt(1));
                }
                drop(id);
            }
            db().setTransactionSuccessful();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } finally {
            db().endTransaction();
        }
        tell(news);
        return all.size();
    }

    @Override public int update(Uri uri, ContentValues values, String where, String[] args) {
        if (values == null || values.isEmpty()) return 0;
        return change(chosen(uri, where, args), values);
    }

    private synchronized int change(List<Long> all, ContentValues asked) {
        Set<Uri> news = new LinkedHashSet<>();
        db().beginTransaction();
        try {
            for (long id : all) change(id, asked, news);
            db().setTransactionSuccessful();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } finally {
            db().endTransaction();
        }
        tell(news);
        return all.size();
    }

    private void change(long id, ContentValues asked, Set<Uri> news) throws IOException {
        ContentValues row = new ContentValues();
        for (String each : settable) if (asked.containsKey(each)) row.put(each, asked.getAsString(each));
        String path;
        int kind;
        boolean read = false;
        try (Cursor now = db().rawQuery("SELECT path, _display_name, relative_path, is_pending, is_trashed, mime_type, media_type FROM files WHERE _id=" + id, null)) {
            if (!now.moveToFirst()) return;
            path = now.getString(0);
            kind = now.getInt(6);
            boolean pending = asked.containsKey("is_pending") ? flag(asked, "is_pending") : now.getInt(3) == 1, trashed = asked.containsKey("is_trashed") ? flag(asked, "is_trashed") : now.getInt(4) == 1;
            List<String> allowed = kind == IMAGE || kind == VIDEO ? null : OTHER;
            String data = asked.getAsString("_data"), moved = data == null ? null : shared(data);
            String name = moved != null ? new File(moved).getName() : asked.containsKey("_display_name") ? named(asked.getAsString("_display_name"), now.getString(5)) : now.getString(1);
            String place = moved != null ? where(new File(moved).getParent(), allowed) : where(asked.containsKey("relative_path") ? asked.getAsString("relative_path") : now.getString(2), allowed);
            boolean same = name.equals(now.getString(1)) && (place + "/").equals(now.getString(2));
            if (!same || pending != (now.getInt(3) == 1) || trashed != (now.getInt(4) == 1)) {
                long expires = System.currentTimeMillis() / 1000 + (trashed ? 30 : 7) * 86400;
                String before = trashed ? ".trashed-" + expires + "-" : pending ? ".pending-" + expires + "-" : "";
                File from = at(path), to = at(place + "/" + before + name);
                if (to.exists() || !same && number("SELECT count(*) FROM files WHERE relative_path=? AND _display_name=? AND is_trashed=0 AND _id!=?", place + "/", name, id) > 0) to = free(place, name, before);
                to.getParentFile().mkdirs();
                Files.move(from.toPath(), to.toPath());
                path = place + "/" + to.getName();
                String title = row.getAsString("title");
                place(row, path, to.getName().substring(before.length()));
                if (title != null) row.put("title", title);
                row.put("is_pending", pending ? 1 : 0);
                row.put("is_trashed", trashed ? 1 : 0);
                if (before.isEmpty()) row.putNull("date_expires");
                else row.put("date_expires", expires);
                read = true;
            }
        }
        row.put("generation_modified", next());
        db().update("files", row, "_id=" + id, null);
        if (read) {     // it may be complete only now
            see(path, null, news);
            String taken = asked.getAsString("datetaken");
            if (taken != null) db().execSQL("UPDATE files SET datetaken=? WHERE _id=" + id, new Object[] {taken});
        }
        add(news, id, kind);
    }

    // Opening

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException { return openFile(uri, mode, null); }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode, CancellationSignal stop) throws FileNotFoundException {
        long id = id(uri);
        if (id == 0) throw new FileNotFoundException("no photo " + uri);
        int how = ParcelFileDescriptor.parseMode(mode);
        boolean writes = how != ParcelFileDescriptor.MODE_READ_ONLY;
        if (writes) chosen(uri, null, null);
        String path = null;
        for (int i = 0; path == null; i++) {    // a second time if it is so new that it is not on the list yet
            try (Cursor row = db().rawQuery("SELECT path FROM files WHERE _id=" + id + " AND (" + may(writes ? WRITE : READ) + ")", null)) {
                if (row.moveToFirst()) path = row.getString(0);
            }
            if (path != null) break;
            if (i == 1) throw new FileNotFoundException("no photo " + uri + " for " + self());
            refresh(true);
        }
        File file = at(path);
        if (!writes) return ParcelFileDescriptor.open(file, how);
        String at = path;
        synchronized (this) {
            writing.add(at);
        }
        return new ParcelFileDescriptor(ParcelFileDescriptor.open(file, how)) {
            @Override public void close() throws IOException {
                super.close();
                written(at);
            }
        };
    }

    private final Set<String> writing = new HashSet<>();    // files that the app opened to write, and may write without us hearing of it

    /** An app closed a file that it had open for writing. */
    private synchronized void written(String path) {
        if (!at(path).isFile()) return;   // renamed since, and looked at then
        Set<Uri> news = new LinkedHashSet<>();
        db().beginTransaction();
        try {
            see(path, null, news);
            db().setTransactionSuccessful();
        } finally {
            db().endTransaction();
        }
        tell(news);
    }

    /** Thumbnails: the photo itself, which Android scales down as it reads it, or a picture from the video. */
    @Override public AssetFileDescriptor openTypedAssetFile(Uri uri, String type, Bundle how, CancellationSignal stop) throws FileNotFoundException {
        Point size = how == null || type == null || !type.startsWith("image/") ? null : how.getParcelable(ContentResolver.EXTRA_SIZE, Point.class);
        ParcelFileDescriptor file = openFile(uri, "r", stop);
        if (size == null) return new AssetFileDescriptor(file, 0, AssetFileDescriptor.UNKNOWN_LENGTH);
        long id = id(uri);
        if (number("SELECT media_type FROM files WHERE _id=" + id) == VIDEO) {
            File small = new File(folder, ".apkbox/" + id + "-" + number("SELECT seen FROM files WHERE _id=" + id) + ".jpg");
            if (!small.exists()) frame(file, small);
            shut(file);
            return new AssetFileDescriptor(ParcelFileDescriptor.open(small, ParcelFileDescriptor.MODE_READ_ONLY), 0, AssetFileDescriptor.UNKNOWN_LENGTH);
        }
        Bundle more = new Bundle();
        more.putInt("android.provider.extra.ORIENTATION", (int) number("SELECT ifnull(orientation, 0) FROM files WHERE _id=" + id));
        return new AssetFileDescriptor(file, 0, AssetFileDescriptor.UNKNOWN_LENGTH, more);
    }

    private static void shut(ParcelFileDescriptor file) {
        try {
            file.close();
        } catch (IOException e) {
            // it was only read
        }
    }

    private static void frame(ParcelFileDescriptor from, File to) throws FileNotFoundException {
        File part = new File(to.getPath() + "." + android.os.Process.myPid());
        try (MediaMetadataRetriever video = new MediaMetadataRetriever(); FileOutputStream out = new FileOutputStream(part)) {
            video.setDataSource(from.getFileDescriptor());
            Bitmap frame = video.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 512, 512);
            if (frame == null) throw new IOException("no picture");
            frame.compress(Bitmap.CompressFormat.JPEG, 85, out);
            Files.move(part.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException e) {
            part.delete();
            throw (FileNotFoundException) new FileNotFoundException("no picture of the video").initCause(e);
        }
    }

    // Other questions

    /** The place in the shared folder of a file that an app names by its path, or null. */
    private static String shared(String named) {
        try {
            File file = new File(named);
            String path = new File(file.getParentFile().getCanonicalFile(), file.getName()).getPath();
            for (String top : homes.keySet()) {
                String root = new File(places.get(top)).getCanonicalPath() + "/";
                if (path.startsWith(root) && path.length() > root.length()) return top + "/" + path.substring(root.length());
            }
            return null;
        } catch (IOException | NullPointerException e) {
            return null;
        }
    }

    /** An app says that it made or changed a file. */
    private synchronized Uri seen(String path) {
        Set<Uri> news = new LinkedHashSet<>();
        long id;
        db().beginTransaction();
        try {
            if (at(path).isFile()) {
                id = see(path, self(), news);
            } else {
                id = 0;
                try (Cursor row = db().rawQuery("SELECT _id, media_type FROM files WHERE path=?", new String[] {path})) {
                    if (row.moveToFirst()) {
                        drop(row.getLong(0));
                        add(news, row.getLong(0), row.getInt(1));
                    }
                }
            }
            db().setTransactionSuccessful();
        } finally {
            db().endTransaction();
        }
        tell(news);
        return id == 0 ? null : uri(id, (int) number("SELECT media_type FROM files WHERE _id=" + id));
    }

    @Override public Bundle call(String method, String arg, Bundle asked) {
        Bundle answer = new Bundle();
        Bundle extras = asked == null ? new Bundle() : asked;
        extras.setClassLoader(Photos.class.getClassLoader());
        switch (method) {
            case "get_version":
                try (Cursor row = db().rawQuery("SELECT version FROM about", null)) {
                    row.moveToFirst();
                    answer.putString(Intent.EXTRA_TEXT, row.getString(0));
                }
                break;
            case "get_generation":
                refresh(false);
                answer.putLong(Intent.EXTRA_INDEX, number("SELECT generation FROM about"));
                break;
            case "scan_file": {
                String path = shared(arg);
                if (path == null) break;
                if (at(path).isDirectory()) refresh(true);
                else answer.putParcelable(Intent.EXTRA_STREAM, seen(path));
                break;
            }
            case "scan_volume":
                refresh(true);
                break;
            case "create_write_request":
            case "create_trash_request":
            case "create_favorite_request":
            case "create_delete_request": {
                ClipData clip = extras.getParcelable("clip_data", ClipData.class);
                List<Uri> uris = new ArrayList<>();
                for (int i = 0; clip != null && i < clip.getItemCount(); i++) {
                    Uri each = clip.getItemAt(i).getUri();
                    if (id(each) == 0) throw new IllegalArgumentException("All requested items must be referenced by specific ID: " + each);
                    uris.add(each);
                }
                answer.putParcelable("result", ask(method, uris, extras.getParcelable("content_values", ContentValues.class)));
                break;
            }
            case "get_media_uri":
            case "get_document_uri":
            case "get_redacted_media_uri":
                answer.putParcelable("uri", extras.getParcelable("uri", Uri.class));
                break;
            case "get_redacted_media_uri_list":
                answer.putParcelableArrayList("uri_list", extras.getParcelableArrayList("uri_list", Uri.class));
                break;
            default:
                break;
        }
        return answer;
    }

    // Asking the user

    private static int asked;

    /** What an app starts to have the user allow a change to photos of other apps. Android asks the same. */
    private static PendingIntent ask(String method, List<Uri> uris, ContentValues values) {
        String key;
        synchronized (Photos.class) {
            key = "photos-" + ++asked;
        }
        Chooser.sheets.put(key, sheet -> it.show(sheet, method, uris, values));
        Intent intent = new Intent(key).setComponent(new ComponentName(self(), Activity.class.getName())).putExtra(Chooser.KEY, key);
        return PendingIntent.getActivity(Hidden.app(), 0, intent, PendingIntent.FLAG_IMMUTABLE);
    }

    private void show(Activity sheet, String method, List<Uri> uris, ContentValues values) {
        List<Long> ids = new ArrayList<>();
        boolean video = false, image = false, file = false;
        for (Uri each : uris) {
            ids.add(id(each));
            long kind = number("SELECT media_type FROM files WHERE _id=" + id(each));
            if (kind == VIDEO) video = true;
            else if (kind == IMAGE) image = true;
            else file = true;
        }
        int n = ids.size();
        String what = file ? n == 1 ? "this file" : n + " files" : video && image ? n + " items" : n == 1 ? video ? "this video" : "this photo" : n + (video ? " videos" : " photos");
        String to = method.equals("create_delete_request") ? "delete " + what
                : method.equals("create_trash_request") ? (values != null && flag(values, "is_trashed") ? "move " + what + " to trash" : "move " + what + " out of trash")
                : method.equals("create_favorite_request") ? (values != null && flag(values, "is_favorite") ? "add " + what + " to favorites" : "remove " + what + " from favorites") : "modify " + what;
        CharSequence app = Hidden.info().loadLabel(Hidden.app().getPackageManager());
        sheet.setResult(Activity.RESULT_CANCELED);
        new AlertDialog.Builder(sheet, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("Allow " + app + " to " + to + "?")
                .setPositiveButton("Allow", (d, w) -> {
                    if (method.equals("create_write_request")) {
                        for (long id : ids) db().execSQL("INSERT OR REPLACE INTO grants VALUES (?, ?, ?, ?)", new Object[] {self(), id, READ | WRITE, System.currentTimeMillis()});
                    } else if (method.equals("create_delete_request")) {
                        delete(ids);
                    } else if (values != null) {
                        change(ids, values);
                    }
                    sheet.setResult(Activity.RESULT_OK);
                })
                .setNegativeButton("Deny", null).setOnDismissListener(d -> sheet.finish()).show();
    }

    // Choosing a photo

    /**
     * Android's photo picker is missing here. For photos and videos the gallery does the
     * same when it is asked for content.
     */
    static Intent picker(Intent intent) {
        if (!on() || intent.getComponent() != null) return intent;
        if (Intent.ACTION_OPEN_DOCUMENT.equals(intent.getAction())) {
            if (Documents.on()) return intent;  // see Picker
            String[] types = intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES);
            boolean photos = false;     // nobody has other files then
            for (String each : types != null ? types : new String[] {intent.getType()}) photos |= "*/*".equals(each) || kind(each) > 0;
            return photos ? new Intent(intent).setAction(Intent.ACTION_GET_CONTENT).setPackage(null) : intent;
        }
        if (!MediaStore.ACTION_PICK_IMAGES.equals(intent.getAction())) return intent;
        Intent own = new Intent(intent).setAction(Intent.ACTION_GET_CONTENT).setPackage(null).addCategory(Intent.CATEGORY_OPENABLE);
        if (kind(intent.getType()) == 0) own.setType("image/*").putExtra(Intent.EXTRA_MIME_TYPES, new String[] {"image/*", "video/*"});
        if (intent.getIntExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, 1) > 1) own.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        return own;
    }
}
