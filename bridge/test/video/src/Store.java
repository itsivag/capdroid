package dev.apkbox.videotest;

import static dev.apkbox.videotest.Main.*;

import android.graphics.*;
import android.media.*;
import android.media.MediaCodecInfo.CodecCapabilities;
import android.os.CancellationSignal;
import android.util.Size;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;

/** MediaExtractor, MediaMetadataRetriever and ThumbnailUtils. */
public class Store implements Main.Group {
    private interface Opens { void open(MediaExtractor x) throws Exception; }

    /** Reads all of a.mp4, however it comes, and compares it with what the file says. */
    private static String read(Opens from, boolean sound) throws Exception {
        MediaExtractor x = new MediaExtractor();
        from.open(x);
        same(x.getTrackCount(), sound ? 2 : 1, "number of tracks");
        int video = -1, audio = -1;
        for (int i = 0; i < x.getTrackCount(); i++) {
            MediaFormat f = x.getTrackFormat(i);
            if (f.getString("mime").equals("video/avc")) {
                video = i;
                same(f.getInteger("width") + "x" + f.getInteger("height"), "640x360", "size");
                must(Math.abs(f.getLong("durationUs") - 3_000_000) < 40_000, "duration " + f.getLong("durationUs"));
                must(Math.abs(f.getInteger("frame-rate") - 30) <= 1, "frame rate " + f.getInteger("frame-rate"));
                ByteBuffer set = f.getByteBuffer("csd-0");
                same(set.getInt(set.position()) + " " + (set.get(set.position() + 4) & 31), "1 7", "csd-0");
            } else {
                audio = i;
                same(f.getString("mime"), "audio/mp4a-latm", "type");
                same(f.getInteger("sample-rate") + " " + f.getInteger("channel-count"), "44100 2", "sound");
                must(f.getByteBuffer("csd-0").remaining() >= 2, "csd-0 of the sound");
            }
            x.selectTrack(i);
        }
        ByteBuffer to = ByteBuffer.allocateDirect(1 << 20);
        TreeSet<Long> times = new TreeSet<>();
        int pictures = 0, keys = 0;
        long last = -1, end = 0;
        do {
            int track = x.getSampleTrackIndex(), n = x.readSampleData(to, 0);
            must(n > 0, "a sample of " + n);
            if (track == video) {
                pictures++;
                times.add(x.getSampleTime());
                if ((x.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0) keys++;
                same(to.getInt(0), 1, "start code");
            } else {
                must(x.getSampleTime() >= last, "sound going back");
                last = x.getSampleTime();
                end = last;
            }
        } while (x.advance());
        same(x.readSampleData(to, 0) + " " + x.getSampleTime() + " " + x.getSampleTrackIndex(), "-1 -1 -1", "after the end");
        same(pictures, 90, "number of pictures");
        same(times.size(), 90, "number of times");
        same(times.first(), 0L, "first time");
        must(Math.abs(times.last() - 2_966_666) < 50, "last time " + times.last());
        must(keys >= 3 && keys <= 5, keys + " key pictures");
        if (sound) must(end > 2_900_000 && end < 3_100_000, "the sound ends at " + end);
        x.release();
        return null;
    }

    private static MediaDataSource memory(String file) throws IOException {
        byte[] all = java.nio.file.Files.readAllBytes(new File(dir + file).toPath());
        return new MediaDataSource() {
            @Override public int readAt(long at, byte[] to, int from, int n) {
                if (at >= all.length) return -1;
                n = (int) Math.min(n, all.length - at);
                System.arraycopy(all, (int) at, to, from, n);
                return n;
            }
            @Override public long getSize() { return all.length; }
            @Override public void close() { }
        };
    }
    private static String refused(String file) throws Exception {
        MediaExtractor x = new MediaExtractor();
        try {
            x.setDataSource(dir + file);
            must(false, "the extractor takes " + file);
        } catch (IOException e) { } finally { x.release(); }
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(dir + file);
            must(false, "the retriever takes " + file);
        } catch (RuntimeException e) { } finally { r.release(); }
        return null;
    }

    @Override public void all(Main app) throws Exception {
        String server = app.getIntent().getStringExtra("server");
        check("a file by its path", () -> read(x -> x.setDataSource(dir + "a.mp4"), true));
        check("a file by its address", () -> read(x -> x.setDataSource(app, android.net.Uri.fromFile(new File(dir + "a.mp4")), null), true));
        check("part of an open file", () -> read(x -> {
            File joined = new File(app.getCacheDir(), "joined");
            try (FileOutputStream out = new FileOutputStream(joined)) {
                out.write(new byte[777]);
                java.nio.file.Files.copy(new File(dir + "a.mp4").toPath(), out);
                out.write(new byte[99]);
            }
            try (FileInputStream in = new FileInputStream(joined)) { x.setDataSource(in.getFD(), 777, new File(dir + "a.mp4").length()); }
        }, true));
        check("a source of the app's", () -> read(x -> x.setDataSource(memory("a.mp4")), true));
        check("fragments", () -> read(x -> x.setDataSource(dir + "fragments.mp4"), false));
        check("from a server", () -> read(x -> x.setDataSource(server + "a.mp4", null), true));
        check("from a server without ranges", () -> read(x -> x.setDataSource(server + "plain/a.mp4", null), true));
        check("seeking", () -> {
            MediaExtractor x = open("a.mp4", "video/");
            x.seekTo(1_500_000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            long before = x.getSampleTime();
            x.seekTo(1_500_000, MediaExtractor.SEEK_TO_NEXT_SYNC);
            long after = x.getSampleTime();
            must(before <= 1_500_000 && before > 800_000 && after > 1_500_000 && after < 2_100_000, before + " and " + after);
            x.seekTo(after - 10_000, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
            same(x.getSampleTime(), after, "the closest");
            x.unselectTrack(x.getSampleTrackIndex());
            same(x.getSampleTrackIndex(), -1, "without a track, the next");
            x.release();
            return before + ", " + after;
        });
        check("sound of a video", () -> {
            MediaExtractor x = open("a.mp4", "audio/");
            MediaCodec codec = Codec.start(x, null, 0);
            int[] loud = new int[30]; // in each tenth of a second
            double[] first = {-1};
            Codec.decode(codec, x, (c, index, info, i) -> {
                java.nio.ShortBuffer pcm = c.getOutputBuffer(index).order(java.nio.ByteOrder.nativeOrder()).asShortBuffer();
                for (int k = 0; k < info.size / 4; k++) {
                    double at = info.presentationTimeUs / 1e6 + k / 44100.0;
                    if (Math.abs(pcm.get(2 * k)) > 3000 && at >= 0 && at < 3) {
                        loud[(int) (at * 10)]++;
                        if (at > 0.5 && first[0] < 0) first[0] = at;
                    }
                }
                return true;
            });
            codec.release();
            for (int i = 0; i < 30; i++) must(i % 10 == 0 ? loud[i] > 2500 : loud[i] < 300, "in tenth " + i + ", " + loud[i] + " are loud");
            must(Math.abs(first[0] - 1) < 0.005, "the second tone is at " + first[0]);
            return "the second tone at " + first[0] + " s";
        });
        for (String file : new String[] {"cut.mp4", "nonsense.mp4", "text.mp4"}) check("no video, " + file, () -> refused(file));

        check("what is said about a file", () -> {
            try (MediaMetadataRetriever r = new MediaMetadataRetriever()) {
                r.setDataSource(dir + "turned.mp4");
                String[] wanted = {"video/mp4", "yes", "yes", "640", "360", "90", "90", "2", "44100"};
                int[] keys = {MediaMetadataRetriever.METADATA_KEY_MIMETYPE, MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO, MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO, MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH,
                    MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT, MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION, MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT, MediaMetadataRetriever.METADATA_KEY_NUM_TRACKS, MediaMetadataRetriever.METADATA_KEY_SAMPLERATE};
                for (int i = 0; i < keys.length; i++) same(r.extractMetadata(keys[i]), wanted[i], "key " + keys[i]);
                int duration = Integer.parseInt(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
                must(Math.abs(duration - 3000) < 40, "duration " + duration);
                String date = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE);
                must(date.matches("20\\d{6}T\\d{6}\\.000Z"), date);
                same(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE), null, "title");
                same(r.getEmbeddedPicture(), null, "picture");
                return date;
            }
        });
        for (String[] each : new String[][] {{"a.mp4", "0"}, {"turned.mp4", "90"}, {"hevc.mp4", "0"}, {"fragments.mp4", "0"}}) {
            check("pictures of " + each[0], () -> {
                int turned = Integer.parseInt(each[1]);
                try (MediaMetadataRetriever r = new MediaMetadataRetriever()) {
                    r.setDataSource(dir + each[0]);
                    for (int i : new int[] {0, 7, 44, 89}) same(look(r.getFrameAtTime(i * 1_000_000L / 30 + 1000, MediaMetadataRetriever.OPTION_CLOSEST), turned, 30), i, "closest picture");
                    int key = look(r.getFrameAtTime(1_500_000, MediaMetadataRetriever.OPTION_PREVIOUS_SYNC), turned, 30);
                    must(key > 25 && key <= 45, "key picture " + key);
                    Bitmap small = r.getScaledFrameAtTime(1_500_000, MediaMetadataRetriever.OPTION_CLOSEST, 200, 200);
                    same(small.getWidth() + "x" + small.getHeight(), turned == 90 ? "113x200" : "200x113", "size");
                    same(look(small, turned, 30), 45, "small picture");
                    same(look(r.getFrameAtIndex(33), turned, 30), 33, "picture by its number");
                    List<Bitmap> some = r.getFramesAtIndex(58, 4);
                    for (int i = 0; i < 4; i++) same(look(some.get(i), turned, 30), 58 + i, "one of several");
                    must(r.getFrameAtTime() != null, "none");
                }
                return null;
            });
        }
        check("ThumbnailUtils", () -> {
            Bitmap b = ThumbnailUtils.createVideoThumbnail(new File(dir + "turned.mp4"), new Size(96, 96), new CancellationSignal());
            look(b, 90, 30);
            must(ThumbnailUtils.createVideoThumbnail(dir + "a.mp4", android.provider.MediaStore.Images.Thumbnails.MINI_KIND) != null, "none in the old way");
            return b.getWidth() + "x" + b.getHeight();
        });
    }
}
