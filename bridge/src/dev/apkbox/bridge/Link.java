package dev.apkbox.bridge;

import android.os.Binder;
import android.os.DeadObjectException;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.ref.Cleaner;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A connection between two apps' processes that carries Binder calls both ways. Each side numbers the objects it has
 * handed out. Object 0 is the app's Desk, through which the other app asks for services.
 */
final class Link {
    private static final byte CALL = 1, REPLY = 2, RELEASE = 3, GOT = 4;
    private static final int OBJECT = 28;              // a Binder object in a Parcel: flat_binder_object and its stability
    private static final int FILE = 24;                // an open file in a Parcel: flat_binder_object
    private static final int FILES = 200;              // in one frame; macOS takes up to 253
    private static final int LARGEST = 64 << 20;
    static final int OK = 0, UNKNOWN = 1, FAILED = 2;  // how a call went
    private static final ExecutorService threads = Executors.newCachedThreadPool(work -> {
        Thread thread = new Thread(work, "binder:apkbox");
        thread.setDaemon(true);
        return thread;
    });
    private static final Cleaner cleaner = Cleaner.create();

    final String peer;          // the other app's package
    final int uid;              // the uid that apps see for it
    final int pid;              // its process
    private final int fd;
    private volatile boolean alive = true;
    private final Object writing = new Object();

    Link(int fd, String peer, int uid) {
        this.fd = fd;
        this.peer = peer;
        this.uid = uid;
        this.pid = Sockets.peer(fd);
    }

    void run() {
        Thread reader = new Thread(this::read, "apkbox-link " + peer);
        reader.setDaemon(true);
        reader.start();
    }

    boolean alive() { return alive; }

    // Objects

    private static final class Export { IBinder binder; int count; final ArrayDeque<Runnable> oneway = new ArrayDeque<>(); }
    private final Map<Integer, Export> exports = new HashMap<>();
    private final Map<IBinder, Integer> ids = new IdentityHashMap<>();
    private int last;
    private static final class Count implements Runnable {
        final Link link;
        final int id;
        int received;
        Count(Link link, int id) { this.link = link; this.id = id; }
        /** The app no longer uses the object. */
        @Override public void run() { link.release(id, received); }
    }
    private static final class Known { WeakReference<Remote> remote; Count count; }
    private final Map<Integer, Known> imports = new HashMap<>();
    private final Set<Remote> kept = ConcurrentHashMap.newKeySet();    // someone waits for their death

    Remote desk() { return new Remote(this, 0); }
    void keep(Remote remote) { kept.add(remote); }
    void forget(Remote remote) { kept.remove(remote); }

    private int export(IBinder binder) {
        synchronized (exports) {
            Integer id = ids.get(binder);
            if (id == null) {
                id = ++last;
                Export e = new Export();
                e.binder = binder;
                exports.put(id, e);
                ids.put(binder, id);
            }
            exports.get(id).count++;
            return id;
        }
    }

    private IBinder importObject(int id) {
        synchronized (imports) {
            Known known = imports.get(id);
            Remote remote = known == null ? null : known.remote.get();
            if (remote == null) {
                remote = new Remote(this, id);
                known = new Known();
                known.remote = new WeakReference<>(remote);
                known.count = new Count(this, id);
                cleaner.register(remote, known.count);
                imports.put(id, known);
            }
            known.count.received++;
            return remote;
        }
    }

    private void release(int id, int count) {
        synchronized (imports) {
            Known known = imports.get(id);
            if (known != null && known.remote.get() == null) imports.remove(id);
        }
        send(RELEASE, ByteBuffer.allocate(8).putInt(id).putInt(count).array(), Collections.emptyList());
    }

    private void released(int id, int count) {
        synchronized (exports) {
            Export e = exports.get(id);
            if (e == null || (e.count -= count) > 0) return;
            exports.remove(id);
            ids.remove(e.binder);
        }
    }

    // Parcels. A Parcel is plain bytes, except for the objects in it: those are sent as numbers and put back in place.

    // Open files go next to them: macOS makes a descriptor for the same file in the other process.

    /** Fills in `out`, and `files` with the files that belong to it. */
    private void write(DataOutputStream out, Parcel parcel, List<ParcelFileDescriptor> files) throws IOException {
        int size = parcel == null ? 0 : parcel.dataSize(), from = 0;
        if (size > LARGEST) throw new IllegalArgumentException("too large for a Binder call: " + size);
        List<Integer> places = new ArrayList<>(), open = new ArrayList<>();
        if (size > 0) find(parcel, 0, size, Hidden::hasBinders, places);
        if (size > 0 && parcel.hasFileDescriptors()) find(parcel, 0, size, Parcel::hasFileDescriptors, open);
        if (open.size() > FILES) throw new IllegalArgumentException("too many open files for a Binder call: " + open.size());
        places.addAll(open);
        Collections.sort(places);
        out.writeInt(size);
        out.writeInt(places.size());
        for (int place : places) {
            raw(out, parcel, from, place - from);
            parcel.setDataPosition(place);
            if (open.contains(place)) {
                out.writeByte(2);
                files.add(parcel.readFileDescriptor()); // a copy, which stays open until the other side has its own
                from = place + FILE;
                continue;
            }
            IBinder binder = parcel.readStrongBinder();
            boolean theirs = binder instanceof Remote && ((Remote) binder).link == this;
            out.writeByte(theirs ? 1 : 0);
            out.writeInt(theirs ? ((Remote) binder).id : export(binder));
            from = place + OBJECT;
        }
        raw(out, parcel, from, size - from);
    }

    private static void raw(DataOutputStream out, Parcel parcel, int from, int n) throws IOException {
        out.writeInt(n);
        if (n == 0) return;
        Parcel part = Parcel.obtain();
        part.appendFrom(parcel, from, n);
        out.write(part.marshall());
        part.recycle();
    }

    private interface Has { boolean in(Parcel parcel, int from, int n); }

    /** The places between `from` and `to` where an object starts: halve the range until only those are left. */
    private static void find(Parcel parcel, int from, int to, Has objects, List<Integer> places) {
        int end = Math.min(to + 20, parcel.dataSize()); // an object that starts at to - 4 ends here
        if (end - from < 24 || !objects.in(parcel, from, end - from)) return;
        if (to - from <= 4) {
            places.add(from);
            return;
        }
        int middle = from + ((to - from) / 2 & ~3);
        find(parcel, from, middle, objects, places);
        find(parcel, middle, to, objects, places);
    }

    /** Reads a parcel back from a frame, and closes the frame's files: the parcel has copies. */
    private void read(Frame frame, Parcel parcel) {
        ByteBuffer in = frame.in;
        int file = 0;
        in.getInt();
        int objects = in.getInt();
        if (parcel != null) parcel.setDataPosition(0);
        for (int i = 0; i <= objects; i++) {
            byte[] bytes = new byte[in.getInt()];
            in.get(bytes);
            if (parcel != null && bytes.length > 0) {
                Parcel part = Parcel.obtain();
                part.unmarshall(bytes, 0, bytes.length);
                parcel.appendFrom(part, 0, bytes.length);
                part.recycle();
            }
            if (i == objects) break;
            byte kind = in.get();
            if (kind == 2) {
                if (parcel != null) parcel.writeFileDescriptor(frame.files.get(file++).getFileDescriptor());
                continue;
            }
            boolean ours = kind == 1;
            int id = in.getInt();
            IBinder binder;
            if (ours) {
                synchronized (exports) {
                    Export e = exports.get(id);
                    binder = e == null ? null : e.binder;
                }
            } else {
                binder = importObject(id);
            }
            if (parcel != null) parcel.writeStrongBinder(binder);
        }
        close(frame.files);
        if (parcel != null) parcel.setDataPosition(0);
    }

    // Calls

    private static final class Waiting { final CountDownLatch done = new CountDownLatch(1); Frame reply; }
    private final Map<Integer, Waiting> waiting = new ConcurrentHashMap<>();
    private final AtomicInteger calls = new AtomicInteger();

    boolean call(int id, int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        boolean oneway = (flags & IBinder.FLAG_ONEWAY) != 0;
        int number = calls.incrementAndGet();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        List<ParcelFileDescriptor> files = new ArrayList<>();
        try {
            out.writeInt(number);
            out.writeInt(id);
            out.writeInt(code);
            out.writeInt(flags);
            write(out, data, files);
        } catch (IOException impossible) {
            throw new AssertionError(impossible);
        }
        Waiting mine = new Waiting();
        if (!oneway) waiting.put(number, mine);
        if (!alive || !send(CALL, bytes.toByteArray(), files)) {
            waiting.remove(number);
            throw new DeadObjectException();
        }
        if (oneway) return true;
        boolean interrupted = false;
        while (true) {
            try {
                mine.done.await();
                break;
            } catch (InterruptedException e) {
                interrupted = true; // Binder calls cannot be interrupted
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
        if (mine.reply == null) throw new DeadObjectException();
        int how = mine.reply.in.getInt();
        read(mine.reply, reply);
        if (how == FAILED) throw new RemoteException("the call failed in " + peer);
        return how == OK;
    }

    private void answer(Frame frame) {
        ByteBuffer in = frame.in;
        int number = in.getInt(), id = in.getInt(), code = in.getInt(), flags = in.getInt();
        Parcel data = Parcel.obtain();
        read(frame, data);  // here, in order, so that objects are known before their release can arrive
        IBinder target;
        Export export;
        synchronized (exports) {
            export = exports.get(id);
            target = id == 0 ? Bridge.desk : export == null ? null : export.binder;
        }
        Runnable work = () -> perform(number, target, code, data, flags);
        if ((flags & IBinder.FLAG_ONEWAY) == 0 || export == null) {
            threads.execute(work);
            return;
        }
        // Calls that nobody waits for reach an object one at a time, in the order they were made.
        synchronized (export.oneway) {
            export.oneway.add(work);
            if (export.oneway.size() > 1) return;
        }
        threads.execute(() -> {
            for (Runnable next = work; next != null; ) {
                next.run();
                synchronized (export.oneway) {
                    export.oneway.remove();
                    next = export.oneway.peek();
                }
            }
        });
    }

    private void perform(int number, IBinder target, int code, Parcel data, int flags) {
        Parcel reply = Parcel.obtain();
        int how = FAILED;
        current.set(this);
        Binder.restoreCallingIdentity(((long) uid << 32) | pid);
        try {
            if (target != null) how = target.transact(code, data, reply, flags) ? OK : UNKNOWN;
        } catch (RuntimeException e) {
            // As Binder does: the caller gets the exception.
            reply.setDataSize(0);
            reply.setDataPosition(0);
            try {
                reply.writeException(e);
                how = OK;
            } catch (RuntimeException other) {
                Bridge.log("a call from " + peer + " failed", e);
                reply.setDataSize(0);
            }
        } catch (RemoteException e) {
            Bridge.log("a call from " + peer + " failed", e);
        } finally {
            Binder.clearCallingIdentity();
            current.remove();
        }
        if ((flags & IBinder.FLAG_ONEWAY) == 0) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            List<ParcelFileDescriptor> files = new ArrayList<>();
            try {
                out.writeInt(number);
                out.writeInt(how);
                write(out, reply, files);
            } catch (IOException impossible) {
                throw new AssertionError(impossible);
            } catch (RuntimeException e) {
                Bridge.log("a reply to " + peer + " could not be sent", e);
                bytes.reset();
                byte[] failed = ByteBuffer.allocate(20).putInt(number).putInt(FAILED).putInt(0).putInt(0).putInt(0).array();
                bytes.write(failed, 0, failed.length);
                close(files);
            }
            send(REPLY, bytes.toByteArray(), files);
        }
        data.recycle();
        reply.recycle();
    }

    /** Who is calling the Desk. */
    static final ThreadLocal<Link> current = new ThreadLocal<>();

    // The socket

    /** What came over the socket: the bytes and the open files. */
    private static final class Frame {
        final ByteBuffer in;
        final List<ParcelFileDescriptor> files = new ArrayList<>();
        Frame(byte[] body) { in = ByteBuffer.wrap(body); }
    }

    /** Files that were sent. macOS can lose one that nobody has open while it is on its way, so these wait for GOT. */
    private final ArrayDeque<ParcelFileDescriptor> sent = new ArrayDeque<>();

    /** A frame: how long it is, its kind, how many files come with it, the bytes, and then the files. */
    private boolean send(byte kind, byte[] body, List<ParcelFileDescriptor> files) {
        byte[] frame = ByteBuffer.allocate(6 + body.length).putInt(body.length).put(kind).put((byte) files.size()).put(body).array();
        int[] fds = new int[files.size()];
        for (int i = 0; i < fds.length; i++) fds[i] = files.get(i).getFd();
        synchronized (writing) {
            if (alive && Sockets.write(fd, frame, frame.length) && (fds.length == 0 || Sockets.give(fd, fds))) {
                sent.addAll(files);
                return true;
            }
        }
        close(files);
        return false;
    }

    private static void close(Collection<ParcelFileDescriptor> files) {
        for (ParcelFileDescriptor file : files) {
            try {
                file.close();
            } catch (IOException e) {
                Bridge.log("could not close a file", e);
            }
        }
        files.clear();
    }

    private void got(int n) {
        List<ParcelFileDescriptor> there = new ArrayList<>();
        synchronized (writing) {
            for (int i = 0; i < n && !sent.isEmpty(); i++) there.add(sent.remove());
        }
        close(there);
    }

    private void read() {
        byte[] head = new byte[6];
        try {
            while (Sockets.read(fd, head, 6)) {
                ByteBuffer h = ByteBuffer.wrap(head);
                int size = h.getInt(), files = head[5] & 255;
                if (size < 0 || size > LARGEST + (1 << 20)) break;
                byte[] body = new byte[size];
                if (!Sockets.read(fd, body, size)) break;
                Frame frame = new Frame(body);
                ByteBuffer in = frame.in;
                if (files > 0) {
                    int[] fds = Sockets.take(fd, files);
                    if (fds == null) break;
                    for (int each : fds) frame.files.add(ParcelFileDescriptor.adoptFd(each));
                    send(GOT, ByteBuffer.allocate(4).putInt(files).array(), Collections.emptyList());
                }
                switch (head[4]) {
                    case CALL: answer(frame); break;
                    case GOT: got(in.getInt()); break;
                    case REPLY:
                        Waiting it = waiting.remove(in.getInt());
                        if (it != null) {
                            it.reply = frame;
                            it.done.countDown();
                        }
                        break;
                    case RELEASE: released(in.getInt(), in.getInt()); break;
                }
            }
        } catch (RuntimeException e) {
            Bridge.log("the link to " + peer + " broke", e);
        }
        synchronized (writing) {
            alive = false;
            Sockets.shut(fd);
            Sockets.close(fd);
            close(sent);
        }
        Bridge.ended(this);
        for (Waiting it : waiting.values()) it.done.countDown();
        for (Remote remote : kept) remote.died();
        kept.clear();
    }

    @SuppressWarnings("unchecked")
    static <T extends Throwable> void sneak(Throwable e) throws T { throw (T) e; }
}
