package dev.apkbox.files;

import android.app.*;
import android.content.*;
import android.database.*;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.provider.*;
import android.provider.DocumentsContract.Document;
import android.util.Log;
import android.util.Size;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** Asks for files, and checks what it gets. phone.py taps for the user. Also runs as "three", which the user gives nothing. */
public class One extends Activity {
    interface Test { Object run() throws Exception; }
    static final String STORAGE = "com.android.externalstorage.documents", ALL = "*/*";
    final BlockingQueue<Object[]> results = new LinkedBlockingQueue<>();
    ContentResolver to;

    static void say(String what) { Log.i("FILESTEST", what); }
    void check(String what, Object wanted, Test test) {
        Object got;
        try { got = test.run(); } catch (Throwable e) { got = e.getClass().getSimpleName() + " " + e.getMessage(); }
        boolean ok = wanted instanceof Class ? ("" + got).startsWith(((Class<?>) wanted).getSimpleName()) : Objects.equals("" + wanted, "" + got);
        say((ok ? "ok    " : "FAIL  ") + what + (ok ? "" : ": " + got + ", not " + wanted));
    }

    Uri doc(String id) { return DocumentsContract.buildDocumentUri(STORAGE, "primary:" + id); }
    String id(Uri uri) { return DocumentsContract.getDocumentId(uri); }
    String read(Uri uri) throws IOException { try (InputStream in = to.openInputStream(uri)) { return new String(in.readAllBytes()).trim(); } }
    void write(Uri uri, String what) throws IOException { try (OutputStream out = to.openOutputStream(uri, "wt")) { out.write(what.getBytes()); } }
    String one(Uri uri, String... columns) {
        try (Cursor c = to.query(uri, columns, null, null, null)) {
            if (c == null || !c.moveToFirst()) return "nothing";
            List<String> all = new ArrayList<>();
            for (String each : columns) all.add(c.getString(c.getColumnIndexOrThrow(each)));
            return String.join(" ", all);
        }
    }
    String names(Uri children) {
        try (Cursor c = to.query(children, new String[] {Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            List<String> all = new ArrayList<>();
            while (c.moveToNext()) all.add(c.getString(0));
            Collections.sort(all);
            return all.toString();
        }
    }

    /** Asks, has the user do these things, and waits. */
    Intent ask(Intent intent, String... steps) throws Exception {
        results.clear();
        runOnUiThread(() -> { try { startActivityForResult(intent, 7); } catch (ActivityNotFoundException e) { results.add(new Object[] {-9, null}); } });
        for (String each : steps) say("phone " + each);
        Object[] result = results.poll(25, TimeUnit.SECONDS);
        if (result == null) throw new TimeoutException("no result");
        return (int) result[0] == RESULT_OK ? (Intent) result[1] : null;
    }
    @Override protected void onActivityResult(int code, int result, Intent data) { results.add(new Object[] {result, data}); }

    Intent open(String type) { return new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type); }
    Intent create(String title) { return new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/pdf").putExtra(Intent.EXTRA_TITLE, title); }
    Intent tree(String start) { return new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra(DocumentsContract.EXTRA_INITIAL_URI, doc(start)); }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        to = getContentResolver();
        setContentView(new android.widget.TextView(this));
        new Thread(() -> {
            try {
                if (getPackageName().endsWith("three")) three(); else if (getIntent().hasExtra("again")) again(); else first();
            } catch (Throwable e) { say("FAIL  " + Log.getStackTraceString(e).replace("\n", " | ")); }
            say("done");
        }).start();
    }

    void first() throws Exception {
        File card = Environment.getExternalStorageDirectory(), direct = new File(card, "Download/direct.txt");
        try (FileOutputStream out = new FileOutputStream(direct)) { out.write("by its path".getBytes()); }
        check("a file in Download is on the app's storage", true, () -> direct.getCanonicalPath().equals(card.getCanonicalPath() + "/Download/direct.txt"));
        say("phone has Download/direct.txt by its path");
        for (String each : new String[] {"root", "document/primary%3ADownload%2Fnotes.txt", "document/primary%3ADownload/children", "tree/primary%3ADocuments/document/primary%3ADocuments"})
            check("nothing without asking: " + each.replaceAll("/primary.*?(?=/|$)", "/…"), SecurityException.class, () -> to.query(Uri.parse("content://" + STORAGE + "/" + each), null, null, null, null));
        check("nor opening one", SecurityException.class, () -> read(doc("Download/notes.txt")));
        check("nor creating one", SecurityException.class, () -> DocumentsContract.createDocument(to, doc("Documents"), "text/plain", "x"));
        check("nor its type", null, () -> to.getType(doc("Download/notes.txt")));
        for (Intent each : new Intent[] {open(ALL), create("x"), tree("Documents"), new Intent(Intent.ACTION_GET_CONTENT).setType(ALL)})
            check("somebody opens " + each.getAction().substring(22), "com.android.documentsui", () -> each.resolveActivity(getPackageManager()).getPackageName());
        check("a document without a type opens nothing", null, () -> open(null).resolveActivity(getPackageManager()));

        // Opening one
        Uri notes = ask(open("text/plain"), "tap photo.png", "tap notes.txt").getData();
        check("the one that was tapped, not one of another type", "primary:Download/notes.txt", () -> id(notes));
        check("it is a document", true, () -> DocumentsContract.isDocumentUri(this, notes));
        check("what it says about itself", "notes.txt text/plain 5", () -> one(notes, "_display_name", "mime_type", "_size"));
        check("its type", "text/plain", () -> to.getType(notes));
        check("reading it", "hello", () -> read(notes));
        check("writing to it", "changed", () -> { write(notes, "changed"); return read(notes); });
        say("phone has Download/notes.txt changed");
        check("its neighbour is closed", SecurityException.class, () -> read(doc("Download/other.txt")));
        check("and its folder", SecurityException.class, () -> names(DocumentsContract.buildChildDocumentsUri(STORAGE, "primary:Download")));
        check("keeping what was not given", SecurityException.class, () -> { to.takePersistableUriPermission(doc("Download/other.txt"), 1); return ""; });
        to.takePersistableUriPermission(notes, 3);
        check("it is kept", "[" + notes + " true true]", this::kept);
        ask(new Intent(Intent.ACTION_VIEW).setDataAndType(notes, "text/plain").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        say("phone saw changed, may not write");
        ask(new Intent(Intent.ACTION_VIEW).setDataAndType(notes, "text/plain").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION));
        say("phone saw changed, may write");
        check("no app gets what this one does not have", SecurityException.class, () -> { grantUriPermission("dev.apkbox.files.two", doc("Download/other.txt"), 1); return ""; });
        check("going back", null, () -> ask(open(ALL), "sees notes.txt", "key BACK"));
        check("a folder, back, and another", "primary:Download/deep/in.txt", () -> id(ask(open(ALL), "tap Documents", "sees Work", "tap Downloads", "tap deep", "sees in.txt", "key BACK", "sees notes.txt", "tap deep", "tap in.txt").getData()));

        // Pictures
        Uri photo = ask(open("image/*"), "shot open", "tap photo.png").getData();
        check("a thumbnail", "64x48", () -> { Bitmap b = to.loadThumbnail(photo, new Size(64, 48), null); return b.getWidth() + "x" + b.getHeight(); });

        // Several, as other apps ask for content
        ClipData clip = ask(new Intent(Intent.ACTION_GET_CONTENT).setType(ALL).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), "tap notes.txt", "tap photo.png", "tap other.txt", "tap photo.png", "shot many", "size 2400 1700", "sees Open (2)", "shot wide", "size 1080 2400", "tap Open (2)").getClipData();
        check("two at once", "2 changed other", () -> clip.getItemCount() + " " + read(clip.getItemAt(0).getUri()) + " " + read(clip.getItemAt(1).getUri()));
        check("content is only for reading", SecurityException.class, () -> { write(clip.getItemAt(1).getUri(), "x"); return ""; });
        check("and cannot be kept", SecurityException.class, () -> { to.takePersistableUriPermission(clip.getItemAt(1).getUri(), 1); return ""; });
        check("asked through a chooser", "primary:Download/notes.txt", () -> id(ask(Intent.createChooser(new Intent(Intent.ACTION_GET_CONTENT).setType(ALL), null), "tap notes.txt").getData()));

        // Saving
        Uri report = ask(create("report.pdf").putExtra(DocumentsContract.EXTRA_INITIAL_URI, doc("Documents")), "sees Work", "shot save", "tap Save").getData();
        check("where it is saved", "primary:Documents/report.pdf application/pdf", () -> id(report) + " " + to.getType(report));
        write(report, "a report");
        say("phone has Documents/report.pdf a report");
        check("the same name again", "primary:Documents/report (1).pdf", () -> id(ask(create("report.pdf").putExtra(DocumentsContract.EXTRA_INITIAL_URI, report), "sees Work", "tap Save").getData()));
        check("over the first one", "primary:Documents/report.pdf", () -> id(ask(create("x").putExtra(DocumentsContract.EXTRA_INITIAL_URI, report), "tap report.pdf", "tap Save", "tap OK").getData()));
        check("a new folder, and an ending", "primary:Documents/New/letter.pdf", () -> id(ask(create("letter").putExtra(DocumentsContract.EXTRA_INITIAL_URI, report), "tap New folder", "type New", "tap Create", "sees No items", "tap Save").getData()));
        Uri renamed = DocumentsContract.renameDocument(to, report, "final.pdf");
        check("renaming it", "primary:Documents/final.pdf a report", () -> id(renamed) + " " + read(renamed));
        check("its old address", SecurityException.class, () -> read(report));
        check("deleting it", "true FileNotFoundException", () -> { boolean gone = DocumentsContract.deleteDocument(to, renamed); try { return gone + " " + read(renamed); } catch (FileNotFoundException | SecurityException e) { return gone + " FileNotFoundException"; } });
        say("phone lacks Documents/final.pdf");

        // A folder
        check("all downloads cannot be had", null, () -> ask(tree("Download"), "sees Can’t use this folder", "shot blocked", "tap Can’t use this folder", "key BACK"));
        Uri work = ask(tree("Documents/Work"), "sees a.txt", "shot tree", "tap Use this folder", "tap Allow").getData();
        check("the folder", "primary:Documents/Work true", () -> DocumentsContract.getTreeDocumentId(work) + " " + DocumentsContract.isTreeUri(work));
        to.takePersistableUriPermission(work, 3);
        Uri root = in(work, "Documents/Work"), children = DocumentsContract.buildChildDocumentsUriUsingTree(work, "primary:Documents/Work");
        check("what is in it, without the link", "[a.txt, sub]", () -> names(children));
        for (String each : new String[] {"Documents/Work/link/passwd", "Documents/Work/../../../../secret.txt", "Documents/Work/../Private.txt", "Documents/Private.txt", "Documents/Worker/x.txt", ".apkbox/grants.db", "Documents/Work/file"})
            check("no way out: " + each, true, () -> { try { return "read " + read(in(work, each)); } catch (SecurityException | FileNotFoundException | IllegalArgumentException e) { return true; } });
        CountDownLatch news = new CountDownLatch(1);
        Cursor shown = to.query(children, null, null, null, null);
        shown.registerContentObserver(new ContentObserver(new Handler(getMainLooper())) { @Override public void onChange(boolean self) { news.countDown(); } });
        say("phone drop Documents/Work/dropped.txt");
        check("a file from the Finder is noticed", "true [a.txt, dropped.txt, sub]", () -> news.await(8, TimeUnit.SECONDS) + " " + names(children));
        Uri made = DocumentsContract.createDocument(to, root, "text/plain", "../up.txt"), folder = DocumentsContract.createDocument(to, root, Document.MIME_TYPE_DIR, "made");
        check("a name that leads up", "primary:Documents/Work/.._up.txt", () -> id(made));
        write(made, "in the tree");
        Uri copy = DocumentsContract.copyDocument(to, made, folder);
        check("a copy", "primary:Documents/Work/made/.._up.txt in the tree", () -> id(copy) + " " + read(copy));
        check("moving where one is already", IllegalStateException.class, () -> DocumentsContract.moveDocument(to, made, root, folder));
        Uri moved = DocumentsContract.moveDocument(to, in(work, "Documents/Work/a.txt"), root, folder);
        check("moving", "primary:Documents/Work/made/a.txt A [.._up.txt, dropped.txt, made, sub]", () -> id(moved) + " " + read(moved) + " " + names(children));
        check("a folder into itself", IllegalStateException.class, () -> DocumentsContract.moveDocument(to, folder, root, folder));
        check("the way to it", "[primary:Documents/Work, primary:Documents/Work/made, primary:Documents/Work/made/a.txt]", () -> DocumentsContract.findDocumentPath(to, moved).getPath());
        check("deleting a folder leaves what a link leads to", "true [.._up.txt, dropped.txt, sub]", () -> DocumentsContract.deleteDocument(to, in(work, "Documents/Work/made")) + " " + names(children));
        say("phone has ../secret.txt secret");

        // Another app's files
        Uri poem = ask(open(ALL), "tap Cloud", "tap shelf", "shot cloud", "tap poem.txt").getData();
        check("a file of another app", "dev.apkbox.files.cloud a poem.txt poem.txt", () -> poem.getAuthority() + " " + read(poem) + " " + one(poem, "_display_name"));
        check("its neighbour is closed, too", SecurityException.class, () -> read(DocumentsContract.buildDocumentUri(poem.getAuthority(), "top/shelf/other.txt")));
        to.takePersistableUriPermission(poem, 1);
        Uri there = ask(create("new.pdf"), "tap Cloud", "tap shelf", "sees poem.txt", "tap Save").getData();
        check("saving there", "top/shelf/new.pdf saved", () -> { write(there, "saved"); return id(there) + " " + read(there); });

        // Downloads
        ContentValues row = new ContentValues();
        row.put("_display_name", "export.csv");
        row.put("mime_type", "text/csv");
        Uri export = to.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, row);
        write(export, "1,2");
        check("MediaStore.Downloads", "export.csv Download/ text/csv 1 1,2", () -> one(export, "_display_name", "relative_path", "mime_type", "is_download") + " " + read(export));
        say("phone has Download/export.csv 1,2");
        check("Images take no other files", IllegalArgumentException.class, () -> to.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, row));
        DownloadManager manager = getSystemService(DownloadManager.class);
        long number = manager.enqueue(new DownloadManager.Request(Uri.parse(getIntent().getStringExtra("web") + "/page.txt")).setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "page.txt"));
        check("the download manager", "8", () -> { for (int i = 0; ; i++) try (Cursor c = manager.query(new DownloadManager.Query().setFilterById(number))) { c.moveToFirst(); String s = "" + c.getInt(c.getColumnIndexOrThrow("status")); if (i > 80 || s.equals("8") || s.equals("16")) return s; Thread.sleep(100); } });
        check("opening the download", "from the web", () -> { try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(manager.openDownloadedFile(number))) { return new String(in.readAllBytes()); } });
        say("phone has Download/page.txt from the web");
    }

    Uri in(Uri tree, String id) { return DocumentsContract.buildDocumentUriUsingTree(tree, "primary:" + id); }
    Object kept() {
        List<String> all = new ArrayList<>();
        for (UriPermission each : to.getPersistedUriPermissions()) all.add(each.getUri() + " " + each.isReadPermission() + " " + each.isWritePermission());
        Collections.sort(all);
        return all;
    }

    /** After the phone was closed and opened again. */
    void again() throws Exception {
        Uri notes = doc("Download/notes.txt"), work = DocumentsContract.buildTreeDocumentUri(STORAGE, "primary:Documents/Work"), poem = DocumentsContract.buildDocumentUri("dev.apkbox.files.cloud", "top/shelf/poem.txt");
        check("what was kept", "[" + notes + " true true, " + work + " true true, " + poem + " true false]", this::kept);
        check("a kept file", "again", () -> { write(notes, "again"); return read(notes); });
        check("a kept folder", "[.._up.txt, dropped.txt, sub]", () -> names(DocumentsContract.buildChildDocumentsUriUsingTree(work, "primary:Documents/Work")));
        check("another app's kept file", "a poem.txt", () -> read(poem));
        check("it was kept only for reading", SecurityException.class, () -> { write(poem, "x"); return ""; });
        for (String each : new String[] {"Download/photo.png", "Documents/New/letter.pdf"}) check("not kept: " + each, SecurityException.class, () -> read(doc(each)));
        to.releasePersistableUriPermission(notes, 3);
        check("given back", SecurityException.class, () -> read(notes));
        check("the rest stays", 2, () -> to.getPersistedUriPermissions().size());
    }

    /** An app that had a file in Download before they were shared, and that the user gives nothing. */
    void three() throws Exception {
        File own = new File(Environment.getExternalStorageDirectory(), "Download/mine.txt");
        check("its own Download stays", "mine", () -> new String(java.nio.file.Files.readAllBytes(own.toPath())).trim());
        check("its Documents are shared", true, () -> new File(Environment.getExternalStorageDirectory(), "Documents/Work").isDirectory());
        check("it does not see others' downloads", "nothing", () -> one(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "_display_name"));
        check("a document that another app was given", SecurityException.class, () -> read(doc("Download/notes.txt")));
        check("nor another app's files: it does not even see it", FileNotFoundException.class, () -> read(DocumentsContract.buildDocumentUri("dev.apkbox.files.cloud", "top/shelf/poem.txt")));
        check("nothing is kept", "[]", this::kept);
    }
}
