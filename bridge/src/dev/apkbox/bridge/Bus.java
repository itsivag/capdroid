package dev.apkbox.bridge;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;

/**
 * The folder that apps find each other in. Each app has a file named after the uid that the others see for it, which
 * holds its package, and listens on a socket next to that file while it runs.
 */
final class Bus {
    private static final int FIRST = 20000; // every apksim instance gives its app uid 10000; these are told apart
    private final File folder;
    private final Map<String, Link> links = new HashMap<>();
    private volatile int uid; // 0 until this app has entered

    Bus(String folder) { this.folder = new File(folder); }

    static String read(File file) {
        try {
            return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private int uidOf(String app, boolean add) throws IOException {
        for (int uid = FIRST; ; uid++) {
            File file = new File(folder, "" + uid);
            if (file.exists()) {
                if (read(file).equals(app)) return uid;
            } else if (add) {
                Files.write(file.toPath(), app.getBytes(StandardCharsets.UTF_8));
                return uid;
            } else {
                return 0;
            }
        }
    }

    String appOf(int uid) { return uid < FIRST ? "" : read(new File(folder, "" + uid)); }

    /** The uid this name already has, or 0. */
    private int known(String app) {
        try {
            return uidOf(app, false);
        } catch (IOException e) {
            return 0;
        }
    }
    int uid() { return uid; }

    /** The uid of an app, which it gets here if it never ran. */
    int uidOf(String app) {
        try {
            int known = uidOf(app, false);
            if (known != 0) return known;
            synchronized (this) {   // Java allows one lock on a file per process
                try (RandomAccessFile file = new RandomAccessFile(new File(folder, "lock"), "rw"); FileLock lock = file.getChannel().lock()) {
                    return uidOf(app, true);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    File file(String name) { return new File(folder, name); }

    /** The lists of apps: the phone's, and what each running app says about itself. */
    File[] lists() {
        File[] all = folder.listFiles((in, name) -> name.equals("apps.json") || name.endsWith(".app"));
        if (all == null) return new File[0];
        Arrays.sort(all, Comparator.comparing((File file) -> !file.getName().equals("apps.json")).thenComparing(File::getName));
        return all;
    }

    /**
     * Gives this app its number, and tells the others which app that is. The app's own code may run before start() has come to join():
     * whoever asks another app first does it then, as the others turn away a caller without a number.
     */
    synchronized void enter() throws IOException {
        android.content.pm.ApplicationInfo info = uid != 0 || Side.NAME != null ? null : Hidden.info();
        if (info == null) return;
        folder.mkdirs();
        int number = uidOf(info.packageName);
        try {
            about(number, new org.json.JSONArray().put(new org.json.JSONObject().put("package", info.packageName).put("instance", Bridge.instance).put("apk", info.sourceDir)).toString());
        } catch (org.json.JSONException e) {
            throw new IOException(e);
        }
        uid = number;
    }

    private void about(int number, String text) throws IOException {
        Files.write(file(number + ".app").toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    /** From here on, the others can call this app. */
    void join() throws IOException {
        enter();
        listen();
    }

    /** The same for a process of an app: see Side. */
    void join(int number) throws IOException {
        folder.mkdirs();
        about(number, "[]");
        uid = number;
        listen();
    }

    private void listen() throws IOException {
        int door = Sockets.listen(new File(folder, uid + ".sock").getPath());
        if (door < 0) throw new IOException("cannot listen: error " + -door);
        Thread thread = new Thread(() -> {
            for (int fd; (fd = Sockets.accept(door)) >= 0; ) {
                if (fd > 0) greet(fd);
            }
        }, "apkbox-door");
        thread.setDaemon(true);
        thread.start();
    }

    /** The first thing a caller sends is its uid. */
    private void greet(int fd) {
        byte[] hello = new byte[4];
        String app = Sockets.read(fd, hello, 4) ? appOf(java.nio.ByteBuffer.wrap(hello).getInt()) : "";
        if (app.isEmpty()) {
            Sockets.close(fd);
            return;
        }
        int caller = java.nio.ByteBuffer.wrap(hello).getInt();
        int owner = known(app);
        // A companion shares the app's package, but it is not the process other apps should keep calling.
        boolean companion = owner != 0 && caller != owner && app.equals(read(new File(folder, "" + caller)));
        Link link = new Link(fd, app, companion ? owner : caller);
        synchronized (links) {
            if (!companion) links.putIfAbsent(app, link); // both may call at once; then each uses its own
        }
        link.run();
    }

    /** Sensitive account calls also require the OS peer to own the package's listening socket.
     * The UID sent in the greeting alone is insufficient. Close the probe without a greeting. */
    boolean isMainPeer(Link link) {
        if (link == null || !link.alive() || link.pid <= 0 || known(link.peer) != link.uid) return false;
        int fd = Sockets.connect(file(link.uid + ".sock").getPath());
        if (fd < 0) return false;
        try { return Sockets.peer(fd) == link.pid; }
        finally { Sockets.close(fd); }
    }

    /** A link to another app, or null if it is not running. */
    Link to(String app) {
        synchronized (links) {
            Link link = links.get(app);
            if (link != null && link.alive()) return link;
            try {
                enter();
                int uid = uidOf(app, false);
                int fd = uid == 0 || uid == this.uid ? -1 : Sockets.connect(new File(folder, uid + ".sock").getPath());
                if (fd < 0) return null;
                if (!Sockets.write(fd, java.nio.ByteBuffer.allocate(4).putInt(this.uid).array(), 4)) {
                    Sockets.close(fd);
                    return null;
                }
                link = new Link(fd, app, uid);
                links.put(app, link);
                link.run();
                return link;
            } catch (IOException e) {
                return null;
            }
        }
    }

    /** A link to a process of this app's own: see Side. */
    Link side(int number, String name) {
        try {
            enter();
        } catch (IOException e) {
            return null;
        }
        int fd = Sockets.connect(new File(folder, number + ".sock").getPath());
        if (fd < 0) return null;
        if (!Sockets.write(fd, java.nio.ByteBuffer.allocate(4).putInt(this.uid).array(), 4)) {
            Sockets.close(fd);
            return null;
        }
        // An isolated process keeps its own name. A companion is this app, and callers see the app's uid.
        String peer = name;
        int seen = number;
        String self = Hidden.self();
        if (Elsewhere.NAME != null || (self != null && self.equals(appOf(number)) && !name.equals(self))) {
            if (self != null && !self.isEmpty()) peer = self;
            int owner = self == null ? 0 : known(self);
            if (owner != 0) seen = owner;
        }
        Link link = new Link(fd, peer, seen);
        link.run();
        return link;
    }

    void ended(Link link) {
        synchronized (links) {
            links.remove(link.peer, link);
        }
    }
}
