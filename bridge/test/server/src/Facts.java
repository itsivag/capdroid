package dev.apkbox.ipcserver;
import android.content.*; import android.database.Cursor; import android.net.Uri; import android.os.Bundle;
public class Facts extends ContentProvider {
    @Override public boolean onCreate() { return true; }
    @Override public Bundle call(String method, String arg, Bundle extras) {
        Bundle b = new Bundle();
        b.putString("fact", method + ":" + arg + ":" + getCallingPackage());
        return b;
    }
    @Override public String getType(Uri u) { return "vnd.apkbox/fact"; }
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
