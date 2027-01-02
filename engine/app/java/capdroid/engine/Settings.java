package capdroid.engine;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Map;
import java.util.Properties;

/** Android's settings (system, secure and global) of this phone, kept in one file. */
class Settings extends ContentProvider {
    private final File file;
    private final Properties kept = new Properties();

    Settings(File file, Map<String, String> first) {
        this.file = file;
        first.forEach(kept::setProperty);
        try (FileInputStream in = new FileInputStream(file)) {
            kept.load(in);
        } catch (IOException e) {
            // The phone is new
        }
    }

    @Override
    public synchronized Bundle call(String method, String name, Bundle more) {
        Bundle answer = new Bundle();
        int cut = method.indexOf('_');
        String key = method.substring(cut + 1) + "/" + name;
        switch (method.substring(0, cut)) {
            case "GET" -> answer.putString("value", key.equals("system/font_scale") ? Float.toString(DeviceConfiguration.fontScale()) : kept.getProperty(key));
            case "PUT" -> set(key, more == null ? null : more.getString("value"));
            case "DELETE" -> set(key, null);
            case "LIST" -> {
                String start = method.substring(cut + 1) + "/";
                String wanted = more == null ? null : more.getString(android.provider.Settings.CALL_METHOD_PREFIX_KEY);
                java.util.HashMap<String, String> all = new java.util.HashMap<>();
                for (String k : kept.stringPropertyNames()) {
                    if (k.startsWith(start + (wanted == null ? "" : wanted))) {
                        all.put(k.substring(start.length()), kept.getProperty(k));
                    }
                }
                answer.putSerializable("value", all);
            }
            default -> throw new IllegalArgumentException(method);
        }
        return answer;
    }

    private void set(String key, String value) {
        if (value == null) {
            kept.remove(key);
        } else {
            kept.setProperty(key, value);
        }
        try (FileOutputStream out = new FileOutputStream(file)) {
            kept.store(out, null);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public synchronized Cursor query(Uri uri, String[] columns, String where, String[] is, String order) {
        MatrixCursor found = new MatrixCursor(new String[] {"_id", "name", "value"});
        String table = uri.getPathSegments().get(0);
        String only = uri.getPathSegments().size() > 1 ? uri.getPathSegments().get(1) : where != null && is != null && is.length == 1 ? is[0] : null;
        for (String key : kept.stringPropertyNames()) {
            if (key.startsWith(table + "/") && (only == null || key.equals(table + "/" + only))) {
                found.addRow(new Object[] {found.getCount(), key.substring(table.length() + 1), kept.getProperty(key)});
            }
        }
        return found;
    }

    @Override
    public String getType(Uri uri) {
        return "vnd.android.cursor.dir/" + uri.getPathSegments().get(0);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        String key = uri.getPathSegments().get(0) + "/" + values.getAsString("name");
        synchronized (this) {
            set(key, values.getAsString("value"));
        }
        return Uri.withAppendedPath(uri, values.getAsString("name"));
    }

    @Override
    public int delete(Uri uri, String where, String[] is) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String where, String[] is) {
        return 0;
    }
}
