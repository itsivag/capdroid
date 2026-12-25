package dev.apkbox.bridge;

import android.graphics.Bitmap;
import android.media.MediaDataSource;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** MediaMetadataRetriever, for the files that Mp4 reads: what is said about them, and single pictures. The methods with Android's names answer for the native ones. */
final class Retriever {
    private static final Held<Retriever> held = new Held<>(MediaMetadataRetriever.class, "mNativeContext");
    private Mp4 file;
    private long size;

    static void install() { Natives.install(MediaMetadataRetriever.class, Retriever.class); }

    private static Retriever of(MediaMetadataRetriever app) {
        Retriever it = held.get(app);
        if (it == null) throw new IllegalStateException("No retriever available");
        return it;
    }

    static void native_setup(MediaMetadataRetriever app) { held.put(app, new Retriever()); }
    static void release(MediaMetadataRetriever app) {
        Retriever it = held.remove(app);
        if (it != null) it.close();
    }
    static void native_finalize(MediaMetadataRetriever app) { release(app); }

    private synchronized void close() {
        try {
            if (file != null) file.close();
        } catch (IOException e) {
            Bridge.log("could not close a video", e);
        }
        file = null;
    }

    private interface Opens { Mp4.Bytes open() throws IOException; }
    private synchronized void open(Opens from) {
        close();
        Mp4.Bytes bytes = null;
        try {
            bytes = from.open();
            size = bytes.size();
            file = Mp4.open(bytes);
            if (file != null || sound(bytes)) return; // for those apksim says nothing, and that is no failure
        } catch (IOException e) {
            Bridge.log("could not read a video", e);
        } finally {
            try {
                if (file == null && bytes != null) bytes.close();
            } catch (IOException ignored) { }
        }
        throw new RuntimeException("setDataSource failed: status = 0x80000000");
    }

    /** Whether it looks like one of the other files that Android knows. */
    private static boolean sound(Mp4.Bytes bytes) throws IOException {
        byte[] head = new byte[4];
        if (bytes.read(0, head, 0, 4) < 4) return false;
        String four = new String(head, StandardCharsets.ISO_8859_1);
        return four.startsWith("ID3") || ((head[0] & 255) == 255 && (head[1] & 0xe0) == 0xe0) || List.of("OggS", "RIFF", "fLaC", "MThd", "#!AM", "\u001a\u0045\u00df\u00a3").contains(four);
    }

    static void _setDataSource(MediaMetadataRetriever app, FileDescriptor fd, long offset, long length) { of(app).open(() -> Files.of(fd, offset, length)); }
    static void _setDataSource(MediaMetadataRetriever app, MediaDataSource source) { of(app).open(() -> Files.of(source)); }
    static void _setDataSource(MediaMetadataRetriever app, Object http, String path, String[] keys, String[] values) { of(app).open(() -> Files.of(path, keys, values)); }

    private Mp4.Track track(boolean video) {
        if (file != null) for (Mp4.Track each : file.tracks) if (each.video == video && (video || each.mime.startsWith("audio/"))) return each;
        return null;
    }

    static String nativeExtractMetadata(MediaMetadataRetriever app, int key) {
        Retriever it = of(app);
        synchronized (it) { return it.file == null ? null : it.say(key); }
    }

    private String say(int key) {
        Mp4.Track video = track(true), sound = track(false);
        switch (key) {
        case MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER: return pair("trkn");
        case MediaMetadataRetriever.METADATA_KEY_ALBUM: return text("\u00a9alb", "com.apple.quicktime.album");
        case MediaMetadataRetriever.METADATA_KEY_ARTIST: return text("\u00a9ART", "com.apple.quicktime.artist");
        case MediaMetadataRetriever.METADATA_KEY_AUTHOR: return text("\u00a9aut", "com.apple.quicktime.author");
        case MediaMetadataRetriever.METADATA_KEY_COMPOSER: return text("\u00a9wrt");
        case MediaMetadataRetriever.METADATA_KEY_WRITER: return text("\u00a9wrt");
        case MediaMetadataRetriever.METADATA_KEY_GENRE: return text("\u00a9gen", "com.apple.quicktime.genre");
        case MediaMetadataRetriever.METADATA_KEY_TITLE: return text("\u00a9nam", "com.apple.quicktime.title");
        case MediaMetadataRetriever.METADATA_KEY_YEAR: return text("\u00a9day", "com.apple.quicktime.year");
        case MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST: return text("aART");
        case MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER: return pair("disk");
        case MediaMetadataRetriever.METADATA_KEY_DATE: // seconds since 1904
            return DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss.000'Z'").withZone(ZoneOffset.UTC).format(Instant.ofEpochSecond(file.created - 2082844800L));
        case MediaMetadataRetriever.METADATA_KEY_DURATION: return "" + file.duration / 1000;
        case MediaMetadataRetriever.METADATA_KEY_NUM_TRACKS: return "" + file.tracks.size();
        case MediaMetadataRetriever.METADATA_KEY_MIMETYPE: return video != null ? "video/mp4" : "audio/mp4";
        case MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO: return sound != null ? "yes" : null;
        case MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO: return video != null ? "yes" : null;
        case MediaMetadataRetriever.METADATA_KEY_BITRATE: return size <= 0 || file.duration <= 0 ? null : "" + (long) (size * 8e6 / file.duration);
        case MediaMetadataRetriever.METADATA_KEY_LOCATION: return file.place;
        case MediaMetadataRetriever.METADATA_KEY_SAMPLERATE: return sound == null ? null : number(sound, "sample-rate");
        }
        if (video == null) return null;
        switch (key) {
        case MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH: return "" + video.width;
        case MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT: return "" + video.height;
        case MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION: return "" + video.turned;
        case MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT: return "" + video.count;
        case MediaMetadataRetriever.METADATA_KEY_COLOR_STANDARD: return number(video, "color-standard");
        case MediaMetadataRetriever.METADATA_KEY_COLOR_TRANSFER: return number(video, "color-transfer");
        case MediaMetadataRetriever.METADATA_KEY_COLOR_RANGE: return number(video, "color-range");
        case 40: return video.mime; // METADATA_KEY_VIDEO_CODEC_MIME_TYPE
        }
        return null;
    }

    private static String number(Mp4.Track track, String key) {
        Object value = track.format.get(key);
        return value == null ? null : value.toString();
    }
    private String text(String... names) {
        for (String name : names) if (file.tags.get(name) != null) return new String(file.tags.get(name), StandardCharsets.UTF_8);
        return null;
    }
    /** "3/12", from two bytes of nothing, and two for each number. */
    private String pair(String name) {
        byte[] b = file.tags.get(name);
        return b == null || b.length < 6 ? null : ((b[2] & 255) << 8 | b[3] & 255) + "/" + ((b[4] & 255) << 8 | b[5] & 255);
    }

    static byte[] getEmbeddedPicture(MediaMetadataRetriever app, int type) {
        Retriever it = of(app);
        synchronized (it) { return it.file == null || it.file.tags.get("covr") == null ? null : it.file.tags.get("covr").clone(); }
    }

    // Pictures

    static Bitmap _getFrameAtTime(MediaMetadataRetriever app, long time, int option, int width, int height, MediaMetadataRetriever.BitmapParams wish) {
        Retriever it = of(app);
        synchronized (it) {
            Mp4.Track video = it.track(true);
            if (video == null || video.count == 0) return null;
            int sample;
            if (time < 0) sample = telling(video);
            else if (option == MediaMetadataRetriever.OPTION_CLOSEST) sample = closest(video, time);
            else sample = video.seek(time, option);
            if (sample >= video.count) return null;
            List<Bitmap> found = it.pictures(video, new int[] {sample}, width, height, wish);
            return found.isEmpty() ? null : found.get(0);
        }
    }
    static List<Bitmap> _getFrameAtIndex(MediaMetadataRetriever app, int first, int n, MediaMetadataRetriever.BitmapParams wish) {
        Retriever it = of(app);
        synchronized (it) {
            Mp4.Track video = it.track(true);
            if (video == null || first < 0 || n < 1 || first > video.count - n) throw new IllegalStateException("No frames from retriever");
            Integer[] order = new Integer[video.count];
            for (int i = 0; i < order.length; i++) order[i] = i;
            Arrays.sort(order, (a, b) -> Long.compare(video.times[a], video.times[b]));
            int[] samples = new int[n];
            for (int i = 0; i < n; i++) samples[i] = order[first + i];
            List<Bitmap> found = it.pictures(video, samples, 0, 0, wish);
            if (found.size() < n) throw new IllegalStateException("Error retrieving frames");
            return found;
        }
    }
    // These two are for HEIF pictures, which have no tracks
    static Bitmap _getImageAtIndex(MediaMetadataRetriever app, int index, MediaMetadataRetriever.BitmapParams wish) { return null; }
    static Bitmap getThumbnailImageAtIndex(MediaMetadataRetriever app, int index, MediaMetadataRetriever.BitmapParams wish, int size, int most) { return null; }

    /** The picture for a file in a list: the largest of the first key pictures, as Android does, so that it is seldom a black one. */
    private static int telling(Mp4.Track video) {
        int best = 0, seen = 0;
        for (int i = 0; i < video.count && seen < 20; i++) {
            if (!video.keys[i]) continue;
            if (seen++ == 0 || video.sizes[i] > video.sizes[best]) best = i;
        }
        return best;
    }
    private static int closest(Mp4.Track video, long time) {
        int best = 0;
        for (int i = 1; i < video.count; i++) if (Math.abs(video.time(i) - time) < Math.abs(video.time(best) - time)) best = i;
        return best;
    }

    /** Samples that belong together are decoded in one go. */
    private List<Bitmap> pictures(Mp4.Track video, int[] samples, int width, int height, MediaMetadataRetriever.BitmapParams wish) {
        Bitmap[] found = new Bitmap[samples.length];
        long decoder = Frames.openDecoder(video.mime.equals(MediaFormat.MIMETYPE_VIDEO_HEVC));
        try {
            if (decoder == 0 || !video.mime.equals(MediaFormat.MIMETYPE_VIDEO_HEVC) && !video.mime.equals(MediaFormat.MIMETYPE_VIDEO_AVC)) return List.of();
            long[] result = new long[4];
            for (String set : new String[] {"csd-0", "csd-1"}) {
                Object bytes = video.format.get(set);
                if (!(bytes instanceof ByteBuffer)) continue;
                ByteBuffer from = ((ByteBuffer) bytes).duplicate(), direct = ByteBuffer.allocateDirect(from.remaining());
                direct.put(from);
                Frames.decode(decoder, direct, 0, direct.capacity(), result);
            }
            ByteBuffer bytes = ByteBuffer.allocateDirect(video.largest * 2 + 64);
            int next = 0, last = Arrays.stream(samples).max().getAsInt();
            for (int i = Arrays.stream(samples).min().getAsInt(); i > 0; i--) {
                if (!video.keys[i]) continue;
                next = i;
                break;
            }
            for (; next <= last; next++) {
                Frames.decode(decoder, bytes, 0, file.read(video, next, bytes, 0), result);
                long picture = result[Frames.PICTURE];
                if (picture == 0) continue;
                try {
                    for (int i = 0; i < samples.length; i++) if (samples[i] == next) found[i] = paint(video, picture, width, height, wish);
                } finally {
                    Frames.drop(picture);
                }
            }
        } catch (IOException | IllegalArgumentException e) {
            Bridge.log("could not read a picture of a video", e);
        } finally {
            if (decoder != 0) Frames.closeDecoder(decoder);
        }
        List<Bitmap> all = new ArrayList<>();
        for (Bitmap each : found) if (each != null) all.add(each);
        return all;
    }

    /** The order in the memory of a Bitmap is the graphics library's choice. */
    private static boolean blueFirst() {
        ByteBuffer one = ByteBuffer.allocateDirect(4);
        Bitmap.createBitmap(new int[] {0xff0000ff}, 1, 1, Bitmap.Config.ARGB_8888).copyPixelsToBuffer(one);
        return one.get(0) != 0;
    }

    private static Bitmap paint(Mp4.Track video, long picture, int width, int height, MediaMetadataRetriever.BitmapParams wish) {
        int[] about = new int[Frames.ABOUT];
        Frames.describe(picture, about);
        boolean lies = video.turned % 180 != 0;
        int w = about[lies ? 1 : 0], h = about[lies ? 0 : 1];
        if (width > 0 && height > 0) { // it keeps its shape in there
            float by = Math.min((float) width / w, (float) height / h);
            w = Math.max(1, Math.round(w * by));
            h = Math.max(1, Math.round(h * by));
        }
        ByteBuffer pixels = ByteBuffer.allocateDirect(w * h * 4);
        Frames.draw(picture, pixels, w, h, Decoder.matrix(Decoder.standard(about, video.format)), video.turned, blueFirst());
        Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        bitmap.setHasAlpha(false);
        bitmap.copyPixelsFromBuffer(pixels);
        Bitmap.Config config = wish == null ? Bitmap.Config.ARGB_8888 : wish.getPreferredConfig();
        if (config == Bitmap.Config.RGB_565) bitmap = bitmap.copy(config, true); // the other kinds are a wish only
        if (wish != null) Hidden.set(MediaMetadataRetriever.BitmapParams.class, "outActualConfig", wish, bitmap.getConfig());
        return bitmap;
    }
}
