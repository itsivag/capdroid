package dev.apkbox.bridge;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.view.Surface;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.PriorityQueue;

/** Decodes H.264 and H.265 with the Mac's decoder, to a surface or into memory. */
final class Decoder extends Codec {
    static final int PLANAR = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar, SEMI = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar,
        FLEXIBLE = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible, SURFACE = MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface;
    private static final int CONFIG = MediaCodec.BUFFER_FLAG_CODEC_CONFIG, END = MediaCodec.BUFFER_FLAG_END_OF_STREAM, DECODE_ONLY = 32;

    private long decoder;
    private int color, size, turned;
    private boolean quick;
    private int[] last;
    private final long[] result = new long[4];
    /** Pictures come in the order in which they are made. This holds those that an earlier one may still follow. */
    private final PriorityQueue<Output> order = new PriorityQueue<>((a, b) -> Long.compare(a.time, b.time));
    private static final int EDGE = 8192;

    Decoder(MediaCodec app, String type) { super(app, type); }

    @Override void prepare(Map<String, Object> wish, Surface surface) {
        int w = number(wish, "width", 0), h = number(wish, "height", 0);
        if (w <= 0 || h <= 0) throw new IllegalArgumentException("no width or height");
        if (w > EDGE || h > EDGE) throw problem(-1010, "pictures of " + w + "x" + h + " are too large"); // ERROR_UNSUPPORTED
        color = surface != null ? SURFACE : number(wish, "color-format", FLEXIBLE);
        if (color == FLEXIBLE) color = SEMI;
        if (color != SURFACE && color != PLANAR && color != SEMI) {
            if (wish.containsKey("color-format") && color != SEMI) color = SEMI;
        }
        turned = ((number(wish, "rotation-degrees", 0) % 360) + 360) % 360;
        if (turned % 90 != 0) throw new IllegalArgumentException("rotation-degrees is " + turned);
        quick = number(wish, "low-latency", 0) != 0;
        // A picture is seldom larger than a quarter of its bytes in memory. ExoPlayer says how much it needs.
        size = Math.max(number(wish, "max-input-size", 0), Math.max(1 << 20, w * h * 3 / 4));
        size = Math.min(size, 64 << 20);
        inputFormat = new HashMap<>(wish);
        inputFormat.put("mime", type);
        inputFormat.put("max-input-size", size);
        last = null;
        outputFormat = describe(new int[] {w, h, 0, 0, 0, 0}, wish);
        painter = surface == null ? null : new Painter(this, surface, turned);
        decoder = Frames.openDecoder(type.equals(MediaFormat.MIMETYPE_VIDEO_HEVC));
        this.wish = wish;
        for (String set : new String[] {"csd-0", "csd-1", "csd-2"}) {
            Object bytes = wish.get(set);
            if (!(bytes instanceof ByteBuffer)) continue;
            ByteBuffer from = ((ByteBuffer) bytes).duplicate(), copy = ByteBuffer.allocateDirect(from.remaining());
            copy.put(from);
            decode(copy, 0, copy.capacity());
        }
    }

    @Override int inputSize() { return size; }

    @Override void close() {
        forget();
        if (decoder != 0) Frames.closeDecoder(decoder);
        decoder = 0;
    }

    @Override void forget() {
        for (Output each : order) drop(each);
        order.clear();
    }

    private int decode(ByteBuffer bytes, int offset, int size) {
        int e = Frames.decode(decoder, bytes, offset, size, result);
        // These say that this Mac cannot do it. Others are about one picture, which is left out, as Android's decoders do.
        if (e == -12906 || e == -12910 || e == -12911 || e == -12913) throw problem(-1010, "VideoToolbox says " + e);
        return e;
    }

    @Override void work(Input input) {
        int turn = this.turn;
        if (input.size > 0) {
            decode(input.bytes, input.offset, input.size);
            if (result[Frames.FRESH] != 0 && !drain(turn, 0)) return;
            if (result[Frames.PICTURE] != 0) {
                Output output = new Output();
                output.picture = result[Frames.PICTURE];
                output.time = input.time;
                if ((input.flags & DECODE_ONLY) != 0) drop(output);
                else order.add(output);
                if (!drain(turn, quick ? 0 : (int) result[Frames.REORDER])) return;
            }
        }
        if ((input.flags & END) != 0 && drain(turn, 0)) {
            Output output = new Output();
            output.time = input.time;
            output.flags = END;
            output.bytes = ByteBuffer.allocateDirect(0);
            give(output, turn);
        }
    }

    /** Gives out all but so many pictures. */
    private boolean drain(int turn, int stay) {
        while (order.size() > stay) {
            Output output = order.poll();
            output.about = new int[Frames.ABOUT];
            Frames.describe(output.picture, output.about);
            if (!Arrays.equals(output.about, last)) {
                last = output.about;
                change(describe(last, wish), turn);
            }
            int stride = output.about[0] + 1 & ~1, lines = output.about[1] + 1 & ~1;
            output.size = stride * lines * 3 / 2;
            if (color != SURFACE) {
                output.bytes = ByteBuffer.allocateDirect(output.size);
                Frames.copy(output.picture, output.bytes, stride, lines, color == PLANAR);
                Frames.drop(output.picture);
                output.picture = 0;
            }
            if (!give(output, turn)) return false;
        }
        return true;
    }

    private Map<String, Object> describe(int[] about, Map<String, Object> wish) {
        Map<String, Object> format = new HashMap<>();
        int w = about[0], h = about[1];
        format.put("mime", "video/raw");
        format.put("width", w);
        format.put("height", h);
        format.put("stride", w + 1 & ~1);
        format.put("slice-height", h + 1 & ~1);
        format.put("crop-left", 0);
        format.put("crop-top", 0);
        format.put("crop-right", w - 1);
        format.put("crop-bottom", h - 1);
        format.put("color-format", color);
        format.put("color-standard", standard(about, wish));
        format.put("color-range", about[Frames.FULL] != 0 ? MediaFormat.COLOR_RANGE_FULL : MediaFormat.COLOR_RANGE_LIMITED);
        int transfer = about[Frames.TRANSFER];
        format.put("color-transfer", transfer == 16 ? MediaFormat.COLOR_TRANSFER_ST2084 : transfer == 18 ? MediaFormat.COLOR_TRANSFER_HLG
            : transfer == 0 ? number(wish, "color-transfer", MediaFormat.COLOR_TRANSFER_SDR_VIDEO) : MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
        if (turned != 0) format.put("rotation-degrees", turned);
        for (String each : new String[] {"frame-rate", "sar-width", "sar-height"}) if (wish.containsKey(each)) format.put(each, wish.get(each));
        return format;
    }

    /** Where the stream does not say how its colours are meant, the file does, and otherwise Android goes by the size. */
    static int standard(int[] about, Map<String, Object> wish) {
        switch (about[Frames.MATRIX]) {
        case 1: return MediaFormat.COLOR_STANDARD_BT709;
        case 5: return MediaFormat.COLOR_STANDARD_BT601_PAL;
        case 6: return about[Frames.PRIMARIES] == 5 ? MediaFormat.COLOR_STANDARD_BT601_PAL : MediaFormat.COLOR_STANDARD_BT601_NTSC;
        case 9: case 10: return MediaFormat.COLOR_STANDARD_BT2020;
        }
        int said = number(wish, "color-standard", 0), w = Math.max(about[0], about[1]), h = Math.min(about[0], about[1]);
        if (said != 0) return said;
        return w >= 3840 ? MediaFormat.COLOR_STANDARD_BT2020 : w > 720 || h > 576 ? MediaFormat.COLOR_STANDARD_BT709
            : h > 480 ? MediaFormat.COLOR_STANDARD_BT601_PAL : MediaFormat.COLOR_STANDARD_BT601_NTSC;
    }

    /** The matrix for a picture, as a number of the standard. */
    static int matrix(Output output) { return matrix((Integer) output.format.get("color-standard")); }
    static int matrix(int standard) {
        return standard == MediaFormat.COLOR_STANDARD_BT709 ? 1 : standard == MediaFormat.COLOR_STANDARD_BT2020 ? 9 : 6;
    }
}
