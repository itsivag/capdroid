import dalvik.annotation.optimization.CriticalNative;
import dalvik.annotation.optimization.FastNative;

/** Natives of an Android library (guest.c, guest.cc) called from Java, and Java called back from them. */
public class Main {
    static int checks;

    static void check(String what, boolean holds) {
        checks++;
        if (!holds) throw new AssertionError(what);
    }

    static void equal(String what, Object expected, Object got) {
        check(what + ": " + got + " instead of " + expected, expected.equals(got));
    }

    // ---- natives with many arguments: found by name, and registered in JNI_OnLoad

    static native String named(boolean z, byte b, char c, short s, int i, long j, float f, double d, String t, int k, byte l, double m);
    native String namedOnThis(boolean z, byte b, char c, short s, int i, long j, float f, double d, String t, int k, byte l, double m);
    static native String registered(boolean z, byte b, char c, short s, int i, long j, float f, double d, String t, int k, byte l, double m);
    native String registeredOnThis(boolean z, byte b, char c, short s, int i, long j, float f, double d, String t, int k, byte l, double m);
    @FastNative static native String fast(boolean z, byte b, char c, short s, int i, long j, float f, double d, String t, int k, byte l, double m);
    @CriticalNative static native double critical(int a, int b, int c, int d, int e, int f, int g, int h, int i, byte j, float k, short l, long m,
            double n, float o, double p, float q, double r, float s, double t, float u, double v, float w, char x, double y, int z);
    static native float floats(float a, float b, float c, float d, float e, float f, float g, float h, float i, byte j, float k, short l, float m);

    static native boolean yes(boolean z);
    static native byte aByte();
    static native char aChar();
    static native short aShort();

    // ---- what the natives call back

    public final int base;

    public Main() { this(0); }

    public Main(int base) { this.base = base; }

    public Main(boolean z, byte b, char c, short s, int i, long j, float f, double d, String t, int k, byte l, double m) {
        base = all(z, b, c, s, i, j, f, d, t, k, l, m).hashCode();
    }

    static String all(boolean z, byte b, char c, short s, int i, long j, float f, double d, String t, int k, byte l, double m) {
        return z + " " + b + " " + (int) c + " " + s + " " + i + " " + j + " " + f + " " + d + " " + t + " " + k + " " + l + " " + m;
    }

    static final String EXPECTED = all(true, (byte) -2, 'é', (short) -300, 123456789, -1234567890123L, 1.5f, -2.25, "text", -7, (byte) 100, 1e100);
    static String seen;

    static void note(boolean z, byte b, char c, short s, int i, long j, float f, double d, String t, int k, byte l, double m) {
        seen = all(z, b, c, s, i, j, f, d, t, k, l, m);
    }

    /** Calls, in all six ways and as `NewObject`, the methods below; returns how many did what they should. */
    native int calls(Base base);

    static native String narrowFields();
    static boolean sz; static byte sb; static char sc; static short ss;
    boolean iz; byte ib; char ic; short is;

    static native String thrown();
    static native void throwNew(String text);
    static void throwing(int n) { throw new IllegalStateException("thrown " + n); }

    /** A thread of the library's own, which attaches to the runtime and calls `onThread`. */
    static native boolean ownThread();
    static int threadCalls;
    static void onThread(int value, String name) {
        threadCalls += value;
        check("thread name " + name, Thread.currentThread().getName().equals(name));
    }

    static native String cxx(int depth);
    static native int guestFault();
    static native String zipped(String text);
    static native void unbound();
    /** What the library gets from Android's own libraries; 0, or the step that failed. */
    static native int android();

    static class Base {
        public boolean vz(int a, double b) { return false; }
    }

    static int recurse(int n) { return recurse(n + 1) + 1; }

    int field;

    static int length(Main m) { return m.field; }

    static void faults() {
        for (int round = 0; round < 3; round++) {
            for (int i = 0; i < 20000; i++) length(new Main());
            try {
                length(null);
                check("no NullPointerException", false);
            } catch (NullPointerException e) {
                checks++;
            }
        }
        try {
            recurse(0);
            check("no StackOverflowError", false);
        } catch (StackOverflowError e) {
            checks++;
        }
    }

    static String failure(Runnable r) {
        try {
            r.run();
        } catch (UnsatisfiedLinkError e) {
            return e.getMessage();
        }
        return "nothing was thrown";
    }

    public static void main(String[] args) {
        String folder = args[0];
        String said = failure(() -> unbound());
        check(said, said.startsWith("No implementation found for void Main.unbound()"));
        said = failure(() -> System.load(folder + "/libnone.so"));
        check(said, said.contains("libnone.so"));
        said = failure(() -> System.load(folder + "/libbroken.so"));
        check(said, said.contains("dlopen failed") && said.contains("libbroken.so"));
        said = failure(() -> System.load(folder + "/libneedy.so"));
        check(said, said.contains("library \"libgone.so\" not found"));

        System.load(folder + "/libguest.so");
        System.loadLibrary("guest"); // the same file, found by name
        System.load(folder + "/app.apk!/lib/arm64-v8a/libzipped.so");
        equal("from the archive", "ZIPPED text", zipped("text"));

        Main it = new Main();
        // often, so that compiled code calls them too where there is a compiler
        for (int n = 0; n < 30000; n++) {
            boolean last = n % 10000 == 9999;
            String a = named(true, (byte) -2, 'é', (short) -300, 123456789, -1234567890123L, 1.5f, -2.25, "text", -7, (byte) 100, 1e100);
            double c = critical(1, 2, 3, 4, 5, 6, 7, 8, 9, (byte) -10, 11.5f, (short) -12, 13L, 14.5, 15.5f, 16.5, 17.5f, 18.5, 19.5f, 20.5, 21.5f, 22.5, 23.5f, 'x', 25.5, 26);
            float g = floats(1, 2, 3, 4, 5, 6, 7, 8, 9.5f, (byte) -10, 11.5f, (short) -12, 13.5f);
            if (n % 100 != 0 && !last) continue;
            equal("named", EXPECTED, a);
            equal("on this", EXPECTED, it.namedOnThis(true, (byte) -2, 'é', (short) -300, 123456789, -1234567890123L, 1.5f, -2.25, "text", -7, (byte) 100, 1e100));
            equal("registered", EXPECTED, registered(true, (byte) -2, 'é', (short) -300, 123456789, -1234567890123L, 1.5f, -2.25, "text", -7, (byte) 100, 1e100));
            equal("registered on this", EXPECTED, it.registeredOnThis(true, (byte) -2, 'é', (short) -300, 123456789, -1234567890123L, 1.5f, -2.25, "text", -7, (byte) 100, 1e100));
            equal("fast", EXPECTED, fast(true, (byte) -2, 'é', (short) -300, 123456789, -1234567890123L, 1.5f, -2.25, "text", -7, (byte) 100, 1e100));
            double sum = 0;
            double[] values = {1, 2, 3, 4, 5, 6, 7, 8, 9, -10, 11.5, -12, 13, 14.5, 15.5, 16.5, 17.5, 18.5, 19.5, 20.5, 21.5, 22.5, 23.5, 'x', 25.5, 26};
            for (int i = 0; i < values.length; i++) sum += (i + 1) * values[i];
            equal("critical", sum, c);
            equal("floats", 1f + 4 + 9 + 16 + 25 + 36 + 49 + 64 + 9 * 9.5f - 100 + 11 * 11.5f - 144 + 13 * 13.5f, g);
        }
        check("yes", yes(true) && !yes(false));
        check("narrow results", aByte() == -3 && aChar() == 0xfffe && aShort() == -4);

        equal("calls", 9 * 6 + 6 + 2, it.calls(new Base() {
            public boolean vz(int a, double b) { return a == 1 && b == 2.0; }
        }));
        equal("narrow fields", "true -5 65000 -6 true -5 65000 -6", narrowFields() + "");

        equal("caught in the library", "java.lang.IllegalStateException: thrown 7", thrown());
        try {
            throwNew("from the library");
            check("nothing thrown", false);
        } catch (IllegalArgumentException e) {
            equal("thrown by the library", "from the library", e.getMessage());
        }
        check("own thread", ownThread());
        equal("calls from own thread", 2000, threadCalls);
        equal("C++", "caught bottom at 20, threads 8", cxx(20));
        equal("Android's libraries", 0, android());
        faults();
        equal("the library's own fault", 42, guestFault());
        faults();
        System.gc();
        System.out.println("ok " + checks);
    }
}
