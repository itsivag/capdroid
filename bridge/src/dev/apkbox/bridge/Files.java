package dev.apkbox.bridge;

import android.media.MediaDataSource;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import java.io.FileDescriptor;
import java.io.IOException;

/** The bytes of a video, from wherever an app has it. */
final class Files {
    /** Part of an open file. The app may close its own descriptor afterwards. */
    static Mp4.Bytes of(FileDescriptor fd, long from, long length) throws IOException {
        ParcelFileDescriptor own = ParcelFileDescriptor.dup(fd);
        long size;
        try {
            size = Math.max(0, Math.min(length, Os.fstat(own.getFileDescriptor()).st_size - from));
        } catch (ErrnoException e) {
            own.close();
            throw e.rethrowAsIOException();
        }
        return new Mp4.Bytes() {
            @Override public int read(long at, byte[] to, int start, int n) throws IOException {
                int done = 0;
                n = (int) Math.min(n, size - at);
                try {
                    while (done < n) {
                        int k = Os.pread(own.getFileDescriptor(), to, start + done, n - done, from + at + done);
                        if (k <= 0) break;
                        done += k;
                    }
                } catch (ErrnoException e) {
                    throw e.rethrowAsIOException();
                }
                return done;
            }
            @Override public long size() { return size; }
            @Override public void close() throws IOException { own.close(); }
        };
    }

    static Mp4.Bytes of(MediaDataSource source) {
        return new Mp4.Bytes() {
            @Override public int read(long at, byte[] to, int start, int n) throws IOException {
                int done = 0;
                while (done < n) {
                    int k = source.readAt(at + done, to, start + done, n - done);
                    if (k <= 0) break;
                    done += k;
                }
                return done;
            }
            @Override public long size() throws IOException { return source.getSize(); }
            @Override public void close() throws IOException { source.close(); }
        };
    }

    /** A path or an address, as Android's own code hands it on. */
    static Mp4.Bytes of(String path, String[] keys, String[] values) throws IOException {
        String scheme = android.net.Uri.parse(path).getScheme();
        if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) return new Web(path, keys, values);
        java.io.File file = new java.io.File("file".equalsIgnoreCase(scheme) ? android.net.Uri.parse(path).getPath() : path);
        try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
            return of(in.getFD(), 0, Long.MAX_VALUE);
        }
    }

    /** A video on a server, read as it is needed. If the server cannot start in the middle, what comes before is read and dropped. */
    private static final class Web implements Mp4.Bytes {
        private static final int PIECE = 1 << 18, PIECES = 24; // 6 MB at most
        private final String address;
        private final String[] keys, values;
        private final java.util.concurrent.ExecutorService thread = java.util.concurrent.Executors.newSingleThreadExecutor(task -> { // Android allows no network on the app's main thread
            Thread it = new Thread(task, "apkbox-web");
            it.setDaemon(true);
            return it;
        });
        private final java.util.LinkedHashMap<Long, byte[]> pieces = new java.util.LinkedHashMap<>(16, 0.75f, true);
        private long size = -1, at;
        private java.io.InputStream in;
        private java.net.HttpURLConnection line;

        Web(String address, String[] keys, String[] values) throws IOException {
            this.address = address;
            this.keys = keys;
            this.values = values;
            try {
                piece(0);
            } catch (IOException e) {
                thread.shutdownNow();
                throw e;
            }
        }

        private byte[] piece(long number) throws IOException {
            try {
                return thread.submit(() -> {
                    byte[] it = pieces.get(number);
                    if (it != null) return it;
                    it = fetch(number * PIECE);
                    pieces.put(number, it);
                    if (pieces.size() > PIECES) pieces.remove(pieces.keySet().iterator().next());
                    return it;
                }).get();
            } catch (java.util.concurrent.ExecutionException e) {
                throw e.getCause() instanceof IOException ? (IOException) e.getCause() : new IOException(e.getCause());
            } catch (InterruptedException | java.util.concurrent.RejectedExecutionException e) {
                throw new java.io.InterruptedIOException("closed");
            }
        }

        private byte[] fetch(long from) throws IOException {
            if (size >= 0 && from >= size) return new byte[0];
            byte[] piece = new byte[PIECE];
            for (int turn = 0; ; turn++) {
                try {
                    if (in == null || from < at || from - at > 4 * PIECE) connect(from);
                    while (at < from) {
                        long k = in.skip(from - at);
                        if (k <= 0) return new byte[0];
                        at += k;
                    }
                    int n = 0, k;
                    while (n < PIECE && (k = in.read(piece, n, PIECE - n)) > 0) n += k;
                    at += n;
                    if (n < PIECE && size >= 0 && from + n < size) throw new java.io.EOFException("the connection ended");
                    if (n < PIECE && size < 0) size = from + n;
                    return n == PIECE ? piece : java.util.Arrays.copyOf(piece, n);
                } catch (IOException e) {
                    hang();
                    if (turn == 2) throw e;
                }
            }
        }

        private void connect(long from) throws IOException {
            hang();
            line = (java.net.HttpURLConnection) new java.net.URL(address).openConnection();
            line.setConnectTimeout(15_000);
            line.setReadTimeout(15_000);
            for (int i = 0; keys != null && i < keys.length; i++) line.setRequestProperty(keys[i], values[i]);
            line.setRequestProperty("Accept-Encoding", "identity");
            line.setRequestProperty("Range", "bytes=" + from + "-");
            int code = line.getResponseCode();
            if (code != 200 && code != 206) throw new IOException("the server says " + code);
            in = line.getInputStream();
            at = code == 206 ? from : 0;
            long length = line.getContentLengthLong();
            if (length >= 0) size = at + length;
        }

        private void hang() {
            if (line != null) line.disconnect();
            line = null;
            in = null;
        }

        @Override public int read(long at, byte[] to, int start, int n) throws IOException {
            int done = 0;
            while (done < n) {
                long number = (at + done) / PIECE;
                byte[] piece = piece(number);
                int from = (int) (at + done - number * PIECE), k = Math.min(n - done, piece.length - from);
                if (k <= 0) break;
                System.arraycopy(piece, from, to, start + done, k);
                done += k;
            }
            return done;
        }
        @Override public long size() { return size; }
        @Override public void close() {
            thread.execute(this::hang);
            thread.shutdown();
        }
    }
}
