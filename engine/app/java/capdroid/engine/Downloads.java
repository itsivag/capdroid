package capdroid.engine;

import android.app.DownloadManager;
import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.Downloads.Impl;
import android.util.Log;
import android.webkit.URLUtil;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What Android's DownloadManager talks to. On a phone another app downloads; here a thread of this process does, so a download
 * that the app's end cuts off starts over when the app runs next.
 */
class Downloads extends ContentProvider {
    private static final String TABLE = "downloads", HEADERS = Impl.RequestHeaders.HEADERS_DB_TABLE;
    private static final int REDIRECTS = 20;
    private final File file;
    private final String app;
    private SQLiteDatabase db;
    private final Map<Long, Thread> running = new HashMap<>();

    Downloads(File file, String app) {
        this.file = file;
        this.app = app;
    }

    /** Opened when first needed: SQLite wants the app's process set up. */
    private synchronized SQLiteDatabase db() {
        if (db == null) {
            file.getParentFile().mkdirs();
            db = SQLiteDatabase.openOrCreateDatabase(file, null);
            db.execSQL("CREATE TABLE IF NOT EXISTS downloads (_id INTEGER PRIMARY KEY AUTOINCREMENT, uri TEXT, entity TEXT, no_integrity INTEGER, hint TEXT, "
                    + "_data TEXT, mimetype TEXT, destination INTEGER, visibility INTEGER, control INTEGER, status INTEGER, numfailed INTEGER, lastmod INTEGER, "
                    + "notificationpackage TEXT, notificationclass TEXT, notificationextras TEXT, cookiedata TEXT, useragent TEXT, referer TEXT, "
                    + "total_bytes INTEGER, current_bytes INTEGER, otheruid INTEGER, title TEXT DEFAULT '', description TEXT DEFAULT '', is_public_api INTEGER, "
                    + "allowed_network_types INTEGER, allow_roaming INTEGER, allow_metered INTEGER, is_visible_in_downloads_ui INTEGER, "
                    + "bypass_recommended_size_limit INTEGER, deleted INTEGER DEFAULT 0, mediaprovider_uri TEXT, mediastore_uri TEXT, scanned INTEGER, errorMsg TEXT, "
                    + "flags INTEGER, allow_write INTEGER)");
            db.execSQL("CREATE TABLE IF NOT EXISTS " + HEADERS + " (_id INTEGER PRIMARY KEY, download_id INTEGER, header TEXT, value TEXT)");
            // The names under which DownloadManager asks. Its cursor works out local_uri and reason itself
            db.execSQL("CREATE VIEW IF NOT EXISTS shown AS SELECT *, _data AS local_filename, mimetype AS media_type, total_bytes AS total_size, "
                    + "lastmod AS last_modified_timestamp, current_bytes AS bytes_so_far, 'placeholder' AS local_uri, 'placeholder' AS reason FROM downloads");
        }
        return db;
    }

    /** Starts over what was on its way when the app ended. */
    void resume() {
        if (!file.exists()) {
            return;
        }
        try (Cursor c = db().query(TABLE, new String[] {"_id"}, "status IN (?, ?)", new String[] {"" + Impl.STATUS_PENDING, "" + Impl.STATUS_RUNNING}, null, null, null)) {
            while (c.moveToNext()) {
                start(c.getLong(0));
            }
        }
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if (!method.equals(android.provider.Downloads.CALL_CREATE_EXTERNAL_PUBLIC_DIR)) {
            throw new UnsupportedOperationException(method);
        }
        File folder = Environment.getExternalStoragePublicDirectory(extras.getString(android.provider.Downloads.DIR_TYPE));
        // May be a link to a folder that all apps share
        if (!folder.isDirectory() && !folder.mkdirs()) {
            throw new IllegalStateException("Unable to create directory: " + folder);
        }
        return null;
    }

    @Override
    public synchronized Uri insert(Uri uri, ContentValues wanted) {
        ContentValues values = new ContentValues(wanted);
        List<String> headers = new ArrayList<>();
        for (int i = 0; values.containsKey(Impl.RequestHeaders.INSERT_KEY_PREFIX + i); i++) {
            headers.add(values.getAsString(Impl.RequestHeaders.INSERT_KEY_PREFIX + i));
            values.remove(Impl.RequestHeaders.INSERT_KEY_PREFIX + i);
        }
        int destination = values.getAsInteger(Impl.COLUMN_DESTINATION);
        if (destination == Impl.DESTINATION_FILE_URI) {
            target(values.getAsString(Impl.COLUMN_FILE_NAME_HINT));     // throws for a place where the app may not write
        }
        boolean fetch = destination != Impl.DESTINATION_NON_DOWNLOADMANAGER_DOWNLOAD;
        if (fetch) {
            values.put(Impl.COLUMN_STATUS, Impl.STATUS_PENDING);
            values.put(Impl.COLUMN_TOTAL_BYTES, -1);
        }
        values.put(Impl.COLUMN_CURRENT_BYTES, fetch ? 0 : values.getAsLong(Impl.COLUMN_TOTAL_BYTES));
        values.put(Impl.COLUMN_LAST_MODIFICATION, System.currentTimeMillis());
        long id = db().insertOrThrow(TABLE, null, values);
        for (String header : headers) {
            int colon = header.indexOf(':');
            ContentValues row = new ContentValues();
            row.put(Impl.RequestHeaders.COLUMN_DOWNLOAD_ID, id);
            row.put(Impl.RequestHeaders.COLUMN_HEADER, header.substring(0, colon).trim());
            row.put(Impl.RequestHeaders.COLUMN_VALUE, header.substring(colon + 1).trim());
            db().insertOrThrow(HEADERS, null, row);
        }
        changed(id);
        if (fetch) {
            start(id);
        }
        return ContentUris.withAppendedId(uri, id);
    }

    @Override
    public synchronized Cursor query(Uri uri, String[] columns, String where, String[] is, String order) {
        List<String> path = uri.getPathSegments();
        Cursor found;
        if (path.size() == 3 && path.get(2).equals(Impl.RequestHeaders.URI_SEGMENT)) {
            found = db().query(HEADERS, columns, and("download_id = " + Long.parseLong(path.get(1)), where), is, null, null, order);
        } else {
            found = db().query("shown", columns, only(uri, where), is, null, null, order);
        }
        found.setNotificationUri(resolver(), uri);
        return found;
    }

    @Override
    public synchronized int update(Uri uri, ContentValues values, String where, String[] is) {
        List<Long> ids = ids(uri, where, is);
        for (long id : ids) {
            db().update(TABLE, values, "_id = " + id, null);
            Integer control = values.getAsInteger(Impl.COLUMN_CONTROL), status = values.getAsInteger(Impl.COLUMN_STATUS);
            if (control != null && control == Impl.CONTROL_PAUSED) {
                stop(id);
                set(id, Impl.STATUS_PAUSED_BY_APP);
            } else if (status != null && status == Impl.STATUS_PENDING) {
                start(id);
            }
            changed(id);
        }
        return ids.size();
    }

    @Override
    public synchronized int delete(Uri uri, String where, String[] is) {
        List<Long> ids = ids(uri, where, is);
        for (long id : ids) {
            stop(id);
            String data = text(id, Impl._DATA);
            if (data != null) {
                new File(data).delete();
            }
            db().delete(TABLE, "_id = " + id, null);
            db().delete(HEADERS, "download_id = " + id, null);
            changed(id);
        }
        return ids.size();
    }

    @Override
    public synchronized String getType(Uri uri) {
        if (uri.getPathSegments().size() < 2) {
            return "vnd.android.cursor.dir/download";
        }
        String type = text(ContentUris.parseId(uri), Impl.COLUMN_MIME_TYPE);
        return type != null ? type : "vnd.android.cursor.item/download";
    }

    @Override
    public synchronized ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        String data = text(ContentUris.parseId(uri), Impl._DATA);
        if (data == null) {
            throw new FileNotFoundException("no file for " + uri);
        }
        return ParcelFileDescriptor.open(new File(data), ParcelFileDescriptor.parseMode(mode));
    }

    // ---- rows --------------------------------------------------------------------------------------------------------------------

    private static String and(String first, String then) {
        return then == null || then.isEmpty() ? first : first + " AND (" + then + ")";
    }

    /** The selection, narrowed to the download that the address names. */
    private static String only(Uri uri, String where) {
        return uri.getPathSegments().size() < 2 ? where : and("_id = " + ContentUris.parseId(uri), where);
    }

    private List<Long> ids(Uri uri, String where, String[] is) {
        List<Long> ids = new ArrayList<>();
        try (Cursor c = db().query(TABLE, new String[] {"_id"}, only(uri, where), is, null, null, null)) {
            while (c.moveToNext()) {
                ids.add(c.getLong(0));
            }
        }
        return ids;
    }

    private synchronized String text(long id, String column) {
        try (Cursor c = db().query(TABLE, new String[] {column}, "_id = " + id, null, null, null, null)) {
            return c.moveToFirst() ? c.getString(0) : null;
        }
    }

    private void set(long id, int status) {
        ContentValues values = new ContentValues();
        values.put(Impl.COLUMN_STATUS, status);
        values.put(Impl.COLUMN_LAST_MODIFICATION, System.currentTimeMillis());
        db().update(TABLE, values, "_id = " + id, null);
    }

    private static ContentResolver resolver() {
        return AppProcess.context().getContentResolver();
    }

    private static void changed(long id) {
        resolver().notifyChange(ContentUris.withAppendedId(Impl.CONTENT_URI, id), null);
        resolver().notifyChange(ContentUris.withAppendedId(Impl.ALL_DOWNLOADS_CONTENT_URI, id), null);
    }

    // ---- downloading -------------------------------------------------------------------------------------------------------------

    private synchronized void start(long id) {
        stop(id);
        Thread thread = new Thread(() -> download(id), "download " + id);
        running.put(id, thread);
        thread.start();
    }

    /** The thread notices at its next step that it is no longer the one. */
    private synchronized void stop(long id) {
        running.remove(id);
    }

    private synchronized boolean wanted(long id) {
        return running.get(id) == Thread.currentThread();
    }

    private static class Failed extends Exception {
        final int status;

        Failed(int status, String why) {
            super(why);
            this.status = status;
        }
    }

    private void download(long id) {
        HttpURLConnection connection = null;
        File to = null;
        int status = Impl.STATUS_SUCCESS;
        String why = null;
        try {
            connection = connect(id);
            long total = connection.getContentLengthLong(), done = 0, told = 0;
            synchronized (this) {
                if (!wanted(id)) {
                    return;
                }
                to = reserve(id, connection);
                ContentValues values = new ContentValues();
                values.put(Impl._DATA, to.getPath());
                values.put(Impl.COLUMN_STATUS, Impl.STATUS_RUNNING);
                values.put(Impl.COLUMN_TOTAL_BYTES, total);
                String type = text(id, Impl.COLUMN_MIME_TYPE), sent = connection.getContentType();
                if (type == null && sent != null) {
                    values.put(Impl.COLUMN_MIME_TYPE, Intent.normalizeMimeType(sent.split(";")[0]));
                }
                if (text(id, Impl.COLUMN_TITLE).isEmpty()) {
                    values.put(Impl.COLUMN_TITLE, to.getName());
                }
                db().update(TABLE, values, "_id = " + id, null);
                changed(id);
            }
            try (InputStream in = connection.getInputStream(); OutputStream out = new FileOutputStream(to)) {
                byte[] part = new byte[1 << 16];
                for (int n; wanted(id) && (n = in.read(part)) >= 0; ) {
                    try {
                        out.write(part, 0, n);
                    } catch (IOException e) {
                        throw new Failed(Impl.STATUS_FILE_ERROR, e.toString());
                    }
                    done += n;
                    if (System.currentTimeMillis() - told > 500) {
                        told = System.currentTimeMillis();
                        progress(id, done);
                    }
                }
            }
            if (total >= 0 && done < total && wanted(id)) {
                throw new Failed(Impl.STATUS_HTTP_DATA_ERROR, "ended after " + done + " of " + total + " bytes");
            }
            progress(id, done);
        } catch (Failed e) {
            status = e.status;
            why = e.getMessage();
        } catch (IOException e) {
            status = Impl.STATUS_HTTP_DATA_ERROR;
            why = e.toString();
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.e("DownloadManager", "download " + id, e);
            status = Impl.STATUS_UNKNOWN_ERROR;
            why = e.toString();
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
        finish(id, to, status, why);
    }

    private synchronized void progress(long id, long done) {
        if (wanted(id)) {
            ContentValues values = new ContentValues();
            values.put(Impl.COLUMN_CURRENT_BYTES, done);
            db().update(TABLE, values, "_id = " + id, null);
            changed(id);
        }
    }

    private synchronized void finish(long id, File to, int status, String why) {
        boolean still = wanted(id);
        // A thread that was stopped leaves the row alone; its file goes, unless a new start has it by now
        if (to != null && (still ? status != Impl.STATUS_SUCCESS : !to.getPath().equals(text(id, Impl._DATA)) || !running.containsKey(id))) {
            to.delete();
        }
        if (!still) {
            return;
        }
        running.remove(id);
        ContentValues values = new ContentValues();
        values.put(Impl.COLUMN_STATUS, status);
        values.put(Impl.COLUMN_ERROR_MSG, why);
        values.put(Impl.COLUMN_LAST_MODIFICATION, System.currentTimeMillis());
        if (status != Impl.STATUS_SUCCESS) {
            values.putNull(Impl._DATA);
            Log.w("DownloadManager", "download " + id + " failed with " + status + ": " + why);
        }
        db().update(TABLE, values, "_id = " + id, null);
        changed(id);
        if (app.equals(text(id, Impl.COLUMN_NOTIFICATION_PACKAGE))) {
            Intent done = new Intent(DownloadManager.ACTION_DOWNLOAD_COMPLETE).setPackage(app).putExtra(DownloadManager.EXTRA_DOWNLOAD_ID, id);
            BroadcastQueue.get().broadcast(done, null, null, 0, null, null, false, false, true);
        }
    }

    /** Asks for the file, following redirects, which may lead from http to https and back. */
    private HttpURLConnection connect(long id) throws IOException, Failed, ReflectiveOperationException {
        URL url = new URL(text(id, Impl.COLUMN_URI));
        for (int i = 0; i <= REDIRECTS; i++) {
            HttpURLConnection connection = open(url);
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(20_000);
            connection.setReadTimeout(20_000);
            connection.setRequestProperty("Accept-Encoding", "identity");       // so that the length is the file's
            connection.setRequestProperty("User-Agent", System.getProperty("http.agent", "AndroidDownloadManager"));
            synchronized (this) {
                try (Cursor c = db().query(HEADERS, new String[] {"header", "value"}, "download_id = " + id, null, null, null, "_id")) {
                    while (c.moveToNext()) {
                        connection.addRequestProperty(c.getString(0), c.getString(1));
                    }
                }
            }
            int code = connection.getResponseCode();
            if (code == HttpURLConnection.HTTP_OK) {
                return connection;
            }
            String next = connection.getHeaderField("Location");
            connection.disconnect();
            if (next != null && (code == 301 || code == 302 || code == 303 || code == 307 || code == 308)) {
                url = new URL(url, next);
                continue;
            }
            throw new Failed(code >= 400 && code < 600 ? code : code >= 300 && code < 400 ? Impl.STATUS_UNHANDLED_REDIRECT : Impl.STATUS_UNHANDLED_HTTP_CODE,
                    "HTTP " + code);
        }
        throw new Failed(Impl.STATUS_TOO_MANY_REDIRECTS, "too many redirects");
    }

    /**
     * A connection that does not ask the app's network security policy: on a phone the download manager is another app, which
     * may use plain http whatever this one says. These are the classes behind URL.openConnection.
     */
    private static HttpURLConnection open(URL url) throws ReflectiveOperationException {
        Class<?> client = Class.forName("com.android.okhttp.OkHttpClient");
        Object factory = Class.forName("com.android.okhttp.OkUrlFactory").getConstructor(client).newInstance(client.getConstructor().newInstance());
        return (HttpURLConnection) factory.getClass().getMethod("open", URL.class).invoke(factory, url);
    }

    /** The file that a `file:` address names, which must be on the phone's storage (where folders may be links elsewhere). */
    private static File target(String hint) {
        File to = new File(Uri.parse(hint).getPath()).toPath().normalize().toFile();
        String storage = Environment.getExternalStorageDirectory().getPath();
        if (!to.getPath().startsWith(storage + "/")) {
            throw new SecurityException("Unsupported path " + to);
        }
        return to;
    }

    /** Makes the empty file that the download goes into; one of the same name stays, and this one gets -1, -2, ... */
    private File reserve(long id, HttpURLConnection connection) throws Failed {
        File to;
        if (text(id, Impl.COLUMN_DESTINATION).equals("" + Impl.DESTINATION_FILE_URI)) {
            to = target(text(id, Impl.COLUMN_FILE_NAME_HINT));
        } else {
            to = new File(AppProcess.context().getCacheDir(), "downloads/" + URLUtil.guessFileName(connection.getURL().toString(),
                    connection.getHeaderField("Content-Disposition"), connection.getContentType()));
        }
        // The file of an earlier try
        String before = text(id, Impl._DATA);
        if (before != null) {
            new File(before).delete();
        }
        File folder = to.getParentFile();
        String name = to.getName();
        int dot = name.lastIndexOf('.') > 0 ? name.lastIndexOf('.') : name.length();
        try {
            folder.mkdirs();
            for (int i = 1; !to.createNewFile(); i++) {
                to = new File(folder, name.substring(0, dot) + "-" + i + name.substring(dot));
            }
        } catch (IOException e) {
            throw new Failed(Impl.STATUS_FILE_ERROR, to + ": " + e.getMessage());
        }
        return to;
    }
}
