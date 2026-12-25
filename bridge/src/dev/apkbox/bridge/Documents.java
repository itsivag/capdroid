package dev.apkbox.bridge;

import android.Manifest.permission;
import android.content.pm.ApplicationInfo;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.Point;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.IInterface;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import android.webkit.MimeTypeMap;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The phone's storage as documents, with the name and the numbers that Android's own provider has: "primary:Download/x.pdf".
 * They are the files in the folder APKBOX_FILES, and the shared photos. As with Photos, every app has its own copy of this
 * provider, so nobody has to run for the others. It answers an app only for what the user chose for it: see Access.
 * Nothing leads out of the folders: ".." is no name, and symbolic links are left out.
 */
final class Documents extends DocumentsProvider {
    static final String AUTHORITY = "com.android.externalstorage.documents", ROOT = "primary";
    private static final int READ = Grants.READ, WRITE = Grants.WRITE;
    private static final String[] COLUMNS = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS, Document.COLUMN_SIZE};
    private static final String[] ROOTS = {Root.COLUMN_ROOT_ID, Root.COLUMN_FLAGS, Root.COLUMN_ICON, Root.COLUMN_TITLE, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_AVAILABLE_BYTES};

    static File folder;     // APKBOX_FILES, or null
    private static Documents it;
    private static Object front;

    /** After Photos.install, which puts the folders on the app's storage. */
    static void install() {
        if (!Photos.homes().isEmpty()) folder = new File(System.getenv("APKBOX_FILES"));
    }

    static boolean on() { return folder != null; }

    private static ProviderInfo info() {
        ProviderInfo info = new ProviderInfo();
        info.authority = AUTHORITY;
        info.name = "com.android.externalstorage.ExternalStorageProvider";
        info.packageName = "com.android.externalstorage";
        info.applicationInfo = new ApplicationInfo(Hidden.info());
        info.applicationInfo.packageName = info.packageName;
        info.applicationInfo.flags |= ApplicationInfo.FLAG_SYSTEM;
        info.exported = info.grantUriPermissions = info.enabled = true;
        info.readPermission = info.writePermission = permission.MANAGE_DOCUMENTS;
        return info;
    }

    /** What the package manager says about it: an app may ask whether an address is a document's. */
    static ResolveInfo resolve() {
        ResolveInfo it = new ResolveInfo();
        it.providerInfo = info();
        return it;
    }

    static ProviderInfo resolve(Object authority) { return on() && AUTHORITY.equals(authority) ? info() : null; }

    static synchronized Documents get() {
        if (it == null) {
            Documents made = new Documents();
            made.attachInfo(Hidden.app() != null ? Hidden.app() : (android.content.Context) Hidden.run(Hidden.process(), "getSystemContext"), info());
            it = made;
        }
        return it;
    }

    /** What the activity manager says when the app asks for the provider. The provider runs in the app, so Android's own checks let everything pass; ours come first. */
    static synchronized Object holder() {
        Binder binder = new Binder();
        if (front == null) {
            Object own = Hidden.run(get(), "getIContentProvider");
            front = Hooks.front("android.content.IContentProvider", (method, args) -> {
                if (method.getName().equals("asBinder")) return binder;
                if (!check(method.getName(), args)) return null;
                if (method.getName().equals("call")) return call(own, method, args);
                return Hidden.invoke(method, own, args);
            });
            binder.attachInterface((IInterface) front, "android.content.IContentProvider");
        }
        return Hidden.holder(info(), ((IInterface) front).asBinder());
    }

    // Who may do what

    private static boolean may(Uri uri, int how) { return uri != null && Access.may(Hidden.self(), uri, how); }

    private static void need(Uri uri, int how) {
        if (!may(uri, how)) throw new SecurityException("Permission Denial: " + (how == WRITE ? "writing " : "reading ") + "com.android.externalstorage.ExternalStorageProvider uri " + uri + " from pid=" + android.os.Process.myPid()
                + ", uid=" + android.os.Process.myUid() + " requires that you obtain access using ACTION_OPEN_DOCUMENT or related APIs");
    }

    /** As ContentProvider and DocumentsProvider check it. False if the answer is nothing. */
    private static boolean check(String method, Object[] args) {
        Uri uri = null;
        int at = -1;
        while (uri == null && args != null && ++at < args.length) if (args[at] instanceof Uri) uri = (Uri) args[at];
        switch (method) {
            case "getType": return may(uri, READ);
            case "getTypeAsync":
                if (!may(uri, READ)) Hidden.run(args[args.length - 1], "sendResult", new Bundle());
                return may(uri, READ);
            case "openFile":
            case "openAssetFile": need(uri, ((String) args[at + 1]).indexOf('w') < 0 ? READ : WRITE); return true;
            case "insert":
            case "bulkInsert":
            case "delete":
            case "update": need(uri, WRITE); return true;
            case "call": {
                String what = (String) args[args.length - 3];
                Bundle extras = (Bundle) args[args.length - 1];
                if (extras == null || !what.startsWith("android:")) return true;
                Uri from = extras.getParcelable("uri", Uri.class), parent = extras.getParcelable("parentUri", Uri.class), to = extras.getParcelable("android.content.extra.TARGET_URI", Uri.class);
                boolean reads = Arrays.asList("android:isChildDocument", "android:copyDocument", "android:findDocumentPath", "android:getDocumentMetadata").contains(what);
                need(from, reads ? READ : WRITE);
                if (parent != null) need(parent, READ);
                if (to != null && !what.equals("android:isChildDocument")) need(to, WRITE);
                if (what.equals("android:findDocumentPath") && !DocumentsContract.isTreeUri(from)) throw new SecurityException("Requires permission " + permission.MANAGE_DOCUMENTS);
                return true;
            }
            case "canonicalizeAsync":
            case "uncanonicalizeAsync":     // these go on to the ones without "Async", in the provider itself
            case "checkUriPermission":
            case "createCancellationSignal": return true;
            default: if (uri != null) need(uri, READ); return true;
        }
    }

    /** A document that was renamed, moved or copied has a new address, which the app may use like the old one. Android's provider asks the system for that. */
    private static Object call(Object own, Method method, Object[] args) {
        Bundle extras = (Bundle) args[args.length - 1];
        Uri from = extras == null ? null : extras.getParcelable("uri", Uri.class);
        int had = from == null || DocumentsContract.isTreeUri(from) ? 0 : Access.flags(Hidden.self(), from);
        Bundle answer = (Bundle) Hidden.invoke(method, own, args);
        Uri now = answer == null ? null : answer.getParcelable("uri", Uri.class);
        if (now != null && had != 0 && !DocumentsContract.isTreeUri(now)) Access.give(Hidden.self(), now, had);
        return answer;
    }

    /** Lets another app open a document, if this one may. */
    static void grant(Uri uri, String to, int flags) {
        if (!on()) return;
        int asked = flags & (READ | WRITE);
        if (!may(uri, asked)) throw new SecurityException("UID " + android.os.Process.myUid() + " does not have permission to " + uri);
        // It can pass on that it may be kept, or everything below it, only if it has that itself.
        int had = Access.flags(Hidden.self(), uri);
        Access.give(to, uri, asked | flags & had & (Grants.KEEP | Grants.PREFIX));
    }

    // Names and files

    private static List<String> parts(String id) throws FileNotFoundException {
        if (id == null || !id.startsWith(ROOT + ":")) throw new FileNotFoundException("No root for " + id);
        List<String> parts = new ArrayList<>();
        for (String each : id.substring(ROOT.length() + 1).split("/")) {
            if (each.isEmpty()) continue;
            if (each.equals(".") || each.equals("..") || each.indexOf('\0') >= 0 || parts.isEmpty() && each.startsWith(".")) throw new FileNotFoundException("Missing file for " + id);
            parts.add(each);
        }
        return parts;
    }

    /** One of the shared folders by the first part of a document's number; the Mac does not tell "download" from "Download". */
    private static String home(String first) {
        for (String each : Photos.homes().keySet()) if (each.equalsIgnoreCase(first)) return each;
        return null;
    }

    /** The file of a document that exists. */
    private static File file(String id) throws FileNotFoundException {
        File at = folder;
        List<String> parts = parts(id);
        for (int i = 0; i < parts.size(); i++) {
            String home = i == 0 ? home(parts.get(0)) : null;
            at = home != null ? Photos.homes().get(home) : new File(at, parts.get(i));
            // The shared folders themselves may be links that the user made. What is in them may not.
            if (home == null && Files.isSymbolicLink(at.toPath())) throw new FileNotFoundException("Missing file for " + id);
        }
        if (!at.exists()) throw new FileNotFoundException("Missing file for " + id);
        return at;
    }

    private static boolean top(String id) throws FileNotFoundException { return parts(id).isEmpty(); }

    /** The storage itself, and the folders on it that are always there. */
    private static boolean fixed(String id) throws FileNotFoundException {
        List<String> parts = parts(id);
        return parts.isEmpty() || parts.size() == 1 && home(parts.get(0)) != null;
    }

    private static String child(String parent, String name) { return parent + (parent.endsWith(":") || parent.endsWith("/") ? "" : "/") + name; }

    /** The folder that a document is in, or null. */
    static String parent(String id) {
        int cut = Math.max(id.lastIndexOf('/'), id.indexOf(':') + 1);
        return cut == id.length() ? null : id.substring(0, cut);
    }

    private static Map<String, File> children(String id) throws FileNotFoundException {
        Map<String, File> all = new LinkedHashMap<>();
        File at = file(id);
        boolean top = top(id);
        if (top) Photos.homes().forEach((name, home) -> all.put(child(id, name), home));
        File[] in = at.listFiles();
        for (File each : in == null ? new File[0] : in) {
            String name = each.getName();
            if (name.equals(".DS_Store") || top && (name.startsWith(".") || home(name) != null) || Files.isSymbolicLink(each.toPath()) || !each.isFile() && !each.isDirectory()) continue;
            all.put(child(id, name), each);
        }
        return all;
    }

    private static String type(File file) {
        if (file.isDirectory()) return Document.MIME_TYPE_DIR;
        String name = file.getName(), type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT));
        return type == null || name.lastIndexOf('.') < 0 ? "application/octet-stream" : type;
    }

    /** Folders that apps cannot have as a whole since Android 11. */
    static boolean blocked(String id) throws FileNotFoundException {
        List<String> parts = parts(id);
        return parts.isEmpty() || parts.size() == 1 && parts.get(0).equalsIgnoreCase("Download") || parts.get(0).equalsIgnoreCase("Android");
    }

    // What Android asks

    @Override public boolean onCreate() { return true; }

    @Override public Cursor queryRoots(String[] columns) {
        MatrixCursor all = new MatrixCursor(columns == null ? ROOTS : columns);
        all.newRow().add(Root.COLUMN_ROOT_ID, ROOT).add(Root.COLUMN_FLAGS, Root.FLAG_LOCAL_ONLY | Root.FLAG_SUPPORTS_CREATE | Root.FLAG_SUPPORTS_IS_CHILD).add(Root.COLUMN_TITLE, "Internal storage")
                .add(Root.COLUMN_DOCUMENT_ID, ROOT + ":").add(Root.COLUMN_AVAILABLE_BYTES, folder.getUsableSpace());
        return all;
    }

    private static void add(MatrixCursor to, String id, File file) throws FileNotFoundException {
        String type = type(file);
        boolean folder = file.isDirectory(), writes = file.canWrite();
        int flags = !writes ? 0 : folder ? Document.FLAG_DIR_SUPPORTS_CREATE : Document.FLAG_SUPPORTS_WRITE;
        if (writes && !fixed(id)) flags |= Document.FLAG_SUPPORTS_DELETE | Document.FLAG_SUPPORTS_RENAME | Document.FLAG_SUPPORTS_MOVE | Document.FLAG_SUPPORTS_REMOVE;
        if (!top(id)) flags |= Document.FLAG_SUPPORTS_COPY;
        if (folder && blocked(id)) flags |= Document.FLAG_DIR_BLOCKS_OPEN_DOCUMENT_TREE;
        if (type.startsWith("image/")) flags |= Document.FLAG_SUPPORTS_THUMBNAIL;
        List<String> parts = parts(id);
        to.newRow().add(Document.COLUMN_DOCUMENT_ID, id).add(Document.COLUMN_MIME_TYPE, type).add(Document.COLUMN_DISPLAY_NAME, parts.isEmpty() ? "Internal storage" : parts.get(parts.size() - 1))
                .add(Document.COLUMN_LAST_MODIFIED, file.lastModified()).add(Document.COLUMN_FLAGS, flags).add(Document.COLUMN_SIZE, file.length());
    }

    @Override public Cursor queryDocument(String id, String[] columns) throws FileNotFoundException {
        MatrixCursor one = new MatrixCursor(columns == null ? COLUMNS : columns);
        add(one, id, file(id));
        return one;
    }

    @Override public Cursor queryChildDocuments(String id, String[] columns, String order) throws FileNotFoundException {
        MatrixCursor all = new MatrixCursor(columns == null ? COLUMNS : columns);
        for (Map.Entry<String, File> each : children(id).entrySet()) add(all, each.getKey(), each.getValue());
        all.setNotificationUri(getContext().getContentResolver(), DocumentsContract.buildChildDocumentsUri(AUTHORITY, id));
        synchronized (asked) {
            asked.put(id, state(id));
        }
        return all;
    }

    @Override public String getDocumentType(String id) throws FileNotFoundException { return type(file(id)); }

    @Override public boolean isChildDocument(String parent, String id) {
        try {
            List<String> above = parts(parent), below = parts(id);
            file(id);   // a way that leads through a link is none
            if (above.size() > below.size()) return false;
            for (int i = 0; i < above.size(); i++) if (!above.get(i).equals(below.get(i)) && !(i == 0 && above.get(0).equalsIgnoreCase(below.get(0)))) return false;
            return true;
        } catch (FileNotFoundException e) {
            return false;
        }
    }

    @Override public DocumentsContract.Path findDocumentPath(String parent, String id) throws FileNotFoundException {
        String from = parent == null ? ROOT + ":" : parent;
        if (!isChildDocument(from, id)) throw new FileNotFoundException(id + " is not found under " + from);
        List<String> way = new ArrayList<>();
        for (String at = id; at != null; at = parts(at).size() == parts(from).size() ? null : parent(at)) way.add(0, at);
        way.set(0, from);
        return new DocumentsContract.Path(parent == null ? ROOT : null, way);
    }

    @Override public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal stop) throws FileNotFoundException {
        File file = file(id);
        if (file.isDirectory()) throw new FileNotFoundException(id + " is a directory");
        int how = ParcelFileDescriptor.parseMode(mode);
        ParcelFileDescriptor open = ParcelFileDescriptor.open(file, how & ~ParcelFileDescriptor.MODE_CREATE);
        return how == ParcelFileDescriptor.MODE_READ_ONLY ? open : new ParcelFileDescriptor(open) {
            @Override public void close() throws IOException {
                super.close();
                changed(id);
            }
        };
    }

    @Override public AssetFileDescriptor openDocumentThumbnail(String id, Point size, CancellationSignal stop) throws FileNotFoundException {
        return (AssetFileDescriptor) Hidden.run(DocumentsContract.class, "openImageThumbnail", file(id));
    }

    // Changing

    private static String valid(String name) { return (String) Hidden.run(android.os.FileUtils.class, "buildValidFatFilename", name); }

    private static File container(String id) throws FileNotFoundException {
        File at = file(id);
        if (!at.isDirectory()) throw new IllegalArgumentException("Parent document isn't a directory");
        return at;
    }

    /** A name in the storage itself must not be one of the folders that are elsewhere. */
    private static void free(String parent, String name) throws FileNotFoundException {
        if (top(parent) && (home(name) != null || name.startsWith("."))) throw new IllegalStateException("Already exists " + name);
    }

    @Override public String createDocument(String parent, String type, String wanted) throws FileNotFoundException {
        String name = valid(wanted);
        File in = container(parent);
        free(parent, name);
        File file = (File) Hidden.run(android.os.FileUtils.class, "buildUniqueFile", in, type, name);
        try {
            if (Document.MIME_TYPE_DIR.equals(type) ? !file.mkdir() : !file.createNewFile()) throw new IllegalStateException("Failed to create " + file.getName());
        } catch (IOException e) {
            throw new IllegalStateException("Failed to create " + file.getName() + ": " + e.getMessage());
        }
        String id = child(parent, file.getName());
        changed(id);
        return id;
    }

    /** Files that are to be changed or taken away: not the phone's own folders. */
    private static File loose(String id) throws FileNotFoundException {
        File file = file(id);
        if (fixed(id)) throw new IllegalStateException("This folder cannot be changed: " + id);
        return file;
    }

    @Override public String renameDocument(String id, String wanted) throws FileNotFoundException {
        String name = valid(wanted), parent = parent(id);
        File from = loose(id), to = new File(from.getParentFile(), name);
        free(parent, name);
        if (from.getName().equals(name)) return null;
        // The Mac takes "a" and "A" for the same file.
        if (!from.getName().equalsIgnoreCase(name)) to = (File) Hidden.run(android.os.FileUtils.class, "buildUniqueFile", from.getParentFile(), name);
        if (!from.renameTo(to)) throw new IllegalStateException("Failed to rename to " + to.getName());
        String now = child(parent, to.getName());
        changed(id);
        changed(now);
        return now;
    }

    @Override public void deleteDocument(String id) throws FileNotFoundException {
        try {
            Files.walkFileTree(loose(id).toPath(), new SimpleFileVisitor<Path>() {   // does not follow links
                @Override public FileVisitResult visitFile(Path file, BasicFileAttributes about) throws IOException {
                    Files.delete(file);
                    return FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult postVisitDirectory(Path folder, IOException e) throws IOException {
                    if (e != null) throw e;
                    Files.delete(folder);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (FileNotFoundException e) {
            throw e;
        } catch (IOException e) {
            throw new IllegalStateException("Failed to delete " + id, e);
        } finally {
            changed(id);
        }
    }

    @Override public void removeDocument(String id, String parent) throws FileNotFoundException { deleteDocument(id); }

    /** Where a copy goes, or a file that moves. A folder cannot go into itself. */
    private String goal(String id, String target, String name) throws FileNotFoundException {
        container(target);
        free(target, name);
        if (isChildDocument(id, target)) throw new IllegalStateException("Cannot put " + id + " into itself");
        return child(target, name);
    }

    @Override public String moveDocument(String id, String parent, String target) throws FileNotFoundException {
        File from = loose(id), to = new File(file(target), from.getName());
        String now = goal(id, target, from.getName());
        if (to.exists()) throw new IllegalStateException("Already exists " + now);
        try {
            Files.move(from.toPath(), to.toPath());
        } catch (IOException e) {
            throw new IllegalStateException("Failed to move to " + now, e);
        }
        changed(id);
        revokeDocumentPermission(id);
        changed(now);
        return now;
    }

    @Override public String copyDocument(String id, String target) throws FileNotFoundException {
        File from = file(id);
        if (top(id)) throw new IllegalStateException("Cannot copy " + id);
        goal(id, target, from.getName());
        File to = (File) Hidden.run(android.os.FileUtils.class, "buildUniqueFile", file(target), from.getName());
        Path start = from.toPath(), end = to.toPath();
        String now = child(target, to.getName());
        try {
            Files.walkFileTree(start, new SimpleFileVisitor<Path>() {
                @Override public FileVisitResult preVisitDirectory(Path folder, BasicFileAttributes about) throws IOException {
                    Files.createDirectory(end.resolve(start.relativize(folder).toString()));
                    return FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult visitFile(Path file, BasicFileAttributes about) throws IOException {
                    if (about.isRegularFile()) Files.copy(file, file.equals(start) ? end : end.resolve(start.relativize(file).toString()), StandardCopyOption.COPY_ATTRIBUTES);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new IllegalStateException("Failed to copy to " + now, e);
        } finally {
            changed(now);
        }
        return now;
    }

    // Telling about changes

    private static void changed(String id) {
        Set<Uri> news = new LinkedHashSet<>();
        news.add(DocumentsContract.buildDocumentUri(AUTHORITY, id));
        String parent = parent(id);
        if (parent != null) news.add(DocumentsContract.buildChildDocumentsUri(AUTHORITY, parent));
        tell(news);
    }

    private static void tell(Set<Uri> news) { Hidden.app().getContentResolver().notifyChange(news, null, 0); }

    private static final Map<String, String> asked = new LinkedHashMap<String, String>() {     // folders that the app has looked at lately, and what was in them
        @Override protected boolean removeEldestEntry(Map.Entry<String, String> each) { return size() > 20; }
    };
    private static boolean watching;

    private static String state(String id) {
        StringBuilder all = new StringBuilder();
        try {
            children(id).forEach((name, file) -> all.append(name).append('\0').append(file.length()).append('\0').append(file.lastModified()).append('\0'));
        } catch (FileNotFoundException e) {
            return "";
        }
        return all.toString();
    }

    /** Somebody wants to hear about documents: those that come from the Finder, too. */
    static synchronized void watch() {
        if (watching) return;
        watching = true;
        Thread thread = new Thread(() -> {
            for (;;) {
                android.os.SystemClock.sleep(1500);
                Map<String, String> before;
                synchronized (asked) {
                    before = new LinkedHashMap<>(asked);
                }
                Set<Uri> news = new LinkedHashSet<>();
                before.forEach((id, was) -> {
                    String now = state(id);
                    if (now.equals(was)) return;
                    synchronized (asked) {
                        asked.replace(id, was, now);
                    }
                    news.add(DocumentsContract.buildChildDocumentsUri(AUTHORITY, id));
                });
                if (!news.isEmpty() && Hidden.app() != null) tell(news);
            }
        }, "apkbox-files");
        thread.setDaemon(true);
        thread.start();
    }
}
