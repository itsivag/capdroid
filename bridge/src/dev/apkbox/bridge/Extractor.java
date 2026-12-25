package dev.apkbox.bridge;

import android.media.MediaDataSource;
import android.media.MediaExtractor;
import android.os.PersistableBundle;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** MediaExtractor, for the files that Mp4 reads. The methods with Android's names answer for the native ones, which apksim leaves out. */
final class Extractor {
    private static final Held<Extractor> held = new Held<>(MediaExtractor.class, "mNativeContext");

    private Mp4 file;
    private boolean[] chosen;
    private int[] at;
    private long sought;

    static void install() { Natives.install(MediaExtractor.class, Extractor.class); }

    private static Extractor of(MediaExtractor app) {
        Extractor it = held.get(app);
        if (it == null) throw new IllegalStateException("the extractor is released");
        return it;
    }

    static void native_setup(MediaExtractor app) { held.put(app, new Extractor()); }
    static void release(MediaExtractor app) {
        Extractor it = held.remove(app);
        if (it != null) it.close();
    }
    static void native_finalize(MediaExtractor app) { release(app); }

    private synchronized void close() {
        try {
            if (file != null) file.close();
        } catch (IOException e) {
            Bridge.log("could not close a video", e);
        }
        file = null;
    }

    private synchronized void open(Mp4.Bytes bytes) throws IOException {
        if (file != null) throw new IOException("the extractor has a file already");
        boolean fine = false;
        try {
            file = Mp4.open(bytes);
            fine = file != null;
        } finally {
            if (!fine) bytes.close();
        }
        if (file == null) throw new IOException("Failed to instantiate extractor.");
        chosen = new boolean[file.tracks.size()];
        at = new int[chosen.length];
    }

    static void setDataSource(MediaExtractor app, FileDescriptor fd, long offset, long length) throws IOException { of(app).open(Files.of(fd, offset, length)); }
    static void setDataSource(MediaExtractor app, MediaDataSource source) throws IOException { of(app).open(Files.of(source)); }

    static void nativeSetDataSource(MediaExtractor app, Object http, String path, String[] keys, String[] values) throws IOException { of(app).open(Files.of(path, keys, values)); }

    private synchronized int count() { return file == null ? 0 : chosen.length; }
    private Mp4.Track track(int index) {
        if (file == null || index < 0 || index >= chosen.length) throw new IllegalArgumentException("no track " + index);
        return file.tracks.get(index);
    }
    static int getTrackCount(MediaExtractor app) { return of(app).count(); }
    static Map<String, Object> getTrackFormatNative(MediaExtractor app, int index) {
        Extractor it = of(app);
        synchronized (it) { return copy(it.track(index).format); }
    }
    /** The app may do as it likes with it. */
    static Map<String, Object> copy(Map<String, Object> format) {
        Map<String, Object> copy = new HashMap<>(format);
        copy.replaceAll((key, value) -> value instanceof ByteBuffer ? direct((ByteBuffer) value) : value);
        return copy;
    }
    private static ByteBuffer direct(ByteBuffer from) {
        ByteBuffer to = ByteBuffer.allocateDirect(from.remaining());
        to.put(from.duplicate()).flip();
        return to;
    }
    static Map<String, Object> getFileFormatNative(MediaExtractor app) {
        Extractor it = of(app);
        synchronized (it) {
            Map<String, Object> format = new HashMap<>();
            if (it.file != null) format.put("mime", it.file.tracks.stream().anyMatch(t -> t.video) ? "video/mp4" : "audio/mp4");
            return format;
        }
    }

    static void selectTrack(MediaExtractor app, int index) {
        Extractor it = of(app);
        synchronized (it) {
            Mp4.Track track = it.track(index);
            if (it.chosen[index]) return;
            it.chosen[index] = true;
            it.at[index] = track.seek(it.sought, 0);
        }
    }
    static void unselectTrack(MediaExtractor app, int index) {
        Extractor it = of(app);
        synchronized (it) {
            it.track(index);
            it.chosen[index] = false;
        }
    }

    static void seekTo(MediaExtractor app, long time, int mode) {
        if (mode < 0 || mode > 2) throw new IllegalArgumentException();
        Extractor it = of(app);
        synchronized (it) {
            it.sought = Math.max(0, time);
            for (int i = 0; i < it.count(); i++) if (it.chosen[i]) it.at[i] = it.track(i).seek(it.sought, mode);
        }
    }

    /** The track whose sample comes next, or -1. */
    private int next() {
        int first = -1;
        for (int i = 0; i < count(); i++) {
            Mp4.Track track = file.tracks.get(i);
            if (chosen[i] && at[i] < track.count && (first < 0 || track.time(at[i]) < file.tracks.get(first).time(at[first]))) first = i;
        }
        return first;
    }

    static boolean advance(MediaExtractor app) {
        Extractor it = of(app);
        synchronized (it) {
            int i = it.next();
            if (i >= 0) it.at[i]++;
            return it.next() >= 0;
        }
    }
    static int readSampleData(MediaExtractor app, ByteBuffer to, int offset) {
        Extractor it = of(app);
        synchronized (it) {
            int i = it.next();
            if (i < 0) return -1;
            if (offset < 0 || offset > to.capacity()) throw new IllegalArgumentException();
            try {
                int n = it.file.read(it.track(i), it.at[i], to, offset);
                to.limit(offset + n).position(offset);
                return n;
            } catch (IOException e) { // Android says no more than that there is nothing to read
                Bridge.log("could not read a sample", e);
                return -1;
            }
        }
    }
    static int getSampleTrackIndex(MediaExtractor app) {
        Extractor it = of(app);
        synchronized (it) { return it.next(); }
    }
    static long getSampleTime(MediaExtractor app) {
        Extractor it = of(app);
        synchronized (it) {
            int i = it.next();
            return i < 0 ? -1 : Math.max(0, it.track(i).time(it.at[i]));
        }
    }
    static long getSampleSize(MediaExtractor app) {
        Extractor it = of(app);
        synchronized (it) {
            int i = it.next();
            return i < 0 ? -1 : it.track(i).sizes[it.at[i]];
        }
    }
    static int getSampleFlags(MediaExtractor app) {
        Extractor it = of(app);
        synchronized (it) {
            int i = it.next();
            return i < 0 ? -1 : it.track(i).keys[it.at[i]] ? MediaExtractor.SAMPLE_FLAG_SYNC : 0;
        }
    }
    static boolean getSampleCryptoInfo(MediaExtractor app, android.media.MediaCodec.CryptoInfo info) { return false; }
    static long getCachedDuration(MediaExtractor app) { return -1; }
    static boolean hasCacheReachedEndOfStream(MediaExtractor app) { return true; }
    static List<Object> native_getAudioPresentations(MediaExtractor app, int track) { return new ArrayList<>(); }
    static PersistableBundle native_getMetrics(MediaExtractor app) {
        PersistableBundle metrics = new PersistableBundle();
        metrics.putString("android.media.mediaextractor.fmt", "MPEG4Extractor");
        metrics.putString("android.media.mediaextractor.mime", "video/mp4");
        metrics.putInt("android.media.mediaextractor.ntrk", of(app).count());
        return metrics;
    }
}
