package dev.apkbox.bridge;

import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecInfo.CodecProfileLevel;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.os.PersistableBundle;
import android.view.Surface;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Android's list of codecs, and MediaCodec, with the Mac's video codecs next to the ones for sound that apksim has. The methods
 * answer for the native ones of these classes (see Natives); what is about another codec goes on to apksim.
 */
final class Codecs {
    private static final class Kind {
        final String name, type;
        final boolean encoder;
        Kind(String name, String type, boolean encoder) {
            this.name = name;
            this.type = type;
            this.encoder = encoder;
        }
    }
    private static final List<Kind> kinds = List.of(
        new Kind("c2.apkbox.avc.decoder", MediaFormat.MIMETYPE_VIDEO_AVC, false), new Kind("c2.apkbox.hevc.decoder", MediaFormat.MIMETYPE_VIDEO_HEVC, false));

    /** For MediaCodecList. */
    static final class Listed {
        static int theirs; // so many come first

        static int native_getCodecCount() { return theirs + kinds.size(); }
        private static Kind of(int index) {
            if (index >= theirs && index < theirs + kinds.size()) return kinds.get(index - theirs);
            Natives.pass();
            return null;
        }
        static String getCodecName(int index) { return getCanonicalName(index); }
        static String getCanonicalName(int index) {
            Kind kind = of(index);
            return kind == null ? null : kind.name;
        }
        static int getAttributes(int index) {
            Kind kind = of(index);
            return kind == null ? 0 : (kind.encoder ? 1 : 0) | 2 | 8; // by the phone's maker, in hardware
        }
        static int getSecurityModel(int index) { return of(index) == null ? 0 : 0; }
        static String[] getSupportedTypes(int index) {
            Kind kind = of(index);
            return kind == null ? null : new String[] {kind.type};
        }
        static MediaCodecInfo.CodecCapabilities getCodecCapabilities(int index, String type) {
            Kind kind = of(index);
            return kind == null || !kind.type.equalsIgnoreCase(type) ? null : capabilities(kind);
        }
        static int findCodecByName(String name) {
            for (int i = 0; i < kinds.size(); i++) if (kinds.get(i).name.equals(name)) return theirs + i;
            Natives.pass();
            return 0;
        }
    }

    private static MediaCodecInfo.CodecCapabilities capabilities(Kind kind) {
        boolean avc = kind.type.equals(MediaFormat.MIMETYPE_VIDEO_AVC);
        int[] profiles = avc ? new int[] {CodecProfileLevel.AVCProfileConstrainedBaseline, CodecProfileLevel.AVCProfileBaseline, CodecProfileLevel.AVCProfileMain,
            CodecProfileLevel.AVCProfileConstrainedHigh, CodecProfileLevel.AVCProfileHigh} : new int[] {CodecProfileLevel.HEVCProfileMain};
        CodecProfileLevel[] levels = new CodecProfileLevel[profiles.length];
        for (int i = 0; i < levels.length; i++) {
            levels[i] = new CodecProfileLevel();
            levels[i].profile = profiles[i];
            levels[i].level = avc ? CodecProfileLevel.AVCLevel52 : CodecProfileLevel.HEVCMainTierLevel52;
        }
        int[] colors = {Decoder.SURFACE, Decoder.FLEXIBLE, Decoder.SEMI, Decoder.PLANAR};
        Map<String, Object> standard = new HashMap<>(), info = new HashMap<>();
        standard.put("mime", kind.type);
        info.put("size-range", "2x2-4096x4096");
        info.put("alignment", "2x2");
        info.put("block-size", "16x16");
        info.put("block-count-range", "1-36864");       // 4096x2304
        info.put("blocks-per-second-range", "1-2073600");
        info.put("frame-rate-range", "1-240");
        info.put("bitrate-range", "1-240000000");
        info.put("max-concurrent-instances", "16");
        if (!kind.encoder) {
            info.put("feature-adaptive-playback", 0);
            info.put("feature-low-latency", 0);
        }
        Class<?> impl = Hidden.type("android.media.MediaCodecInfo$CodecCapabilities$CodecCapsLegacyImpl");
        return (MediaCodecInfo.CodecCapabilities) Hidden.make(MediaCodecInfo.CodecCapabilities.class, Hidden.make(impl, levels, colors, kind.encoder, standard, info));
    }

    private static final Held<Codec> held = new Held<>(MediaCodec.class, "mNativeContext");

    private static Codec of(MediaCodec codec) {
        if (!held.ours(codec)) {
            Natives.pass();
            return null;
        }
        Codec it = held.get(codec);
        if (it == null) throw new IllegalStateException("codec is released already");
        return it;
    }

    static void native_setup(MediaCodec codec, String name, boolean nameIsType, boolean encoder, int pid, int uid) {
        for (Kind kind : kinds) {
            if (nameIsType ? !kind.type.equalsIgnoreCase(name) || kind.encoder != encoder : !kind.name.equals(name)) continue;
            held.put(codec, new Decoder(codec, kind.type));
            return;
        }
        Natives.pass();
    }

    static String getCanonicalName(MediaCodec codec) {
        Codec it = of(codec);
        return it == null ? null : kind(it).name;
    }
    private static Kind kind(Codec of) {
        for (Kind kind : kinds) if (kind.type.equals(of.type) && kind.encoder == !(of instanceof Decoder)) return kind;
        throw new AssertionError(of.type);
    }
    static MediaCodecInfo getOwnCodecInfo(MediaCodec codec) {
        Codec it = of(codec);
        return it == null ? null : (MediaCodecInfo) Hidden.call(MediaCodecList.class, "getInfoFor", null, new Class<?>[] {String.class}, kind(it).name);
    }

    static void native_setCallback(MediaCodec codec, MediaCodec.Callback callback) {
        Codec it = of(codec);
        if (it != null) it.callback(callback != null);
    }
    static void native_configure(MediaCodec codec, String[] keys, Object[] values, Surface surface, android.media.MediaCrypto crypto, Object descrambler, int flags) {
        Codec it = of(codec);
        if (it == null) return;
        if (crypto != null || descrambler != null) throw new IllegalArgumentException("this phone decodes no protected video");
        if ((flags & 2) != 0) throw new IllegalArgumentException("this codec has no block model");
        if (((flags & 1) != 0) != kind(it).encoder) throw new IllegalArgumentException((flags & 1) != 0 ? "this is no encoder" : "this is an encoder");
        Map<String, Object> wish = new HashMap<>();
        for (int i = 0; keys != null && i < keys.length; i++) wish.put(keys[i], values[i]);
        it.configure(wish, surface);
    }
    static void native_start(MediaCodec codec) { Codec it = of(codec); if (it != null) it.start(); }
    static void native_flush(MediaCodec codec) { Codec it = of(codec); if (it != null) it.flush(); }
    static void native_stop(MediaCodec codec) { Codec it = of(codec); if (it != null) it.stop(); }
    static void native_reset(MediaCodec codec) { Codec it = of(codec); if (it != null) it.reset(); }
    static void native_release(MediaCodec codec) {
        if (!held.ours(codec)) {
            Natives.pass();
            return;
        }
        Codec it = held.remove(codec);
        if (it != null) it.release();
    }
    static void native_finalize(MediaCodec codec) { native_release(codec); }

    static int native_dequeueInputBuffer(MediaCodec codec, long timeout) { Codec it = of(codec); return it == null ? 0 : it.dequeueInput(timeout); }
    static int native_dequeueOutputBuffer(MediaCodec codec, MediaCodec.BufferInfo info, long timeout) { Codec it = of(codec); return it == null ? 0 : it.dequeueOutput(info, timeout); }
    static void native_queueInputBuffer(MediaCodec codec, int index, int offset, int size, long time, int flags) {
        Codec it = of(codec);
        if (it != null) it.queueInput(index, offset, size, time, flags);
    }
    static void releaseOutputBuffer(MediaCodec codec, int index, boolean render, boolean timed, long time) {
        Codec it = of(codec);
        if (it != null) it.releaseOutput(index, render, timed, time);
    }
    static void native_setSurface(MediaCodec codec, Surface surface) { Codec it = of(codec); if (it != null) it.surface(surface); }
    static void native_enableOnFrameRenderedListener(MediaCodec codec, boolean on) { Codec it = of(codec); if (it != null) it.frameEvents(on); }
    static Map<String, Object> getFormatNative(MediaCodec codec, boolean input) { Codec it = of(codec); return it == null ? null : it.format(input); }
    static Map<String, Object> getOutputFormatNative(MediaCodec codec, int index) { Codec it = of(codec); return it == null ? null : it.format(index); }
    static ByteBuffer getBuffer(MediaCodec codec, boolean input, int index) { Codec it = of(codec); return it == null ? null : it.buffer(input, index); }
    static ByteBuffer[] getBuffers(MediaCodec codec, boolean input) { Codec it = of(codec); return it == null ? null : it.buffers(input); }
    static void setParameters(MediaCodec codec, String[] keys, Object[] values) {
        Codec it = of(codec);
        if (it == null) return;
        Map<String, Object> settings = new HashMap<>();
        for (int i = 0; i < keys.length; i++) settings.put(keys[i], values[i]);
        it.change(settings);
    }
    static void setVideoScalingMode(MediaCodec codec, int mode) {
        if (mode != 1 && mode != 2) throw new IllegalArgumentException();
        Codec it = of(codec);
        if (it != null) it.scaling(mode);
    }
    static PersistableBundle native_getMetrics(MediaCodec codec) {
        Codec it = of(codec);
        if (it == null) return null;
        PersistableBundle metrics = new PersistableBundle();
        metrics.putString("android.media.mediacodec.codec", kind(it).name);
        metrics.putString("android.media.mediacodec.mime", it.type);
        metrics.putString("android.media.mediacodec.mode", "video");
        metrics.putInt("android.media.mediacodec.encoder", kind(it).encoder ? 1 : 0);
        metrics.putInt("android.media.mediacodec.secure", 0);
        return metrics;
    }
    static List<String> native_getSupportedVendorParameters(MediaCodec codec) { return of(codec) == null ? null : new ArrayList<>(); }

    static Image getImage(MediaCodec codec, boolean input, int index) {
        Codec it = of(codec);
        if (it == null) return null;
        Codec.Output output = input ? null : it.taken(index);
        if (output == null || output.bytes == null || output.size == 0) return null;
        int w = Codec.number(output.format, "width", 0), h = Codec.number(output.format, "height", 0), stride = Codec.number(output.format, "stride", w), lines = Codec.number(output.format, "slice-height", h);
        return image(Codec.part(output.bytes, 0, output.size).asReadOnlyBuffer(), w, h, stride, lines, Codec.number(output.format, "color-format", 0) == Decoder.PLANAR, output.time);
    }

    /** Android's MediaImage2 says where each of Y, U and V is. */
    static Image image(ByteBuffer bytes, int w, int h, int stride, int lines, boolean planar, long time) {
        ByteBuffer info = ByteBuffer.allocateDirect(104).order(java.nio.ByteOrder.nativeOrder());
        int y = stride * lines, step = planar ? 1 : 2, row = planar ? stride / 2 : stride, v = planar ? row * (lines / 2) : 1;
        for (int each : new int[] {1, 3, w, h, 8, 8, 0, 1, stride, 1, 1, y, step, row, 2, 2, y + v, step, row, 2, 2}) info.putInt(each);
        info.position(0);
        return (Image) Hidden.make(Hidden.type("android.media.MediaCodec$MediaImage"), bytes, info, true, time, 0, 0, null);
    }

    static void install() {
        Listed.theirs = (Integer) Hidden.call(MediaCodecList.class, "native_getCodecCount", null, new Class<?>[0]);
        Natives.install(MediaCodecList.class, Listed.class);
        Hidden.type(MediaCodec.class.getName());
        Natives.install(MediaCodec.class, Codecs.class);
    }
}
