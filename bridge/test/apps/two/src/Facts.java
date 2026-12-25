package dev.apkbox.apps.two;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;

/** Many rows: more than a cursor sends at once. */
public class Facts extends ContentProvider {
    @Override public boolean onCreate() { return true; }
    @Override public Cursor query(Uri uri, String[] columns, String where, String[] args, String order) {
        MatrixCursor all = new MatrixCursor(new String[] {"n", "text"});
        for (int i = 0; i < 5000; i++) all.addRow(new Object[] {i, "row " + i + " ".repeat(500)});
        return all;
    }
    @Override public String getType(Uri uri) { return "vnd.apkbox/fact"; }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String where, String[] args) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String where, String[] args) { return 0; }
}
