package dev.apkbox.bridge;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaDataSource;
import android.media.MediaFormat;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.os.Parcel;
import android.view.Surface;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.List;

/**
 * MediaPlayer for the files that Mp4 reads. apksim's own player knows other sound files only, and keeps those. The methods with
 * Android's names answer for the native ones; they pass on what is not about a file of ours.
 *
 * Three threads: one decodes the sound, one the pictures, and one opens the file and notices the end. The clock follows what is heard.
 */
final class Player {
    private static final Held<Player> held = new Held<>(MediaPlayer.class, "mNativeSurfaceTexture"); // apksim does not use this one
    private static final int PREPARED = 1, COMPLETE = 2, BUFFERED = 3, SOUGHT = 4, SIZE = 5, STARTED = 6, PAUSED = 7, STOPPED = 8, NOTIFY = 98, ERROR = 100, INFO = 200;
    private static final int UNKNOWN = 1, IO = -1004, MALFORMED = Integer.MIN_VALUE, UNSUPPORTED = -1010, WRONG_STATE = -38;

    private enum State { IDLE, SET, PREPARING, READY, PLAYING, WAITING, STOPPED, DONE, FAILED }

    private final Object app; // a weak reference
    private Surface surface;
    private boolean looping;
    private float left = 1, right = 1, speed = 1, pitch = 1;
    private int scaling = 1, session;
    private MediaPlayer next;
    private long notifyAt = -1;
    private Mp4.Bytes bytes; // not null: the file is ours
    private boolean remote;
    private State state = State.IDLE;
    private Run run;

    private Player(Object app) { this.app = app; }

    static void install() { Natives.install(MediaPlayer.class, Player.class); }

    // What Android calls

    /** Ours, if it plays a file of ours. If not, apksim answers. */
    private static Player of(MediaPlayer app) {
        Player it = held.get(app);
        if (it != null) synchronized (it) { if (it.bytes != null) return it; }
        Natives.pass();
        return null;
    }

    static void native_setup(MediaPlayer app, Object weak, Parcel source, int session) {
        Player it = new Player(weak);
        it.session = session;
        held.put(app, it);
        Natives.pass();
    }
    static void native_finalize(MediaPlayer app) { _release(app); }
    static void _release(MediaPlayer app) {
        Player it = held.remove(app);
        if (it != null) it.reset();
        Natives.pass();
    }
    static void _reset(MediaPlayer app) {
        Player it = held.get(app);
        if (it != null) {
            it.reset();
            synchronized (it) {
                it.looping = false;
                it.left = it.right = it.speed = it.pitch = 1;
                it.next = null;
            }
        }
        Natives.pass();
    }

    private interface Opens { Mp4.Bytes open() throws IOException; }
    /** Whether the file is one of ours. */
    private static boolean set(MediaPlayer app, boolean remote, boolean closes, Opens from) throws IOException {
        Player it = held.get(app);
        if (it == null) return false;
        synchronized (it) {
            if (it.bytes != null) throw new IllegalStateException();
            Mp4.Bytes bytes;
            try {
                bytes = from.open();
            } catch (IOException e) {
                if (remote) throw e;
                return false; // apksim says what is wrong
            }
            boolean ours = false;
            try {
                ours = remote || Mp4.is(bytes);
            } finally {
                if (!ours && closes) bytes.close();
            }
            if (!ours) return false;
            it.bytes = bytes;
            it.remote = remote;
            it.state = State.SET;
            return true;
        }
    }
    static void _setDataSource(MediaPlayer app, FileDescriptor fd, long offset, long length) throws IOException {
        if (!set(app, false, true, () -> Files.of(fd, offset, length))) Natives.pass();
    }
    static void _setDataSource(MediaPlayer app, MediaDataSource source) throws IOException {
        if (!set(app, false, false, () -> Files.of(source))) Natives.pass();
    }
    static void nativeSetDataSource(MediaPlayer app, Object http, String path, String[] keys, String[] values) throws IOException {
        String low = path.toLowerCase(java.util.Locale.ROOT);
        // apksim's player has no network at all, so whatever is there is ours, and nothing is asked before it is prepared
        boolean far = low.startsWith("http://") || low.startsWith("https://");
        if (!set(app, far, true, () -> far ? later(() -> Files.of(path, keys, values)) : Files.of(path, keys, values))) Natives.pass();
    }

    /** Opened when somebody reads from it. */
    private static Mp4.Bytes later(Opens from) {
        return new Mp4.Bytes() {
            private Mp4.Bytes it;
            private boolean closed;
            private synchronized Mp4.Bytes it() throws IOException {
                if (closed) throw new IOException("closed");
                if (it == null) it = from.open();
                return it;
            }
            @Override public int read(long at, byte[] to, int start, int n) throws IOException { return it().read(at, to, start, n); }
            @Override public long size() throws IOException { return it().size(); }
            @Override public synchronized void close() throws IOException {
                closed = true;
                if (it != null) it.close();
            }
        };
    }

    static void _setVideoSurface(MediaPlayer app, Surface surface) {
        Player it = held.get(app);
        if (it != null) it.show(surface);
    }

    static int _prepare(MediaPlayer app, Parcel who) throws IOException {
        Player it = of(app);
        if (it == null) return 0;
        synchronized (it) {
            if (it.state != State.SET && it.state != State.STOPPED) throw new IllegalStateException();
            it.state = State.PREPARING;
        }
        int e = it.open();
        if (e != 0) throw new IOException("Prepare failed.: status=0x" + Integer.toHexString(e));
        return 0;
    }
    static int _prepareAsync(MediaPlayer app, Parcel who) {
        Player it = of(app);
        if (it == null) return 0;
        synchronized (it) {
            if (it.state != State.SET && it.state != State.STOPPED) throw new IllegalStateException();
            it.state = State.PREPARING;
        }
        Thread thread = new Thread(() -> {
            int e = it.open();
            if (e != 0) it.tell(ERROR, UNKNOWN, e);
        }, "apkbox-prepare");
        thread.setDaemon(true);
        thread.start();
        return 0;
    }

    /** A call at the wrong moment is an error that the app hears of, not an exception. */
    private boolean may(State... in) {
        if (List.of(in).contains(state)) return true;
        Bridge.log("a MediaPlayer that is " + state + " cannot do this", null);
        state = State.FAILED;
        if (run != null) run.pause();
        tell(ERROR, WRONG_STATE, 0);
        return false;
    }

    static void _start(MediaPlayer app) {
        Player it = of(app);
        if (it != null) it.start();
    }
    private synchronized void start() {
        if (!may(State.READY, State.PLAYING, State.WAITING, State.DONE) || state == State.PLAYING) return;
        if (state == State.DONE && run.clock() >= run.end) run.seek(0, 0, false);
        state = State.PLAYING;
        run.play();
        tell(STARTED, 0, 0);
    }
    static void _pause(MediaPlayer app) {
        Player it = of(app);
        if (it == null) return;
        synchronized (it) {
            if (!it.may(State.PLAYING, State.WAITING, State.DONE) || it.state != State.PLAYING) return;
            it.state = State.WAITING;
            it.run.pause();
            it.tell(PAUSED, 0, 0);
        }
    }
    static void _stop(MediaPlayer app) {
        Player it = of(app);
        if (it == null) return;
        Run old;
        synchronized (it) {
            if (!it.may(State.READY, State.PLAYING, State.WAITING, State.DONE, State.STOPPED) || it.state == State.STOPPED) return;
            it.state = State.STOPPED;
            old = it.run;
            it.run = null;
        }
        if (old != null) old.close();
        it.tell(STOPPED, 0, 0);
    }
    static void _seekTo(MediaPlayer app, long to, int mode) {
        Player it = of(app);
        if (it == null) return;
        synchronized (it) {
            if (it.may(State.READY, State.PLAYING, State.WAITING, State.DONE)) it.run.seek(Math.max(0, to) * 1000, mode, true);
            if (it.state == State.DONE) it.state = State.WAITING;
        }
    }
    static void _notifyAt(MediaPlayer app, long time) {
        Player it = of(app);
        if (it == null) return;
        synchronized (it) {
            it.notifyAt = time;
            if (it.run != null) it.run.wake();
        }
    }

    static int getVideoWidth(MediaPlayer app) {
        Player it = of(app);
        return it == null ? 0 : it.edge(true);
    }
    static int getVideoHeight(MediaPlayer app) {
        Player it = of(app);
        return it == null ? 0 : it.edge(false);
    }
    private synchronized int edge(boolean wide) {
        if (run == null || run.video == null) return 0;
        return wide == (run.video.turned % 180 == 0) ? run.video.width : run.video.height;
    }
    static boolean isPlaying(MediaPlayer app) {
        Player it = of(app);
        if (it == null) return false;
        synchronized (it) { return it.state == State.PLAYING; }
    }
    static int getCurrentPosition(MediaPlayer app) {
        Player it = of(app);
        if (it == null) return 0;
        synchronized (it) { return it.run == null ? 0 : (int) (Math.min(it.run.clock(), it.run.end) / 1000); }
    }
    static int getDuration(MediaPlayer app) {
        Player it = of(app);
        if (it == null) return 0;
        synchronized (it) {
            if (it.run != null) return (int) (it.run.end / 1000);
            it.may();
            return 0;
        }
    }

    static void setLooping(MediaPlayer app, boolean looping) {
        Player it = held.get(app);
        if (it != null) synchronized (it) { it.looping = looping; }
        Natives.pass();
    }
    static boolean isLooping(MediaPlayer app) {
        Player it = of(app);
        return it != null && it.looping;
    }
    static void _setVolume(MediaPlayer app, float left, float right) {
        Player it = held.get(app);
        if (it != null) synchronized (it) {
            it.left = left;
            it.right = right;
            if (it.run != null) it.run.changed = true;
        }
        Natives.pass();
    }
    static void setPlaybackParams(MediaPlayer app, PlaybackParams params) {
        Player it = of(app);
        if (it == null) return;
        PlaybackParams all = new PlaybackParams().allowDefaults();
        float speed, pitch = 1;
        try { speed = params.getSpeed(); } catch (IllegalStateException e) { speed = -1; } // left out
        try { pitch = params.getPitch(); } catch (IllegalStateException ignored) { }
        synchronized (it) {
            if (it.run == null) throw new IllegalStateException();
            if (speed > 8 || (speed < 0 && speed != -1) || pitch <= 0) throw new IllegalArgumentException();
            it.pitch = pitch;
            if (speed == 0) {
                if (it.state == State.PLAYING) _pause(app);
                return;
            }
            if (speed > 0) {
                it.run.speed(speed);
                it.speed = speed;
            }
            it.run.changed = true;
            if (speed > 0 && it.state != State.PLAYING) it.start(); // Android starts it, too
        }
    }
    static PlaybackParams getPlaybackParams(MediaPlayer app) {
        Player it = of(app);
        if (it == null) return null;
        synchronized (it) { return new PlaybackParams().allowDefaults().setPitch(it.pitch).setSpeed(it.state == State.PLAYING ? it.speed : 0); }
    }
    static void setNextMediaPlayer(MediaPlayer app, MediaPlayer next) {
        Player it = of(app);
        if (it != null) synchronized (it) { it.next = next; }
    }

    static int native_invoke(MediaPlayer app, Parcel request, Parcel reply) {
        Player it = of(app);
        if (it == null) return 0;
        request.setDataPosition(0);
        request.enforceInterface("android.media.IMediaPlayer");
        int what = request.readInt();
        synchronized (it) {
            Run run = it.run;
            if (run == null) return WRONG_STATE;
            switch (what) {
            case 1: // the tracks
                reply.writeInt(run.file.tracks.size());
                for (Mp4.Track each : run.file.tracks) {
                    Object language = each.format.get("language");
                    boolean sound = each.mime.startsWith("audio/");
                    reply.writeInt(1);
                    reply.writeInt(each.video ? 1 : sound ? 2 : 0);
                    reply.writeString(each.mime);
                    reply.writeString(language == null ? "und" : language.toString());
                    if (sound) reply.writeBoolean(false); // no haptic channels
                }
                return 0;
            case 4: { // select
                int index = request.readInt();
                if (index < 0 || index >= run.file.tracks.size()) return -22;
                Mp4.Track track = run.file.tracks.get(index);
                if (track == run.video || track == run.sound) return 0;
                if (!track.mime.startsWith("audio/")) return WRONG_STATE;
                run.sound = track;
                run.seek(run.clock(), MediaPlayer.SEEK_CLOSEST, false);
                return 0;
            }
            case 5: return WRONG_STATE; // Android's lets go of texts only, and there are none
            case 6:
                it.scaling = request.readInt();
                run.scale = true;
                return 0;
            case 7: {
                int type = request.readInt();
                reply.writeInt(run.file.tracks.indexOf(type == 1 ? run.video : type == 2 ? run.sound : null));
                return 0;
            }
            }
            return WRONG_STATE;
        }
    }

    // The rest

    private void tell(int what, int a, int b) {
        try {
            Hidden.call(MediaPlayer.class, "postEventFromNative", null, new Class<?>[] {Object.class, int.class, int.class, int.class, Object.class}, app, what, a, b, null);
        } catch (RuntimeException e) {
            Bridge.log("could not tell an app about its video", e);
        }
    }

    private void reset() {
        Run old;
        Mp4.Bytes file;
        synchronized (this) {
            old = run;
            file = bytes;
            run = null;
            bytes = null;
            state = State.IDLE;
        }
        if (old != null) old.close();
        try {
            if (file != null) file.close();
        } catch (IOException e) {
            Bridge.log("could not close a video", e);
        }
    }

    /** Returns 0 or what is wrong. */
    private int open() {
        Mp4.Bytes from;
        synchronized (this) { from = bytes; }
        int wrong = 0;
        Run made = null;
        try {
            Mp4 file = from == null ? null : Mp4.open(from);
            if (file == null) wrong = from != null && Mp4.is(from) ? MALFORMED : UNSUPPORTED;
            else {
                made = new Run(file);
                if (made.video == null && made.sound == null) wrong = UNSUPPORTED;
            }
        } catch (IOException e) {
            Bridge.log("could not open a video", e);
            wrong = "a damaged file".equals(e.getMessage()) || "the file is cut off".equals(e.getMessage()) ? MALFORMED : IO;
        }
        synchronized (this) {
            if (bytes != from || state != State.PREPARING) return 0; // reset meanwhile
            if (wrong != 0) {
                state = State.FAILED;
                return wrong;
            }
            run = made;
            state = State.READY;
            run.begin();
            if (run.video != null) tell(SIZE, edge(true), edge(false));
            tell(PREPARED, 0, 0);
            if (remote) tell(BUFFERED, 100, 0);
        }
        return 0;
    }

    /** Returns when the old surface is not used any more. */
    private void show(Surface surface) {
        Run run;
        synchronized (this) {
            this.surface = surface;
            run = this.run;
        }
        if (run != null) run.surface();
    }

    /** At the end. */
    private void ended(Run of) {
        MediaPlayer after;
        synchronized (this) {
            if (run != of || state != State.PLAYING) return;
            if (looping) {
                of.seek(0, 0, false);
                return;
            }
            state = State.DONE;
            of.pause();
            after = next;
            next = null;
        }
        if (after != null) {
            Player it = held.get(after);
            if (it != null) it.tell(INFO, MediaPlayer.MEDIA_INFO_STARTED_AS_NEXT, 0); // Android's own code starts it then
        }
        tell(COMPLETE, 0, 0);
    }

    /** A file from prepare() to stop(). Its lock may be taken while the player's is held, never the other way round. */
    private final class Run {
        final Mp4 file;
        Mp4.Track video, sound;
        long end; // microseconds
        volatile boolean changed = true, scale;
        boolean quiet = true; // nobody waits to hear of a seek
        private boolean closing, playing, started;
        private int surfaces, seeks, shownSurface = -1;
        private long start; // where to go on after the last seek
        private boolean soundOver, first = true;
        // The clock: it was `at` at the time `since`, and stands still while `held`, until something is heard or seen
        private long at, since;
        private boolean held = true;
        private float pace = speed;
        private Thread eyes, ears, watch;

        Run(Mp4 file) {
            this.file = file;
            for (Mp4.Track each : file.tracks) {
                if (each.video && video == null && (each.mime.equals(MediaFormat.MIMETYPE_VIDEO_AVC) || each.mime.equals(MediaFormat.MIMETYPE_VIDEO_HEVC))) video = each;
                if (sound == null && each.mime.startsWith("audio/") && each.count > 0) sound = each;
            }
            end = file.duration;
        }

        synchronized void begin() {
            eyes = thread(this::see, "apkbox-video");
            ears = thread(this::hear, "apkbox-sound");
            watch = thread(this::watch, "apkbox-player");
        }
        private Thread thread(Runnable does, String name) {
            Thread it = new Thread(() -> {
                try {
                    does.run();
                } catch (InterruptedRun ignored) {
                } catch (RuntimeException e) { // a surface that went away, a codec that gave up
                    synchronized (this) { if (closing) return; }
                    Bridge.log("a video stopped", e);
                    synchronized (Player.this) {
                        if (run != this) return;
                        state = State.FAILED;
                    }
                    pause();
                    tell(ERROR, UNKNOWN, UNSUPPORTED);
                }
            }, name);
            it.setDaemon(true);
            it.start();
            return it;
        }

        void close() {
            synchronized (this) {
                closing = true;
                notifyAll();
            }
            boolean interrupted = false;
            for (Thread each : new Thread[] {eyes, ears, watch}) {
                while (each != null && each != Thread.currentThread() && each.isAlive()) {
                    try { each.join(); } catch (InterruptedException e) { interrupted = true; }
                }
            }
            if (interrupted) Thread.currentThread().interrupt();
        }

        synchronized void wake() { notifyAll(); }

        synchronized long clock() { return !playing || held ? at : at + (long) ((System.nanoTime() - since) / 1000 * pace); }
        private void set(long time) {
            at = time;
            since = System.nanoTime();
        }
        synchronized void play() {
            playing = started = true;
            hold();
            notifyAll();
        }
        synchronized void pause() {
            set(clock());
            playing = false;
            notifyAll();
        }
        synchronized void speed(float to) {
            set(clock());
            pace = to;
        }
        private void hold() {
            set(at);
            held = true;
        }
        /** Something is heard or seen. */
        private void go() {
            if (!held) return;
            held = false;
            since = System.nanoTime();
            notifyAll();
        }

        /** The modes are Android's: the key picture before, after, or next to it, or exactly there. */
        synchronized void seek(long to, int mode, boolean asked) {
            to = Math.min(to, end);
            if (video != null && video.count > 0) {
                int key = mode == MediaPlayer.SEEK_CLOSEST ? latest(to) : video.seek(to, mode);
                to = Math.max(0, video.time(Math.min(key, latest(Long.MAX_VALUE))));
            }
            start = to;
            seeks++;
            soundOver = false;
            quiet = !asked;
            at = to;
            hold();
            notifyAll();
            if (video == null || surface == null) sought();
        }
        private void sought() {
            if (!quiet) tell(SOUGHT, 0, 0);
            quiet = true;
        }

        /** The last picture that is due at this time. */
        private int latest(long time) {
            int best = -1;
            for (int i = 0; i < video.count; i++) if (video.time(i) <= time && (best < 0 || video.times[i] > video.times[best])) best = i;
            return Math.max(best, 0);
        }

        void surface() {
            synchronized (this) {
                int mine = ++surfaces;
                notifyAll();
                while (eyes != null && eyes.isAlive() && !closing && shownSurface < mine) {
                    try { wait(); } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        }

        private void rest(long nanos) {
            try {
                if (nanos > 0) java.util.concurrent.TimeUnit.NANOSECONDS.timedWait(this, nanos);
                else if (nanos < 0) wait();
            } catch (InterruptedException e) {
                throw new InterruptedRun();
            }
        }

        private boolean feed(MediaCodec codec, Mp4.Track track, int sample) {
            int in = codec.dequeueInputBuffer(0);
            if (in < 0) return false;
            if (sample >= track.count) {
                codec.queueInputBuffer(in, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                return true;
            }
            int n = 0;
            try {
                synchronized (file) { n = file.read(track, sample, codec.getInputBuffer(in), 0); }
            } catch (IOException | IllegalArgumentException e) {
                boolean gone;
                synchronized (this) { gone = closing; }
                if (!gone) {
                    Bridge.log("could not read from a video", e);
                    tell(ERROR, UNKNOWN, IO);
                    synchronized (Player.this) { if (run == this) state = State.FAILED; }
                    pause();
                }
                throw new InterruptedRun();
            }
            codec.queueInputBuffer(in, 0, n, track.time(sample), 0);
            return true;
        }

        private MediaCodec decoder(Mp4.Track track, Surface to) {
            MediaCodec codec = null;
            try {
                codec = MediaCodec.createDecoderByType(track.mime);
                MediaFormat format = new MediaFormat();
                Extractor.copy(track.format).forEach((key, value) -> put(format, key, value));
                format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, track.largest * 2 + 64);
                codec.configure(format, to, null, 0);
                codec.start();
                return codec;
            } catch (IOException | RuntimeException e) {
                Bridge.log("cannot play " + track.mime, e);
                if (codec != null) codec.release();
                return null;
            }
        }

        // Pictures

        private void see() {
            MediaCodec codec = null;
            try {
                int seen = -1, sample = 0;
                long from = 0;
                boolean one = false, over = false, whole = false;
                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                while (true) {
                    boolean anew = false;
                    Surface to = null;
                    synchronized (this) {
                        if (closing) return;
                        if (shownSurface != surfaces) {
                            if (codec != null) codec.release();
                            codec = null;
                            shownSurface = surfaces;
                            to = surface;
                            notifyAll();
                            seen = seeks - 1;
                            anew = true;
                        }
                    }
                    if (to != null && video != null) codec = decoder(video, to);
                    synchronized (this) {
                        if (closing) return;
                        if (codec == null) {
                            if (seen != seeks) {
                                seen = seeks;
                                sought();
                            }
                            if (shownSurface == surfaces) rest(-1);
                            continue;
                        }
                        if (seen != seeks) {
                            if (!anew) codec.flush();
                            long place = anew ? clock() : start;
                            from = video.time(latest(place));
                            sample = video.seek(from, 0);
                            one = !playing && (started || seeks > 0);
                            over = whole = false;
                            seen = seeks;
                            scale = true;
                        }
                        if (over || (!playing && !one)) {
                            rest(-1);
                            continue;
                        }
                    }
                    if (scale) {
                        scale = false;
                        codec.setVideoScalingMode(scaling);
                    }
                    while (!whole && feed(codec, video, sample)) whole = sample++ >= video.count;
                    int out = codec.dequeueOutputBuffer(info, 10_000);
                    if (out < 0) continue;
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        codec.releaseOutputBuffer(out, false);
                        synchronized (this) {
                            over = true;
                            one = false;
                            if (sound == null || soundOver) go();
                            sought();
                        }
                        continue;
                    }
                    if (info.presentationTimeUs < from) {
                        codec.releaseOutputBuffer(out, false);
                        continue;
                    }
                    long due = 0;
                    boolean show = true;
                    synchronized (this) {
                        if (one) one = false;
                        else {
                            if (sound == null || soundOver) go();
                            while (seen == seeks && shownSurface == surfaces && !closing) {
                                long left = held || !playing ? Long.MAX_VALUE : (long) ((info.presentationTimeUs - clock()) * 1000 / pace);
                                due = System.nanoTime() + left;
                                if (left < 25_000_000) {
                                    show = left > -80_000_000;
                                    break;
                                }
                                if (left == Long.MAX_VALUE) rest(-1);
                                else rest(Math.min(left - 20_000_000, 50_000_000)); // the clock may be corrected meanwhile
                            }
                            if (seen != seeks || shownSurface != surfaces || closing) show = false;
                        }
                    }
                    if (due != 0 && show) codec.releaseOutputBuffer(out, due);
                    else codec.releaseOutputBuffer(out, show);
                    synchronized (this) {
                        if (seen != seeks || !show) continue;
                        if (first && started) {
                            first = false;
                            tell(INFO, MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START, 0);
                        }
                        sought();
                    }
                }
            } finally {
                if (codec != null) codec.release();
                synchronized (this) {
                    shownSurface = Integer.MAX_VALUE; // nobody has to wait for this thread any more
                    notifyAll();
                }
            }
        }

        // Sound

        private void hear() {
            MediaCodec codec = null;
            AudioTrack track = null;
            Mp4.Track of = null;
            try {
                int seen = -1, sample = 0, rate = 0, frame = 0, channels = 0;
                long from = 0, written = 0;     // frames since `from`
                boolean whole = false, over = false;
                ByteBuffer rest = null;
                int buffer = -1;
                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                while (true) {
                    synchronized (this) {
                        if (closing) return;
                        if (sound == null) {
                            soundOver = true;
                            rest(-1);
                            continue;
                        }
                        if (seen != seeks) {
                            if (track != null) {
                                track.pause();
                                track.flush();
                            }
                            if (codec != null && of != sound) {
                                codec.release();
                                codec = null;
                            } else if (codec != null) codec.flush();
                            seen = seeks;
                            from = start;
                            sample = sound.seek(from, 0);
                            if (sample > 0) sample--;       // the decoder needs the one before
                            written = 0;
                            whole = over = false;
                            rest = null;
                            buffer = -1;
                        }
                        if (!playing || over) {
                            if (track != null && !playing && track.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) track.pause();
                            rest(-1);
                            continue;
                        }
                    }
                    if (codec == null) {
                        of = sound;
                        codec = decoder(of, null);
                        if (codec == null) { // the pictures go on without it, as on a phone
                            synchronized (this) {
                                if (sound == of) sound = null;
                                notifyAll();
                                if (video == null) throw new IllegalArgumentException("nothing here can be played");
                            }
                            continue;
                        }
                    }
                    if (track != null) {
                        if (changed) {
                            changed = false;
                            tune(track);
                        }
                        if (track.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) track.play();
                        follow(track, from, rate, written, seen);
                    }
                    while (!whole && feed(codec, of, sample)) whole = sample++ >= of.count;
                    if (rest == null) {
                        int out = codec.dequeueOutputBuffer(info, 5_000);
                        if (out < 0) continue;
                        if (info.size > 0) {
                            if (track == null) {
                                MediaFormat format = codec.getOutputFormat();
                                rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                                channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                                frame = 2 * channels;
                                track = track(rate, channels);
                                changed = true;
                            }
                            rest = codec.getOutputBuffer(out);
                            rest.limit(info.offset + info.size).position(info.offset);
                            buffer = out;
                            long gap = Math.round((info.presentationTimeUs - from) * (double) rate / 1e6) - written;
                            if (gap < 0) rest.position((int) Math.min(rest.limit(), rest.position() - gap * frame));
                            else if (gap > rate / 50) { // nothing is heard here
                                ByteBuffer silence = ByteBuffer.allocateDirect((int) Math.min(gap, rate / 5) * frame);
                                codec.releaseOutputBuffer(out, false); // it is short: what is left of the gap is found out with the next one
                                buffer = -1;
                                rest = silence;
                            }
                        } else codec.releaseOutputBuffer(out, false);
                        if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            over = true;
                            if (track != null) drainOut(track, from, rate, written, seen);
                            synchronized (this) {
                                if (seen == seeks) {
                                    soundOver = true;
                                    go();
                                    notifyAll();
                                }
                            }
                            continue;
                        }
                    }
                    if (rest != null) {
                        int n = rest.hasRemaining() ? track.write(rest, rest.remaining(), AudioTrack.WRITE_NON_BLOCKING) : 0;
                        if (n < 0) throw new IllegalStateException("AudioTrack says " + n);
                        written += n / frame;
                        if (!rest.hasRemaining()) {
                            if (buffer >= 0) codec.releaseOutputBuffer(buffer, false);
                            buffer = -1;
                            rest = null;
                        } else synchronized (this) {
                            if (seen == seeks && playing) rest(10_000_000);
                        }
                    }
                }
            } finally {
                if (codec != null) codec.release();
                if (track != null) track.release();
            }
        }

        private AudioTrack track(int rate, int channels) {
            int mask = channels == 1 ? AudioFormat.CHANNEL_OUT_MONO : channels == 2 ? AudioFormat.CHANNEL_OUT_STEREO : channels == 6 ? AudioFormat.CHANNEL_OUT_5POINT1
                : channels == 8 ? AudioFormat.CHANNEL_OUT_7POINT1_SURROUND : (1 << channels) - 1 << 2;
            AudioAttributes attributes = null;
            Object player = ((java.lang.ref.WeakReference<?>) app).get();
            if (player != null) attributes = (AudioAttributes) Hidden.get(Hidden.type("android.media.PlayerBase"), "mAttributes", player);
            if (attributes == null) attributes = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build();
            int least = AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT);
            AudioTrack.Builder builder = new AudioTrack.Builder().setAudioAttributes(attributes).setTransferMode(AudioTrack.MODE_STREAM)
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate).setChannelMask(mask).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(Math.max(least, rate / 5 * 2 * channels));
            if (session > 0) builder.setSessionId(session);
            return builder.build();
        }
        private AudioTrack tuned; // not at its own speed
        private void tune(AudioTrack track) {
            float l, r, p;
            synchronized (Player.this) {
                l = left;
                r = right;
                p = pitch;
            }
            track.setStereoVolume(l, r);
            if (tuned != track && pace == 1 && p == 1) return;
            tuned = track;
            track.setPlaybackParams(new PlaybackParams().allowDefaults().setSpeed(pace).setPitch(p));
        }

        /** The clock goes by what is heard, but never jumps for a little. */
        private synchronized void follow(AudioTrack track, long from, int rate, long written, int seen) {
            if (seen != seeks) return;
            long head = track.getPlaybackHeadPosition() & 0xffffffffL;
            if (head == 0 || !playing || head >= written) return; // nothing yet, or it has run dry
            long heard = from + head * 1_000_000 / rate;
            if (held) {
                set(heard);
                go();
                return;
            }
            long wrong = heard - clock();
            if (Math.abs(wrong) > 60_000) {
                set(heard);
                notifyAll();
            } else set(clock() + wrong / 16);
        }
        /** Waits until the last of it is heard. */
        private void drainOut(AudioTrack track, long from, int rate, long written, int seen) {
            boolean stopped = false;
            while (true) {
                follow(track, from, rate, written, seen);
                long head = track.getPlaybackHeadPosition() & 0xffffffffL;
                synchronized (this) {
                    if (closing || seen != seeks) return;
                    if (!playing) {
                        if (track.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) track.pause();
                        rest(-1);
                        continue;
                    }
                    if (track.getPlayState() != AudioTrack.PLAYSTATE_PLAYING && !stopped) track.play();
                    if (head >= written || clock() >= from + written * 1_000_000 / rate || (stopped && head == 0)) return;
                    if (held && head == 0) { // too short to start by itself
                        stopped = true;
                        go();
                    }
                }
                if (stopped) track.stop();
                synchronized (this) { if (!closing && seen == seeks) rest(10_000_000); }
            }
        }

        // The end

        private void watch() {
            while (true) {
                boolean done = false, notify = false;
                long wanted;
                synchronized (Player.this) { wanted = notifyAt; }
                synchronized (this) {
                    if (closing) return;
                    long now = clock();
                    if (!playing || held) {
                        boolean alone = (sound == null || soundOver) && (video == null || surface == null); // nothing to wait for
                        if (!playing || !alone) rest(playing ? 50_000_000 : -1);
                        if (playing && held && !closing && (alone || System.nanoTime() - since > 2_000_000_000L)) go();
                        continue;
                    }
                    if (wanted >= 0 && now >= wanted) notify = true;
                    else if (now >= end) done = true;
                    else {
                        long until = wanted >= 0 ? Math.min(wanted, end) : end;
                        rest(Math.max(1_000_000, Math.min(100_000_000, (long) ((until - now) * 1000 / pace))));
                        continue;
                    }
                }
                if (notify) {
                    synchronized (Player.this) { if (notifyAt == wanted) notifyAt = -1; }
                    tell(NOTIFY, 0, 0);
                }
                if (done) ended(this);
            }
        }
    }

    private static final class InterruptedRun extends RuntimeException { }

    private static void put(MediaFormat format, String key, Object value) {
        if (value instanceof Integer) format.setInteger(key, (Integer) value);
        else if (value instanceof Long) format.setLong(key, (Long) value);
        else if (value instanceof Float) format.setFloat(key, (Float) value);
        else if (value instanceof ByteBuffer) format.setByteBuffer(key, (ByteBuffer) value);
        else if (value != null) format.setString(key, value.toString());
    }
}
