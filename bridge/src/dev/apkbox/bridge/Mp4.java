package dev.apkbox.bridge;

import android.media.MediaCodecInfo.CodecProfileLevel;
import android.media.MediaFormat;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Reads MP4 files and their relatives (MOV, M4A, 3GP), whole or in fragments: what is in them, and where each sample is (ISO 14496-12). */
final class Mp4 implements Closeable {
    /** Where the bytes come from. */
    interface Bytes extends Closeable {
        /** Reads up to n bytes. Fewer, or none, only at the end. */
        int read(long at, byte[] to, int from, int n) throws IOException;
        /** Or -1 if nobody knows. */
        long size() throws IOException;
    }

    static final class Track {
        int id, count, nal; // nal: so many bytes say how long the next piece of a sample is, or 0 for no pieces
        String mime;
        boolean video;
        int width, height, turned;
        long scale = 1, duration; // the duration in units of the scale
        private long shift, delay, shown; // of the edit list: the first in the track's units, the others in the file's
        long[] times = new long[16], offsets = new long[16];   // times are when it is shown, in units of the scale
        int[] sizes = new int[16];
        boolean[] keys = new boolean[16];
        int largest;
        final Map<String, Object> format = new HashMap<>();
        // for fragments
        private int size, flags;
        private long next;

        void add(long time, long offset, int size, boolean key) {
            if (count == times.length) {
                times = Arrays.copyOf(times, count * 2);
                offsets = Arrays.copyOf(offsets, count * 2);
                sizes = Arrays.copyOf(sizes, count * 2);
                keys = Arrays.copyOf(keys, count * 2);
            }
            times[count] = time;
            offsets[count] = offset;
            sizes[count] = size;
            keys[count++] = key;
            largest = Math.max(largest, size);
        }

        /** Microseconds. The sound's first samples can be before the start: they only prepare the decoder. */
        long time(int sample) { return micros(times[sample], scale); }

        /** The sample to start from. The mode is one of MediaExtractor's: 0 before the time, 1 after it, 2 the closest. */
        int seek(long time, int mode) {
            int before = -1, after = -1;
            for (int i = 0; i < count; i++) {
                if (!keys[i]) continue;
                long at = time(i);
                if (at <= time) before = i;
                else if (after < 0) after = i;
                if (at == time) after = i;
                if (after >= 0) break;
            }
            if (mode == 1) return after < 0 ? count : after;
            if (mode == 2 && after >= 0 && (before < 0 || time(after) - time < time - time(before))) return after;
            return before < 0 ? Math.max(after, 0) : before;
        }
    }

    final List<Track> tracks = new ArrayList<>();
    final Map<String, byte[]> tags = new HashMap<>();   // as they are called in iTunes
    String place;
    long created, duration; // seconds since 1904, microseconds
    String brand = "";
    private final Bytes bytes;
    private long scale = 1000;

    /** Null if this is another kind of file. */
    static Mp4 open(Bytes bytes) throws IOException {
        if (!is(bytes)) return null;
        try {
            Mp4 file = new Mp4(bytes);
            return file.tracks.isEmpty() ? null : file;
        } catch (java.nio.BufferUnderflowException | IllegalArgumentException | IndexOutOfBoundsException | NegativeArraySizeException e) {
            throw new IOException("a damaged file", e);
        }
    }

    /** Whether it begins like one. */
    static boolean is(Bytes bytes) throws IOException {
        byte[] head = new byte[12];
        if (bytes.read(0, head, 0, 12) < 12) return false;
        return List.of("ftyp", "moov", "mdat", "wide", "free", "skip", "styp").contains(new String(head, 4, 4, java.nio.charset.StandardCharsets.ISO_8859_1));
    }

    private Mp4(Bytes bytes) throws IOException {
        this.bytes = bytes;
        long size = bytes.size();
        byte[] head = new byte[16];
        boolean known = false;
        for (long at = 0; size < 0 || at < size;) {
            int got = bytes.read(at, head, 0, 16);
            if (got < 8) break;
            ByteBuffer b = ByteBuffer.wrap(head);
            long n = b.getInt() & 0xffffffffL;
            String type = name(b);
            int skip = 8;
            if (n == 1) {
                n = b.getLong();
                skip = 16;
            }
            if (n == 0) n = size - at; // to the end
            if (n < skip) break;
            if (type.equals("moov") || type.equals("moof") || type.equals("ftyp")) {
                if (n > 256 << 20) throw new IOException("a damaged file");
                byte[] all = new byte[(int) n - skip];
                int is = bytes.read(at + skip, all, 0, all.length);
                if (is < all.length && !type.equals("moof")) throw new IOException("the file is cut off");
                ByteBuffer box = ByteBuffer.wrap(all, 0, is);
                if (type.equals("ftyp")) brand = name(box);
                else if (type.equals("moov") && !known) {
                    movie(box);
                    known = true;
                } else if (type.equals("moof") && is == all.length) fragment(box, at);
            }
            at += n;
        }
        for (Track track : tracks) finish(track);
        tracks.removeIf(track -> track.mime == null);
    }

    @Override public void close() throws IOException { bytes.close(); }

    /** Reads one sample, each piece of a picture with a start code, as Android's decoders want it. Returns how long it is now. */
    int read(Track track, int sample, ByteBuffer to, int at) throws IOException {
        int n = track.sizes[sample];
        byte[] all = new byte[n];
        if (bytes.read(track.offsets[sample], all, 0, n) < n) throw new IOException("the file is cut off");
        if (track.nal == 0) {
            put(to, at, all, 0, n);
            return n;
        }
        int size = 0;
        for (int i = 0; i + track.nal <= n;) {
            int piece = 0;
            for (int j = 0; j < track.nal; j++) piece = piece << 8 | all[i++] & 255;
            if (piece < 0 || piece > n - i) throw new IOException("a damaged sample");
            if (piece == 0) continue;
            put(to, at + size, START, 0, 4);
            put(to, at + size + 4, all, i, piece);
            size += 4 + piece;
            i += piece;
        }
        return size;
    }
    private static final byte[] START = {0, 0, 0, 1};

    private static void put(ByteBuffer to, int at, byte[] from, int offset, int n) {
        ByteBuffer copy = to.duplicate();
        copy.limit(copy.capacity());
        if (at + n > copy.capacity()) throw new IllegalArgumentException("the buffer is too small");
        copy.position(at);
        copy.put(from, offset, n);
    }

    // The boxes

    private static String name(ByteBuffer b) {
        byte[] four = new byte[4];
        b.get(four);
        return new String(four, java.nio.charset.StandardCharsets.ISO_8859_1);
    }

    private interface Visitor { void box(String type, ByteBuffer in) throws IOException; }
    private static void each(ByteBuffer in, Visitor visitor) throws IOException {
        while (in.remaining() >= 8) {
            int start = in.position();
            long n = in.getInt() & 0xffffffffL;
            String type = name(in);
            if (n == 1) n = in.getLong();
            if (n == 0) n = in.limit() - start;
            if (n < in.position() - start || start + n > in.limit()) return; // some files end in a few bytes of nothing
            ByteBuffer box = in.duplicate();
            box.limit(start + (int) n);
            visitor.box(type, box.slice());
            in.position(start + (int) n);
        }
    }

    static long micros(long units, long scale) {
        return scale == 1_000_000 ? units : units / scale * 1_000_000 + units % scale * 1_000_000 / scale;
    }

    private void movie(ByteBuffer moov) throws IOException {
        each(moov, (type, b) -> {
            switch (type) {
            case "mvhd": {
                boolean large = b.getInt() >>> 24 == 1;
                created = large ? b.getLong() : b.getInt() & 0xffffffffL;
                if (large) b.getLong(); else b.getInt();
                scale = Math.max(1, b.getInt() & 0xffffffffL);
                break;
            }
            case "trak": track(b); break;
            case "mvex":
                each(b, (inner, t) -> {
                    if (!inner.equals("trex")) return;
                    t.getInt();
                    Track track = track(t.getInt());
                    t.getInt();
                    if (track == null) return;
                    track.duration = Math.max(track.duration, 0);
                    defaults.put(track.id, new int[] {t.getInt(), t.getInt(), t.getInt()}); // duration, size, flags
                });
                break;
            case "udta": user(b); break;
            case "meta": meta(b); break;
            }
        });
    }
    private final Map<Integer, int[]> defaults = new HashMap<>();
    private Track track(int id) {
        for (Track track : tracks) if (track.id == id) return track;
        return null;
    }

    private void user(ByteBuffer udta) throws IOException {
        each(udta, (type, b) -> {
            if (type.equals("meta")) meta(b);
            if (type.equals("\u00a9xyz") && b.remaining() > 4) {
                byte[] text = new byte[Math.min(b.getShort() & 0xffff, b.remaining() - 2)];
                b.getShort();
                b.get(text);
                place = new String(text, java.nio.charset.StandardCharsets.UTF_8);
            }
        });
    }

    private void meta(ByteBuffer meta) throws IOException {
        if (meta.remaining() > 8 && meta.getInt(4) != 0x68646c72) meta.getInt(); // MOV has no version here, but at once "hdlr"
        List<String> keys = new ArrayList<>();
        each(meta, (type, b) -> {
            if (type.equals("keys")) {
                b.getInt();
                for (int n = b.getInt(); n > 0 && b.remaining() >= 8; n--) {
                    byte[] key = new byte[Math.max(0, b.getInt() - 8)];
                    b.getInt();
                    b.get(key);
                    keys.add(new String(key, java.nio.charset.StandardCharsets.UTF_8));
                }
            }
            if (!type.equals("ilst")) return;
            each(b, (tag, inner) -> each(inner, (data, d) -> {
                if (!data.equals("data") || d.remaining() < 8) return;
                d.getLong();
                byte[] value = new byte[d.remaining()];
                d.get(value);
                int number = ByteBuffer.wrap(tag.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)).getInt();
                String key = number > 0 && number <= keys.size() ? keys.get(number - 1) : tag;
                tags.putIfAbsent(key, value);
                if (key.equals("com.apple.quicktime.location.ISO6709")) place = new String(value, java.nio.charset.StandardCharsets.UTF_8);
            }));
        });
    }

    private void track(ByteBuffer trak) throws IOException {
        Track t = new Track();
        ByteBuffer[] tables = new ByteBuffer[8];
        each(trak, (type, b) -> {
            switch (type) {
            case "tkhd": {
                boolean large = b.getInt() >>> 24 == 1;
                b.position(b.position() + (large ? 16 : 8));
                t.id = b.getInt();
                b.position(b.position() + (large ? 12 : 8) + 16);
                int p = b.getInt(), q = b.getInt();
                t.turned = p == 0 ? q > 0 ? 90 : 270 : p < 0 ? 180 : 0;
                break;
            }
            case "edts":
                each(b, (inner, e) -> {
                    if (!inner.equals("elst")) return;
                    boolean large = e.getInt() >>> 24 == 1;
                    for (int n = e.getInt(); n > 0; n--) {
                        long lasts = large ? e.getLong() : e.getInt() & 0xffffffffL, from = large ? e.getLong() : e.getInt();
                        e.getInt();
                        if (from >= 0) {
                            t.shift = from;
                            t.shown = lasts;
                            return; // what else is cut out is played all the same, as in Android
                        }
                        t.delay += lasts;
                    }
                });
                break;
            case "mdia": media(t, b, tables); break;
            }
        });
        if (t.mime == null) return;
        tracks.add(t);
        table(t, tables);
    }

    private static final int STTS = 0, CTTS = 1, STSC = 2, STSZ = 3, STCO = 4, CO64 = 5, STSS = 6, STZ2 = 7;

    private void media(Track t, ByteBuffer mdia, ByteBuffer[] tables) throws IOException {
        each(mdia, (type, b) -> {
            switch (type) {
            case "mdhd": {
                boolean large = b.getInt() >>> 24 == 1;
                b.position(b.position() + (large ? 16 : 8));
                t.scale = Math.max(1, b.getInt() & 0xffffffffL);
                t.duration = large ? b.getLong() : b.getInt() & 0xffffffffL;
                if (t.duration == 0xffffffffL) t.duration = 0;
                int code = b.getShort() & 0xffff;
                t.format.put("language", code < 0x400 || code == 0x7fff ? "und" : "" + (char) (0x60 + (code >> 10 & 31)) + (char) (0x60 + (code >> 5 & 31)) + (char) (0x60 + (code & 31)));
                break;
            }
            case "hdlr":
                b.getLong();
                t.video = name(b).equals("vide");
                break;
            case "minf": case "stbl": media(t, b, tables); break;
            case "stsd":
                b.getLong();
                each(b, (code, entry) -> { if (t.mime == null) entry(t, code, entry); });
                break;
            case "stts": tables[STTS] = b; break;
            case "ctts": tables[CTTS] = b; break;
            case "stsc": tables[STSC] = b; break;
            case "stsz": tables[STSZ] = b; break;
            case "stz2": tables[STZ2] = b; break;
            case "stco": tables[STCO] = b; break;
            case "co64": tables[CO64] = b; break;
            case "stss": tables[STSS] = b; break;
            }
        });
    }

    private void entry(Track t, String code, ByteBuffer b) throws IOException {
        Map<String, Object> f = t.format;
        if (t.video) {
            b.position(24);
            t.width = b.getShort() & 0xffff;
            t.height = b.getShort() & 0xffff;
            b.position(78);
            switch (code) {
            case "avc1": case "avc3": t.mime = MediaFormat.MIMETYPE_VIDEO_AVC; break;
            case "hvc1": case "hev1": t.mime = MediaFormat.MIMETYPE_VIDEO_HEVC; break;
            case "mp4v": t.mime = MediaFormat.MIMETYPE_VIDEO_MPEG4; break;
            case "s263": case "h263": t.mime = MediaFormat.MIMETYPE_VIDEO_H263; break;
            case "vp08": t.mime = MediaFormat.MIMETYPE_VIDEO_VP8; break;
            case "vp09": t.mime = MediaFormat.MIMETYPE_VIDEO_VP9; break;
            case "av01": t.mime = MediaFormat.MIMETYPE_VIDEO_AV1; break;
            default: return;
            }
        } else {
            int[] kind = {0};
            switch (code) {
            case "mp4a": t.mime = MediaFormat.MIMETYPE_AUDIO_AAC; break;
            case ".mp3": t.mime = MediaFormat.MIMETYPE_AUDIO_MPEG; break;
            case "samr": t.mime = MediaFormat.MIMETYPE_AUDIO_AMR_NB; break;
            case "sawb": t.mime = MediaFormat.MIMETYPE_AUDIO_AMR_WB; break;
            case "ac-3": t.mime = MediaFormat.MIMETYPE_AUDIO_AC3; break;
            case "ec-3": t.mime = MediaFormat.MIMETYPE_AUDIO_EAC3; break;
            case "Opus": t.mime = MediaFormat.MIMETYPE_AUDIO_OPUS; break;
            case "fLaC": t.mime = MediaFormat.MIMETYPE_AUDIO_FLAC; break;
            default: return;
            }
            b.position(8);
            int version = b.getShort();
            b.position(16);
            f.put("channel-count", (int) b.getShort());
            b.position(24);
            f.put("sample-rate", b.getInt() >>> 16);
            b.position(28 + (version == 1 ? 16 : version == 2 ? 36 : 0));
        }
        each(b, (type, box) -> detail(t, type, box));
    }

    private void detail(Track t, String type, ByteBuffer b) throws IOException {
        Map<String, Object> f = t.format;
        switch (type) {
        case "avcC": {
            b.get();
            int profile = b.get() & 255, limits = b.get() & 255, level = b.get() & 255;
            t.nal = (b.get() & 3) + 1;
            ByteArrayOutputStream sets = new ByteArrayOutputStream();
            sets(b, b.get() & 31, sets);
            f.put("csd-0", ByteBuffer.wrap(sets.toByteArray()));
            sets.reset();
            sets(b, b.get() & 255, sets);
            f.put("csd-1", ByteBuffer.wrap(sets.toByteArray()));
            int is = profile == 66 ? (limits & 0x40) != 0 ? CodecProfileLevel.AVCProfileConstrainedBaseline : CodecProfileLevel.AVCProfileBaseline
                : profile == 77 ? CodecProfileLevel.AVCProfileMain : profile == 88 ? CodecProfileLevel.AVCProfileExtended
                : profile == 100 ? (limits & 0x0c) == 0x0c ? CodecProfileLevel.AVCProfileConstrainedHigh : CodecProfileLevel.AVCProfileHigh
                : profile == 110 ? CodecProfileLevel.AVCProfileHigh10 : profile == 122 ? CodecProfileLevel.AVCProfileHigh422 : profile == 244 ? CodecProfileLevel.AVCProfileHigh444 : 0;
            if (is != 0) f.put("profile", is);
            int[] levels = {10, 11, 12, 13, 20, 21, 22, 30, 31, 32, 40, 41, 42, 50, 51, 52, 60, 61, 62}; // Android has a bit for each; the second one is 1b
            for (int i = 0; i < levels.length; i++) if (levels[i] == level) f.put("level", 1 << (i == 0 ? 0 : i + 1));
            break;
        }
        case "hvcC": {
            b.get();
            int profile = b.get() & 31;
            b.position(b.position() + 10);
            int level = b.get() & 255;
            b.position(21);
            t.nal = (b.get() & 3) + 1;
            ByteArrayOutputStream sets = new ByteArrayOutputStream();
            for (int n = b.get() & 255; n > 0; n--) {
                b.get();
                sets(b, b.getShort() & 0xffff, sets);
            }
            f.put("csd-0", ByteBuffer.wrap(sets.toByteArray()));
            if (profile == 1 || profile == 2) f.put("profile", profile == 1 ? CodecProfileLevel.HEVCProfileMain : CodecProfileLevel.HEVCProfileMain10);
            int[] levels = {30, 60, 63, 90, 93, 120, 123, 150, 153, 156, 180, 183, 186}; // two bits for each, for the lower and the higher tier
            for (int i = 0; i < levels.length; i++) if (levels[i] == level) f.put("level", 1 << 2 * i);
            break;
        }
        case "colr": {
            String kind = name(b);
            if (!kind.equals("nclx") && !kind.equals("nclc")) break;
            int primaries = b.getShort(), transfer = b.getShort(), matrix = b.getShort();
            if (kind.equals("nclx")) f.put("color-range", (b.get() & 0x80) != 0 ? MediaFormat.COLOR_RANGE_FULL : MediaFormat.COLOR_RANGE_LIMITED);
            int standard = matrix == 1 ? MediaFormat.COLOR_STANDARD_BT709 : matrix == 5 || primaries == 5 ? MediaFormat.COLOR_STANDARD_BT601_PAL : matrix == 6 ? MediaFormat.COLOR_STANDARD_BT601_NTSC
                : matrix == 9 ? MediaFormat.COLOR_STANDARD_BT2020 : 0;
            if (standard != 0) f.put("color-standard", standard);
            int is = transfer == 16 ? MediaFormat.COLOR_TRANSFER_ST2084 : transfer == 18 ? MediaFormat.COLOR_TRANSFER_HLG : transfer == 1 || transfer == 6 || transfer == 14 ? MediaFormat.COLOR_TRANSFER_SDR_VIDEO : 0;
            if (is != 0) f.put("color-transfer", is);
            break;
        }
        case "pasp": {
            int w = b.getInt(), h = b.getInt();
            if (w > 0 && h > 0 && w != h) {
                f.put("sar-width", w);
                f.put("sar-height", h);
            }
            break;
        }
        case "btrt":
            b.getLong();
            f.put("bitrate", b.getInt());
            break;
        case "wave": each(b, (inner, box) -> detail(t, inner, box)); break;
        case "esds": sound(t, b); break;
        }
    }

    private static void sets(ByteBuffer from, int n, ByteArrayOutputStream to) {
        for (; n > 0; n--) {
            byte[] set = new byte[from.getShort() & 0xffff];
            from.get(set);
            to.write(START, 0, 4);
            to.write(set, 0, set.length);
        }
    }

    /** What kind of AAC it is, or whether it is MP3 after all. */
    private static void sound(Track t, ByteBuffer b) {
        b.getInt();
        while (b.remaining() > 2) {
            int tag = b.get() & 255, n = 0, more;
            do {
                more = b.get();
                n = n << 7 | more & 127;
            } while (more < 0);
            if (tag == 3) {
                b.getShort();
                int flags = b.get();
                if ((flags & 0x80) != 0) b.getShort();
                if ((flags & 0x40) != 0) b.position(b.position() + 1 + (b.get(b.position()) & 255));
                if ((flags & 0x20) != 0) b.getShort();
            } else if (tag == 4) {
                int kind = b.get() & 255;
                b.position(b.position() + 4);
                int most = b.getInt(), average = b.getInt();
                if (average > 0 || most > 0) t.format.put("bitrate", average > 0 ? average : most);
                if (kind == 0x69 || kind == 0x6b) t.mime = MediaFormat.MIMETYPE_AUDIO_MPEG;
                else if (!t.video && kind != 0x40 && kind != 0x66 && kind != 0x67 && kind != 0x68) t.mime = null;
            } else if (tag == 5) {
                byte[] config = new byte[Math.min(n, b.remaining())];
                b.get(config);
                t.format.put("csd-0", ByteBuffer.wrap(config));
                if (t.video || config.length < 2) return;
                java.math.BigInteger bits = new java.math.BigInteger(1, Arrays.copyOf(config, 16));
                int at = 0, kind = bits(bits, at, 5);
                at += 5;
                if (kind == 31) {
                    kind = 32 + bits(bits, at, 6);
                    at += 6;
                }
                int rate = bits(bits, at, 4);
                at += 4;
                int[] rates = {96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350};
                if (rate == 15) {
                    rate = bits(bits, at, 24);
                    at += 24;
                } else {
                    rate = rate < rates.length ? rates[rate] : 44100;
                }
                int channels = bits(bits, at, 4);
                t.format.put("aac-profile", kind);
                t.format.put("sample-rate", rate);
                if (channels > 0 && channels < 8) t.format.put("channel-count", channels == 7 ? 8 : channels);
                return;
            } else {
                b.position(Math.min(b.limit(), b.position() + n));
            }
        }
    }
    private static int bits(java.math.BigInteger of, int at, int n) { return of.shiftRight(128 - at - n).intValue() & (1 << n) - 1; }

    // Where the samples are

    private static void table(Track t, ByteBuffer[] tables) {
        ByteBuffer sizes = tables[STSZ], small = tables[STZ2], chunks = tables[STCO] != null ? tables[STCO] : tables[CO64], runs = tables[STSC], times = tables[STTS];
        if ((sizes == null && small == null) || chunks == null || runs == null || times == null) return;
        int same = 0, width = 32, all;
        if (sizes != null) {
            sizes.getInt();
            same = sizes.getInt();
            all = sizes.getInt();
        } else {
            sizes = small;
            width = sizes.getInt(4) & 255;
            sizes.getLong();
            all = sizes.getInt();
        }
        int perChunk = 0, left = 0, nextRun = 1, run = 0, many = 0, lasts = 0, chunk = 0, moved = 0, move = 0, nibble = -1;
        ByteBuffer moves = tables[CTTS], keys = tables[STSS];
        for (ByteBuffer each : new ByteBuffer[] {runs, times, chunks, moves, keys}) if (each != null) each.getLong(); // the version, and how many
        int firstRun = runs.remaining() >= 12 ? runs.getInt() : 1, nextKey = keys != null && keys.remaining() >= 4 ? keys.getInt() : 0;
        long time = 0, at = 0;
        nextRun = firstRun;
        for (int i = 0; i < all; i++) {
            if (left == 0) {
                if (chunks.remaining() < 4) break;
                at = tables[STCO] != null ? chunks.getInt() & 0xffffffffL : chunks.getLong();
                if (++chunk == nextRun) {
                    perChunk = runs.getInt();
                    runs.getInt();
                    nextRun = runs.remaining() >= 12 ? runs.getInt() : 0;
                }
                left = perChunk;
                if (left <= 0) break;
            }
            int size;
            if (same != 0) size = same;
            else if (width == 32) size = sizes.getInt();
            else if (width == 16) size = sizes.getShort() & 0xffff;
            else if (width == 8) size = sizes.get() & 255;
            else if (nibble < 0) { nibble = sizes.get() & 255; size = nibble >> 4; }
            else { size = nibble & 15; nibble = -1; }
            if (many == 0 && times.remaining() >= 8) {
                many = times.getInt();
                lasts = times.getInt();
            }
            if (moved == 0 && moves != null && moves.remaining() >= 8) {
                moved = moves.getInt();
                move = moves.getInt();
            }
            boolean key = keys == null || i + 1 == nextKey;
            if (i + 1 == nextKey) nextKey = keys.remaining() >= 4 ? keys.getInt() : 0;
            t.add(time + (moved > 0 ? move : 0), at, size, key);
            time += lasts;
            if (many > 0) many--;
            if (moved > 0) moved--;
            at += size;
            left--;
        }
        t.next = time;
    }

    private void fragment(ByteBuffer moof, long at) throws IOException {
        long[] end = {at}; // where the data of the next track begins if nothing else is said
        each(moof, (type, traf) -> {
            if (!type.equals("traf")) return;
            Track[] of = new Track[1];
            int[] now = new int[3]; // duration, size, flags
            long[] base = {at};
            each(traf, (inner, b) -> {
                int flags = b.getInt() & 0xffffff;
                Track t = of[0];
                if (inner.equals("tfhd")) {
                    of[0] = t = track(b.getInt());
                    if (t == null) return;
                    int[] usual = defaults.getOrDefault(t.id, new int[3]);
                    base[0] = (flags & 1) != 0 ? b.getLong() : (flags & 0x20000) != 0 ? at : end[0];
                    if ((flags & 2) != 0) b.getInt();
                    now[0] = (flags & 8) != 0 ? b.getInt() : usual[0];
                    now[1] = (flags & 16) != 0 ? b.getInt() : usual[1];
                    now[2] = (flags & 32) != 0 ? b.getInt() : usual[2];
                    end[0] = base[0];
                } else if (t != null && inner.equals("tfdt")) {
                    b.position(0);
                    t.next = b.getInt() >>> 24 == 1 ? b.getLong() : b.getInt() & 0xffffffffL;
                } else if (t != null && inner.equals("trun")) {
                    int n = b.getInt(), first = now[2];
                    long offset = (flags & 1) != 0 ? base[0] + b.getInt() : end[0];
                    if ((flags & 4) != 0) first = b.getInt();
                    for (int i = 0; i < n; i++) {
                        int lasts = (flags & 0x100) != 0 ? b.getInt() : now[0], size = (flags & 0x200) != 0 ? b.getInt() : now[1];
                        int is = (flags & 0x400) != 0 ? b.getInt() : i == 0 ? first : now[2], move = (flags & 0x800) != 0 ? b.getInt() : 0;
                        t.add(t.next + move, offset, size, (is & 0x10000) == 0);
                        t.next += lasts;
                        offset += size;
                    }
                    end[0] = offset;
                }
            });
        });
    }

    private void finish(Track t) {
        long shift = t.shift - t.delay * t.scale / scale;
        for (int i = 0; i < t.count; i++) t.times[i] -= shift;
        long micros = t.shown > 0 && defaults.isEmpty() ? micros(t.shown, scale) : micros(t.duration > 0 ? t.duration : t.next, t.scale);
        duration = Math.max(duration, micros);
        Map<String, Object> f = t.format;
        f.put("mime", t.mime);
        f.put("track-id", t.id);
        f.put("durationUs", micros);
        f.put("max-input-size", t.largest + 64 + t.largest / 8);
        if (!t.video) return;
        f.put("width", t.width);
        f.put("height", t.height);
        if (t.turned != 0) f.put("rotation-degrees", t.turned);
        if (micros > 0 && t.count > 1) f.put("frame-rate", (int) Math.round(t.count * 1e6 / micros));
    }
}
