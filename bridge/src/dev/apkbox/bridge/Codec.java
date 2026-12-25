package dev.apkbox.bridge;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.view.Surface;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;

/**
 * What a MediaCodec does with its buffers, in both of Android's modes: the app takes them itself, or is called. What becomes of
 * the bytes is Decoder's and Encoder's business: they work on a thread of the codec, one buffer after the other.
 */
abstract class Codec {
    static final int INPUTS = 6, OUTPUTS = 8;   // so many pictures can be with the app or on their way to the screen
    static final int TRY_AGAIN = -1, NEW_FORMAT = -2;
    private static final int INPUT = 1, OUTPUT = 2, ERROR = 3, FORMAT = 4;      // for the app's callback
    private enum State { NEW, CONFIGURED, RUNNING, FLUSHED, FAILED, RELEASED }
    private static final Method post = Hidden.method(MediaCodec.class, "postEventFromNative", int.class, int.class, int.class, Object.class);
    static { post.setAccessible(true); }

    static final class Input {
        ByteBuffer bytes;
        int offset, size, flags;
        long time;
        boolean apps; // it is with the app
    }

    static class Output {
        ByteBuffer bytes;   // or null
        long picture, time; // the picture is 0 if there are bytes instead
        int size, flags, index;
        Map<String, Object> format;
        int[] about;
    }

    private final WeakReference<MediaCodec> app;
    final String type;
    private State state = State.NEW;
    private RuntimeException failure;
    private boolean async, frameEvents;
    int turn;   // counts flushes: what is from before one is dropped
    private boolean busy, ended;
    private Thread worker;

    Map<String, Object> wish = new HashMap<>(), inputFormat, outputFormat;
    private Input[] inputs = new Input[0];
    private final ArrayDeque<Integer> offered = new ArrayDeque<>(), queued = new ArrayDeque<>();
    private final ArrayDeque<Object> ready = new ArrayDeque<>();            // outputs, and formats that begin before the next one
    private final Map<Integer, Output> taken = new HashMap<>();             // the app has them, or could: it was called
    private int next, painting;
    Painter painter;

    Codec(MediaCodec app, String type) {
        this.app = new WeakReference<>(app);
        this.type = type;
    }

    /** Looks at what the app wants, and says what comes in and out, as far as it is known. */
    abstract void prepare(Map<String, Object> wish, Surface surface);
    abstract int inputSize();
    /** Works on one buffer. On the codec's thread. */
    abstract void work(Input input);
    /** Forgets what was not given out yet. */
    abstract void forget();
    abstract void close();
    void change(Map<String, Object> settings) {}
    void begin() {}
    /** Nothing more comes from the app for now. */
    boolean takesInput() { return true; }

    // Called by the app

    synchronized void callback(boolean on) {
        check(state != State.RELEASED);
        async = on;
    }

    synchronized void configure(Map<String, Object> wish, Surface surface) {
        check(state == State.NEW);
        this.wish = wish;
        try {
            prepare(wish, surface);
        } catch (RuntimeException e) {
            if (painter != null) painter.close();
            painter = null;
            close();
            throw e;
        }
        state = State.CONFIGURED;
    }

    synchronized void start() {
        check(state == State.CONFIGURED || state == State.FLUSHED);
        if (state == State.CONFIGURED) {
            ended = false;
            inputs = new Input[takesInput() ? INPUTS : 0];
            for (int i = 0; i < inputs.length; i++) inputs[i] = new Input();
            worker = new Thread(this::run, "apkbox-codec");
            worker.setDaemon(true);
            worker.setPriority(Thread.MAX_PRIORITY);
            begin();
            worker.start();
        }
        state = State.RUNNING;
        offerAll();
    }

    private void offerAll() {
        offered.clear();
        for (int i = 0; i < inputs.length; i++) {
            inputs[i].apps = false;
            offer(i);
        }
        notifyAll();
    }

    private void offer(int index) {
        if (async) {
            inputs[index].apps = true;
            tell(1, INPUT, index, null);
        } else {
            offered.add(index);
        }
        notifyAll();
    }

    synchronized void flush() {
        check(state == State.RUNNING || state == State.FLUSHED);
        empty();
        if (async) state = State.FLUSHED;   // start() begins again
        else offerAll();
    }

    /** Waits for the thread to be done with its buffer, and drops all others. */
    private void empty() {
        turn++;
        queued.clear();
        notifyAll();
        boolean interrupted = false;
        while (busy && Thread.currentThread() != worker) {
            try { wait(); } catch (InterruptedException e) { interrupted = true; }
        }
        if (interrupted) Thread.currentThread().interrupt();
        forget();
        for (Object each : ready) if (each instanceof Output) drop((Output) each);
        // A format that the app has not heard of is still the one of what follows
        ready.removeIf(each -> each instanceof Output);
        for (Output each : taken.values()) drop(each);
        taken.clear();
        MediaCodec codec = app.get();
        if (async && codec != null) {
            android.os.Handler handler = (android.os.Handler) Hidden.get(MediaCodec.class, "mCallbackHandler", codec);
            if (handler != null) handler.removeMessages(1);
        }
    }

    void stop() {
        Thread was;
        synchronized (this) {
            check(state != State.RELEASED);
            if (state == State.NEW) return;
            if (state != State.CONFIGURED) empty();
            ended = true;
            notifyAll();
            was = worker;
            worker = null;
            ready.clear();
            offered.clear();
            inputs = new Input[0];
            outputFormat = inputFormat = null;
            failure = null;
            state = State.NEW;
        }
        join(was);
        if (painter != null) painter.close();
        painter = null;
        close();
    }

    void reset() {
        stop();
        async = false;
    }

    void release() {
        synchronized (this) { if (state == State.RELEASED) return; }
        stop();
        synchronized (this) { state = State.RELEASED; }
    }

    private static void join(Thread thread) {
        if (thread == null || thread == Thread.currentThread()) return;
        boolean interrupted = false;
        for (;;) {
            try {
                thread.join();
                break;
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    synchronized int dequeueInput(long timeout) {
        check(!async);
        long until = System.nanoTime() + timeout * 1000;
        while (true) {
            running();
            Integer index = offered.poll();
            if (index != null) {
                inputs[index].apps = true;
                return index;
            }
            if (!await(timeout, until)) return TRY_AGAIN;
        }
    }

    synchronized int dequeueOutput(MediaCodec.BufferInfo info, long timeout) {
        check(!async);
        long until = System.nanoTime() + timeout * 1000;
        while (true) {
            running();
            Object it = ready.poll();
            if (it instanceof Output) {
                Output output = (Output) it;
                taken.put(output.index, output);
                info.set(0, output.size, output.time, output.flags);
                return output.index;
            } else if (it != null) {
                outputFormat = format(it);
                return NEW_FORMAT;
            }
            if (!await(timeout, until)) return TRY_AGAIN;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> format(Object it) { return (Map<String, Object>) it; }

    /** Waits for something to happen. False once the time is up. Less than 0 is for ever, as in Android. */
    private boolean await(long timeout, long until) {
        long left = timeout < 0 ? Long.MAX_VALUE : until - System.nanoTime();
        if (left <= 0) return false;
        try {
            if (timeout < 0) wait();
            else wait(left / 1_000_000, (int) (left % 1_000_000));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        return true;
    }

    synchronized void queueInput(int index, int offset, int size, long time, int flags) {
        running();
        check(index >= 0 && index < inputs.length && inputs[index].apps);
        Input input = inputs[index];
        if (offset < 0 || size < 0 || offset + size > (input.bytes == null ? 0 : input.bytes.capacity())) throw new IllegalArgumentException("offset " + offset + " and size " + size + " do not fit the buffer");
        input.apps = false;
        input.offset = offset;
        input.size = size;
        input.time = time;
        input.flags = flags;
        queued.add(index);
        notifyAll();
    }

    void releaseOutput(int index, boolean render, boolean timed, long time) {
        Output output;
        Painter to = null;
        synchronized (this) {
            running();
            output = taken.remove(index);
            check(output != null);
            if (render && output.picture != 0 && painter != null) {
                to = painter;
                painting++; // counts until it is on the surface
            }
            notifyAll();
        }
        if (to != null) to.add(output, timed, timed ? time : output.time * 1000);
        else drop(output);
    }

    /** The painter has shown a picture, or left it out if `when` is 0. */
    void painted(Output output, long when) {
        synchronized (this) {
            painting--;
            notifyAll();
        }
        if (when == 0 || !frameEvents) return;
        Map<String, Object> map = new HashMap<>();
        map.put("0-media-time-us", output.time);
        map.put("0-system-nano", when);
        tell(3, 0, 0, map);
    }

    synchronized void frameEvents(boolean on) { frameEvents = on; }

    /** What to do if the surface has another shape: stretch the picture (1), or cut its edges off (2). */
    synchronized void scaling(int mode) {
        check(state != State.NEW && state != State.RELEASED);
        if (painter != null) painter.cut = mode == 2;
    }

    synchronized void surface(Surface surface) {
        check(state != State.NEW && state != State.RELEASED && painter != null);
        painter.moveTo(surface);
    }

    synchronized Map<String, Object> format(boolean input) {
        check(state != State.NEW && state != State.RELEASED);
        if (state == State.FAILED) throw failure;
        return input ? inputFormat : outputFormat;
    }
    synchronized Map<String, Object> format(int index) {
        running();
        check(taken.containsKey(index));
        return taken.get(index).format;
    }

    synchronized ByteBuffer buffer(boolean input, int index) {
        running();
        if (input) {
            if (index < 0 || index >= inputs.length || !inputs[index].apps) return null;
            Input it = inputs[index];
            if (it.bytes == null) it.bytes = ByteBuffer.allocateDirect(inputSize());
            return part(it.bytes, 0, it.bytes.capacity());  // Android frees what it gives to the app, so it gets a view of ours
        }
        Output it = taken.get(index);
        if (it == null || it.bytes == null) return null;
        return part(it.bytes, 0, it.size).asReadOnlyBuffer().order(java.nio.ByteOrder.nativeOrder());
    }

    synchronized ByteBuffer[] buffers(boolean input) {
        check(!async);
        running();
        ByteBuffer[] all = new ByteBuffer[input ? inputs.length : MOST];
        for (int i = 0; i < all.length; i++) {
            if (input) {
                if (inputs[i].bytes == null) inputs[i].bytes = ByteBuffer.allocateDirect(inputSize());
                all[i] = part(inputs[i].bytes, 0, inputs[i].bytes.capacity());
            } else {
                all[i] = memory(i);
            }
        }
        return all;
    }
    static final int MOST = 32;
    /** The memory for one output, for apps that ask for all of them at the start. */
    ByteBuffer memory(int index) { return ByteBuffer.allocateDirect(0); }

    static ByteBuffer part(ByteBuffer of, int from, int n) { return Sockets.part(of, from, n).order(java.nio.ByteOrder.nativeOrder()); }

    synchronized Output taken(int index) {
        running();
        return taken.get(index);
    }
    synchronized Input input(int index) {
        running();
        return index >= 0 && index < inputs.length && inputs[index].apps ? inputs[index] : null;
    }

    private static void check(boolean fine) { if (!fine) throw new IllegalStateException(); }
    private void running() {
        if (state == State.FAILED) throw failure;
        check(state == State.RUNNING);
    }

    // On the codec's thread

    private void run() {
        while (true) {
            Input input;
            int index;
            synchronized (this) {
                while (!ended && (queued.isEmpty() || state != State.RUNNING)) {
                    try { wait(); } catch (InterruptedException ignored) { }
                }
                if (ended) return;
                index = queued.poll();
                input = inputs[index];
                busy = true;
            }
            int before = turn;
            RuntimeException wrong = null;
            try {
                work(input);
            } catch (RuntimeException e) {
                wrong = e;
            }
            synchronized (this) {
                busy = false;
                if (before == turn) {
                    if (wrong != null) fail(wrong);
                    else offer(index);
                }
                notifyAll();
            }
        }
    }

    synchronized void fail(RuntimeException wrong) {
        Bridge.log("a video codec stops", wrong);
        failure = wrong instanceof MediaCodec.CodecException ? wrong : problem(0x80000000, wrong.toString());
        state = State.FAILED;
        if (async) tell(1, ERROR, 0, failure);
        notifyAll();
    }

    static MediaCodec.CodecException problem(int code, String what) {
        return (MediaCodec.CodecException) Hidden.make(MediaCodec.CodecException.class, code, 0, what);
    }

    /** Gives something to the app, once it has given back enough. False if it does not want it any more. */
    synchronized boolean give(Output output, int turn) {
        while (turn == this.turn && !ended && count() >= OUTPUTS) {
            try { wait(); } catch (InterruptedException ignored) { }
        }
        if (turn != this.turn || ended) {
            drop(output);
            return false;
        }
        do next = (next + 1) % MOST; while (inUse(next));
        output.index = next;
        if (output.format == null) output.format = formatNow;
        if (async) {
            taken.put(output.index, output);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            info.set(0, output.size, output.time, output.flags);
            tell(1, OUTPUT, output.index, info);
        } else {
            ready.add(output);
        }
        notifyAll();
        return true;
    }
    private int count() {
        int n = taken.size() + painting;
        for (Object each : ready) if (each instanceof Output) n++;
        return n;
    }
    private boolean inUse(int index) {
        if (taken.containsKey(index)) return true;
        for (Object each : ready) if (each instanceof Output && ((Output) each).index == index) return true;
        return false;
    }

    private Map<String, Object> formatNow;
    /** What comes from now on is like this. */
    synchronized void change(Map<String, Object> format, int turn) {
        formatNow = format;
        if (turn != this.turn) return;
        if (async) {
            outputFormat = format;
            tell(1, FORMAT, 0, new HashMap<>(format));
        } else {
            ready.add(format);
        }
        notifyAll();
    }

    private void tell(int what, int which, int index, Object with) {
        MediaCodec codec = app.get();
        if (codec != null) Hidden.invoke(post, codec, what, which, index, with);
    }

    static void drop(Output output) {
        long picture = output.picture;
        output.picture = 0;
        if (picture != 0) Frames.drop(picture);
    }

    static int number(Map<String, Object> of, String key, int otherwise) {
        Object value = of.get(key);
        return value instanceof Number ? ((Number) value).intValue() : otherwise;
    }
}
