package dev.apkbox.files.two;

import android.database.*;
import android.net.Uri;
import android.os.*;
import android.provider.*;
import android.provider.DocumentsContract.*;
import java.io.*;
import java.nio.file.Files;

/** What an app with files of its own offers: a folder, whose content comes only after a moment. */
public class Cloud extends DocumentsProvider {
    static final String[] ROOT = {"root_id", "document_id", "title", "flags", "mime_types"}, DOC = {"document_id", "_display_name", "mime_type", "flags", "_size", "last_modified"};
    static boolean fetched;
    File home() { return getContext().getFilesDir(); }
    @Override public boolean onCreate() { return true; }
    @Override public Cursor queryRoots(String[] c) {
        MatrixCursor all = new MatrixCursor(ROOT);
        all.addRow(new Object[] {"r", "top", "Cloud", Root.FLAG_SUPPORTS_CREATE | Root.FLAG_SUPPORTS_IS_CHILD, null});
        all.addRow(new Object[] {"m", "top", "Only music", 0, "audio/*"});
        return all;
    }
    void add(MatrixCursor to, String id) {
        boolean dir = id.equals("top") || id.equals("top/shelf");
        File file = new File(home(), id.replace('/', '_'));
        to.addRow(new Object[] {id, id.substring(id.lastIndexOf('/') + 1), dir ? Document.MIME_TYPE_DIR : "text/plain", dir ? Document.FLAG_DIR_SUPPORTS_CREATE : Document.FLAG_SUPPORTS_WRITE, dir ? null : file.length(), null});
    }
    @Override public Cursor queryDocument(String id, String[] c) { MatrixCursor one = new MatrixCursor(DOC); add(one, id); return one; }
    @Override public Cursor queryChildDocuments(String id, String[] c, String order) throws FileNotFoundException {
        MatrixCursor all = new MatrixCursor(DOC);
        if (id.equals("top")) { add(all, "top/shelf"); return all; }
        Bundle more = new Bundle();
        more.putBoolean(DocumentsContract.EXTRA_LOADING, !fetched);
        all.setExtras(more);
        if (fetched) {
            for (String each : new String[] {"poem.txt", "other.txt"}) {
                File file = new File(home(), "top_shelf_" + each);
                try { if (!file.exists()) Files.write(file.toPath(), ("a " + each).getBytes()); } catch (IOException e) { throw new FileNotFoundException("" + e); }
                add(all, "top/shelf/" + each);
            }
        }
        fetched = true;
        return all;
    }
    @Override public boolean isChildDocument(String parent, String id) { return id.startsWith(parent + "/"); }
    @Override public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal stop) throws FileNotFoundException {
        return ParcelFileDescriptor.open(new File(home(), id.replace('/', '_')), ParcelFileDescriptor.parseMode(mode));
    }
    @Override public String createDocument(String parent, String type, String name) throws FileNotFoundException {
        try { new File(home(), (parent + "/" + name).replace('/', '_')).createNewFile(); } catch (IOException e) { throw new FileNotFoundException("" + e); }
        return parent + "/" + name;
    }
}
