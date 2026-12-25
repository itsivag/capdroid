package dev.apkbox.videotest;

import static dev.apkbox.videotest.Main.*;

import android.graphics.*;
import android.media.*;
import android.media.MediaCodecInfo.CodecCapabilities;
import android.os.*;
import android.view.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.*;

/** MediaCodec and MediaCodecList. */
public class Codec implements Main.Group {
    Main app;

    interface Sees { boolean picture(MediaCodec codec, int index, MediaCodec.BufferInfo info, int n) throws Exception; }
    /** Decodes to the end. `sees` gets each picture, and releases it if it returns true. Returns how many there were. */
    static int decode(MediaCodec codec, MediaExtractor x, Sees sees) throws Exception {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        boolean fed = false;
        long last = -1, quiet = System.nanoTime();
        for (int n = 0;;) {
            must(System.nanoTime() - quiet < 5_000_000_000L, "the codec says nothing after " + n + " pictures");
            int in = fed ? -1 : codec.dequeueInputBuffer(0);
            if (in >= 0) {
                int size = x.readSampleData(codec.getInputBuffer(in), 0);
                fed = size < 0;
                codec.queueInputBuffer(in, 0, Math.max(size, 0), fed ? 0 : x.getSampleTime(), fed ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                if (!fed) x.advance();
            }
            int out = codec.dequeueOutputBuffer(info, 2000);
            if (out < 0) continue;
            quiet = System.nanoTime();
            if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                codec.releaseOutputBuffer(out, false);
                return n;
            }
            must(info.presentationTimeUs > last, "time " + info.presentationTimeUs + " after " + last);
            last = info.presentationTimeUs;
            if (sees.picture(codec, out, info, n++)) codec.releaseOutputBuffer(out, false);
        }
    }
    static MediaCodec start(MediaExtractor x, Surface to, int color) throws Exception {
        MediaFormat format = format(x);
        if (color != 0) format.setInteger(MediaFormat.KEY_COLOR_FORMAT, color);
        MediaCodec codec = MediaCodec.createDecoderByType(format.getString("mime"));
        codec.configure(format, to, null, 0);
        codec.start();
        return codec;
    }

    /** The number of a picture in memory, whose colours have to be what the matrix makes of the test's. */
    static int look(Image image, int fps, boolean old, boolean full) {
        Rect crop = image.getCropRect();
        int w = crop.width(), h = crop.height(), id = 0;
        for (int i = 0; i < 8; i++) id = id << 1 | (at(image, 0, (int) (w * (0.15 + 0.1 * i)), h / 2) > 128 ? 1 : 0);
        double kr = old ? 0.299 : 0.2126, kb = old ? 0.114 : 0.0722;
        int[][] corners = {{w / 8, h / 8}, {w * 7 / 8, h / 8}, {w * 7 / 8, h * 7 / 8}, {w / 8, h * 7 / 8}};
        for (int i = 0; i < 4; i++) {
            int c = COLORS[(i + id / fps) % 4];
            double r = Color.red(c) / 255.0, g = Color.green(c) / 255.0, b = Color.blue(c) / 255.0, y = kr * r + (1 - kr - kb) * g + kb * b, u = (b - y) / 2 / (1 - kb), v = (r - y) / 2 / (1 - kr);
            double[] wanted = full ? new double[] {y * 255, 128 + u * 255, 128 + v * 255} : new double[] {16 + y * 219, 128 + u * 224, 128 + v * 224};
            for (int p = 0; p < 3; p++) {
                int is = at(image, p, corners[i][0], corners[i][1]);
                must(Math.abs(is - wanted[p]) <= 3, "in picture " + id + ", corner " + i + ", plane " + p + " is " + is + ", not " + wanted[p]);
            }
        }
        return id;
    }
    static int at(Image image, int plane, int x, int y) {
        Image.Plane p = image.getPlanes()[plane];
        if (plane > 0) { x /= 2; y /= 2; }
        return p.getBuffer().get(y * p.getRowStride() + x * p.getPixelStride()) & 255;
    }

    @Override public void all(Main app) throws Exception {
        this.app = app;
        check("the list of codecs", this::list);
        for (String[] each : new String[][] {{"a.mp4", "30"}, {"old.mp4", "30"}, {"full.mp4", "30"}, {"hevc.mp4", "30"}, {"base.mp4", "30"}, {"odd.mp4", "25"}}) {
            check("into memory, " + each[0], () -> {
                MediaExtractor x = open(each[0], "video/");
                int fps = Integer.parseInt(each[1]), wanted = (int) (x.getTrackFormat(x.getSampleTrackIndex()).getLong("durationUs") * fps / 999_000);
                MediaCodec codec = start(x, null, CodecCapabilities.COLOR_FormatYUV420Flexible);
                int n = decode(codec, x, (c, index, info, i) -> {
                    Image image = c.getOutputImage(index);
                    same(look(image, fps, each[0].startsWith("old"), each[0].startsWith("full")), i & 255, "picture " + i);
                    must(Math.abs(info.presentationTimeUs - i * 1_000_000L / fps) < 50, "picture " + i + " at " + info.presentationTimeUs);
                    MediaFormat f = c.getOutputFormat(index);
                    same(info.size, f.getInteger("stride") * f.getInteger("slice-height") * 3 / 2, "size");
                    return true;
                });
                same(n, wanted, "number of pictures");
                MediaFormat f = codec.getOutputFormat();
                codec.release();
                return n + " pictures, " + f.getInteger("width") + "x" + f.getInteger("height") + ", standard " + f.getInteger("color-standard") + ", range " + f.getInteger("color-range");
            });
        }
        check("into a TextureView", () -> timed(new TextureView(app), "a.mp4", 0, 30));
        check("into a SurfaceView", () -> timed(new SurfaceView(app), "a.mp4", 0, 30));
        check("H.265 into a SurfaceView", () -> timed(new SurfaceView(app), "hevc.mp4", 0, 30));
        check("BT.601 into a TextureView", () -> timed(new TextureView(app), "old.mp4", 0, 30));
        check("full range into a TextureView", () -> timed(new TextureView(app), "full.mp4", 0, 30));
        check("turned by 90 into a TextureView", () -> timed(new TextureView(app), "turned.mp4", 90, 30));
        check("turned by 90 into a SurfaceView", () -> timed(new SurfaceView(app), "turned.mp4", 90, 30));
        check("callbacks", this::callbacks);
        check("flush and seek", this::seek);
        check("another size on the way", this::size);
        check("another surface on the way", this::move);
        check("into an ImageReader for YUV", this::reader);
        check("mistakes of an app", this::mistakes);
        check("damaged pictures", this::damaged);
        check("a surface that goes away", this::gone);
    }

    private String list() throws Exception {
        MediaCodecList list = new MediaCodecList(MediaCodecList.ALL_CODECS);
        int found = 0;
        for (MediaCodecInfo each : list.getCodecInfos()) {
            for (String type : each.getSupportedTypes()) {
                if (!type.startsWith("video/")) continue;
                must(!each.isEncoder(), "an encoder: " + each.getName());
                found++;
                CodecCapabilities can = each.getCapabilitiesForType(type);
                must(can.getVideoCapabilities().areSizeAndRateSupported(1920, 1080, 60), type + " 1080p60");
                must(can.colorFormats.length > 1 && can.profileLevels.length > 0, "nothing about " + type);
                MediaCodec codec = MediaCodec.createByCodecName(each.getName());
                same(codec.getName(), each.getName(), "name");
                must(codec.getCodecInfo().isHardwareAccelerated(), "hardware");
                codec.release();
            }
        }
        same(found, 2, "number of video decoders");
        must(list.findDecoderForFormat(MediaFormat.createVideoFormat("video/avc", 1920, 1080)) != null, "none for H.264");
        must(list.findDecoderForFormat(MediaFormat.createVideoFormat("video/hevc", 1920, 1080)) != null, "none for H.265");
        must(list.findDecoderForFormat(MediaFormat.createVideoFormat("video/x-vnd.on2.vp9", 1920, 1080)) == null, "one for VP9");
        must(list.findDecoderForFormat(MediaFormat.createAudioFormat("audio/mp4a-latm", 44100, 2)) != null, "none for AAC");
        must(list.findEncoderForFormat(MediaFormat.createVideoFormat("video/avc", 1280, 720)) == null, "an encoder");
        try {
            MediaCodec.createDecoderByType("video/x-vnd.on2.vp9").release();
            must(false, "VP9 can be made");
        } catch (IOException | IllegalArgumentException e) { }
        return null;
    }

    /** Asks for three pictures far apart at a given time each, and looks shortly before and after it. */
    private String timed(View view, String file, int turned, int fps) throws Exception {
        app.put(view, turned == 90 ? 270 : 480, turned == 90 ? 480 : 270);
        Surface surface = view instanceof TextureView ? new Surface(((TextureView) view).getSurfaceTexture()) : ((SurfaceView) view).getHolder().getSurface();
        MediaExtractor x = open(file, "video/");
        MediaCodec codec = start(x, surface, 0);
        List<Long> late = Collections.synchronizedList(new ArrayList<>());
        Map<Long, Long> wanted = new ConcurrentHashMap<>();
        HandlerThread thread = new HandlerThread("rendered");
        thread.start();
        codec.setOnFrameRenderedListener((c, time, nano) -> { if (wanted.containsKey(time)) late.add(nano - wanted.get(time)); }, new Handler(thread.getLooper()));
        int[] before = {-1};
        int all = (int) (format(x).getLong("durationUs") * fps / 999_000);
        int n = decode(codec, x, (c, index, info, i) -> {
            if (i != 4 && i != 34 && i != all - 11) return true;
            long at = System.nanoTime() + 400_000_000;
            wanted.put(info.presentationTimeUs, at);
            c.releaseOutputBuffer(index, at);
            Thread.sleep(150);
            if (before[0] >= 0) same(Main.look(app.see(view), turned, fps), before[0], "before its time, the picture");
            Thread.sleep(Math.max(0, (at - System.nanoTime()) / 1_000_000) + 120);
            same(Main.look(app.see(view), turned, fps), i, "after its time, the picture");
            before[0] = i;
            return false;
        });
        same(n, all, "number of pictures");
        codec.release();
        thread.quitSafely();
        thread.join();
        same(late.size(), 3, "number of pictures that were reported");
        long most = 0;
        for (long each : late) most = Math.max(most, Math.abs(each));
        must(most < 60_000_000, "wrong by " + most / 1000 + " us");
        return "at most " + most / 1000 + " us off";
    }

    /** With callbacks, as most apps do it now, and an end of the stream that comes with nothing. */
    private String callbacks() throws Exception {
        MediaExtractor x = open("a.mp4", "video/");
        MediaCodec codec = MediaCodec.createDecoderByType("video/avc");
        HandlerThread thread = new HandlerThread("codec");
        thread.start();
        BlockingQueue<String> end = new LinkedBlockingQueue<>();
        List<Long> times = new ArrayList<>();
        int[] formats = {0};
        codec.setCallback(new MediaCodec.Callback() {
            boolean over;
            @Override public void onInputBufferAvailable(MediaCodec c, int index) {
                if (over) return;
                int size = x.readSampleData(c.getInputBuffer(index), 0);
                over = size < 0;
                c.queueInputBuffer(index, 0, Math.max(0, size), over ? 0 : x.getSampleTime(), over ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                x.advance();
            }
            @Override public void onOutputBufferAvailable(MediaCodec c, int index, MediaCodec.BufferInfo info) {
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) end.add("end");
                else {
                    try { same(look(c.getOutputImage(index), 30, false, false), times.size(), "picture"); } catch (AssertionError e) { end.add(e.getMessage()); }
                    times.add(info.presentationTimeUs);
                }
                c.releaseOutputBuffer(index, false);
            }
            @Override public void onError(MediaCodec c, MediaCodec.CodecException e) { end.add("" + e); }
            @Override public void onOutputFormatChanged(MediaCodec c, MediaFormat format) { formats[0]++; }
        }, new Handler(thread.getLooper()));
        MediaFormat format = format(x);
        codec.configure(format, null, null, 0);
        codec.start();
        same(end.poll(10, TimeUnit.SECONDS), "end", "what came");
        same(times.size(), 90, "number of pictures");
        same(formats[0], 1, "number of formats");
        try {
            codec.dequeueInputBuffer(0);
            must(false, "dequeueInputBuffer works along with callbacks");
        } catch (IllegalStateException e) { }
        // flush() stops everything until start()
        codec.flush();
        times.clear();
        x.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        Thread.sleep(100);
        same(times.size(), 0, "after flush(), number of pictures");
        codec.release();
        thread.quitSafely();
        return null;
    }

    private String seek() throws Exception {
        MediaExtractor x = open("a.mp4", "video/");
        MediaCodec codec = start(x, null, 0);
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        for (long to : new long[] {2_200_000, 0, 1_100_000}) {
            for (int seen = 0; seen < 12;) {
                int in = codec.dequeueInputBuffer(0);
                if (in >= 0) {
                    int size = x.readSampleData(codec.getInputBuffer(in), 0);
                    if (size < 0) codec.queueInputBuffer(in, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    else codec.queueInputBuffer(in, 0, size, x.getSampleTime(), 0);
                    x.advance();
                }
                int out = codec.dequeueOutputBuffer(info, 5000);
                if (out < 0) continue;
                seen++;
                codec.releaseOutputBuffer(out, false);
            }
            x.seekTo(to, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            codec.flush();
            int key = Math.round(x.getSampleTime() * 30 / 1e6f); // about one each second
            must(x.getSampleFlags() == MediaExtractor.SAMPLE_FLAG_SYNC && x.getSampleTime() <= to && x.getSampleTime() > to - 1_100_000, "sought to " + x.getSampleTime());
            int n = decode(codec, x, (c, index, i, k) -> {
                if (k < 40) same(look(c.getOutputImage(index), 30, false, false), key + k, "after seeking, the picture");
                return true;
            });
            same(n, 90 - key, "number of pictures after seeking to " + key);
            x.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC); // after the end, too, flush() makes it go on
            codec.flush();
        }
        codec.release();
        return null;
    }

    private String size() throws Exception {
        MediaExtractor one = open("a.mp4", "video/"), two = open("small.mp4", "video/");
        MediaFormat second = format(two);
        MediaCodec codec = start(one, null, 0);
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        List<String> sizes = new ArrayList<>();
        int[] n = {0, 0};
        MediaExtractor x = one;
        boolean sets = false, over = false;
        for (long until = System.nanoTime() + 10_000_000_000L; ; ) {
            must(System.nanoTime() < until, "nothing more after " + Arrays.toString(n));
            int in = over ? -1 : codec.dequeueInputBuffer(0);
            if (in >= 0) {
                ByteBuffer to = codec.getInputBuffer(in);
                int size;
                if (sets) { // in the stream, before the first picture of the other size
                    to.put(second.getByteBuffer("csd-0")).put(second.getByteBuffer("csd-1"));
                    int at = to.position();
                    size = at + x.readSampleData(to, at);
                    sets = false;
                } else size = x.readSampleData(to, 0);
                if (size < 0 && x == one) {
                    x = two;
                    sets = true;
                    codec.queueInputBuffer(in, 0, 0, 0, 0); // an empty one does no harm
                    continue;
                }
                over = size < 0;
                codec.queueInputBuffer(in, 0, Math.max(0, size), over ? 0 : x.getSampleTime() + (x == two ? 3_000_000 : 0), over ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                x.advance();
            }
            int out = codec.dequeueOutputBuffer(info, 2000);
            if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) sizes.add(codec.getOutputFormat().getInteger("width") + "x" + codec.getOutputFormat().getInteger("height"));
            if (out < 0) continue;
            boolean end = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
            if (!end) {
                int which = info.presentationTimeUs >= 3_000_000 ? 1 : 0;
                same(look(codec.getOutputImage(out), 30, false, false), n[which]++, "picture");
                same(sizes.size(), which + 1, "number of formats so far");
            }
            codec.releaseOutputBuffer(out, false);
            if (end) break;
        }
        same(sizes.toString(), "[640x360, 320x240]", "sizes");
        same(Arrays.toString(n), "[90, 30]", "numbers of pictures");
        codec.release();
        return null;
    }

    private String move() throws Exception {
        TextureView first = app.put(new TextureView(app), 480, 270);
        SurfaceTexture other = new SurfaceTexture(false);
        other.setDefaultBufferSize(64, 64);
        MediaExtractor x = open("a.mp4", "video/");
        MediaCodec codec = start(x, new Surface(other), 0);
        decode(codec, x, (c, index, info, i) -> {
            if (i == 20) c.setOutputSurface(new Surface(first.getSurfaceTexture()));
            if (i != 25) return true;
            c.releaseOutputBuffer(index, true);
            Thread.sleep(200);
            same(Main.look(app.see(first), 0, 30), 25, "picture");
            return false;
        });
        codec.release();
        return null;
    }

    private String reader() throws Exception {
        ImageReader reader = ImageReader.newInstance(640, 360, ImageFormat.YUV_420_888, 3);
        HandlerThread thread = new HandlerThread("images");
        thread.start();
        BlockingQueue<Integer> numbers = new LinkedBlockingQueue<>();
        List<Long> times = Collections.synchronizedList(new ArrayList<>());
        reader.setOnImageAvailableListener(r -> {
            try (Image image = r.acquireNextImage()) {
                if (image == null) return;
                times.add(image.getTimestamp());
                numbers.add(look(image, 30, false, false));
            } catch (AssertionError e) {
                android.util.Log.i("VIDEOTEST", "FAIL a picture in the reader: " + e);
            }
        }, new Handler(thread.getLooper()));
        MediaExtractor x = open("a.mp4", "video/");
        MediaCodec codec = start(x, reader.getSurface(), 0);
        decode(codec, x, (c, index, info, i) -> {
            c.releaseOutputBuffer(index, true);
            return false;
        });
        for (int i = 0; i < 90; i++) same(numbers.poll(2, TimeUnit.SECONDS), i, "picture");
        must(Math.abs(times.get(45) - 1_500_000_000L) < 100_000, "time is " + times.get(45));
        codec.release();
        reader.close();
        thread.quitSafely();
        return null;
    }

    private static void refuses(Class<? extends Exception> with, Main.Check what, String name) throws Exception {
        try {
            what.run();
        } catch (Exception e) {
            must(with.isInstance(e), name + ": " + e);
            return;
        }
        must(false, name + " is not refused");
    }
    private String mistakes() throws Exception {
        MediaCodec codec = MediaCodec.createDecoderByType("video/avc");
        refuses(IllegalStateException.class, () -> "" + codec.dequeueInputBuffer(0), "a buffer before start()");
        refuses(IllegalStateException.class, () -> { codec.start(); return null; }, "start() before configure()");
        refuses(IllegalArgumentException.class, () -> { MediaFormat f = new MediaFormat(); f.setString("mime", "video/avc"); codec.configure(f, null, null, 0); return null; }, "no size");
        MediaCodec again = MediaCodec.createDecoderByType("video/avc");
        again.configure(MediaFormat.createVideoFormat("video/avc", 640, 360), null, null, 0);
        again.start();
        int in = again.dequeueInputBuffer(100_000);
        again.queueInputBuffer(in, 0, 0, 0, 0);
        refuses(IllegalStateException.class, () -> { again.releaseOutputBuffer(99, false); return null; }, "a buffer that is not there");
        again.stop();
        refuses(IllegalStateException.class, () -> "" + again.dequeueOutputBuffer(new MediaCodec.BufferInfo(), 0), "a buffer after stop()");
        again.reset();
        again.release();
        again.release();
        refuses(IllegalStateException.class, () -> "" + again.dequeueInputBuffer(0), "a buffer after release()");
        codec.release();
        return null;
    }

    private String damaged() throws Exception {
        MediaExtractor x = open("a.mp4", "video/");
        MediaCodec codec = start(x, null, 0);
        Random random = new Random(1);
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        int seen = 0;
        boolean over = false;
        try {
            for (long until = System.nanoTime() + 8_000_000_000L; System.nanoTime() < until; ) {
                int in = over ? -1 : codec.dequeueInputBuffer(0);
                if (in >= 0) {
                    ByteBuffer to = codec.getInputBuffer(in);
                    int size = x.readSampleData(to, 0);
                    for (int i = 0; size > 0 && i < 5 && x.getSampleTime() > 300_000; i++) to.put(random.nextInt(size), (byte) random.nextInt());
                    over = size < 0;
                    codec.queueInputBuffer(in, 0, Math.max(0, size), over ? 0 : x.getSampleTime(), over ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                    x.advance();
                }
                int out = codec.dequeueOutputBuffer(info, 2000);
                if (out < 0) continue;
                seen++;
                codec.releaseOutputBuffer(out, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
            }
        } catch (MediaCodec.CodecException e) { } // may be, too
        codec.release();
        must(seen >= 9, "only " + seen + " pictures");
        return seen + " came through";
    }

    private String gone() throws Exception {
        TextureView view = app.put(new TextureView(app), 480, 270);
        Surface surface = new Surface(view.getSurfaceTexture());
        MediaExtractor x = open("a.mp4", "video/");
        MediaCodec codec = start(x, surface, 0);
        try {
            decode(codec, x, (c, index, info, i) -> {
                if (i == 30) app.onMain(() -> { app.root.removeAllViews(); return null; });
                if (i == 40) surface.release();
                c.releaseOutputBuffer(index, true);
                return false;
            });
        } catch (IllegalStateException e) { }
        codec.release();
        refuses(IllegalArgumentException.class, () -> { MediaCodec c = MediaCodec.createDecoderByType("video/avc"); try { c.configure(format(open("a.mp4", "video/")), surface, null, 0); } finally { c.release(); } return null; }, "a released surface");
        return null;
    }
}
