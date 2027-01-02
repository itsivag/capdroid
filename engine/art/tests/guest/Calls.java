/** Methods that the library calls: of each type, one of an object and one of the class. They answer only to the right arguments. */
public class Calls {
    static void right(boolean z, byte b, char c, short s, int i, long j, float f, double d, String t, int k, byte l, double m) {
        if (!Main.EXPECTED.equals(Main.all(z, b, c, s, i, j, f, d, t, k, l, m))) throw new AssertionError(Main.all(z, b, c, s, i, j, f, d, t, k, l, m));
    }
    public boolean vZ(boolean z, byte b, char c, short s, int i, long j, float f, double d, String t, int k, byte l, double m) {
        right(z, b, c, s, i, j, f, d, t, k, l, m);
        return true;
    }
    public static boolean sZ(boolean z, byte b, char c, short s, int i, long j, float f, double d, String t, int k, byte l, double m) {
        right(z, b, c, s, i, j, f, d, t, k, l, m);
        return true;
    }
    public byte vB(boolean z, byte b, char c, short s, int i, long j, float f, double d, String t, int k, byte l, double m) {
        right(z, b, c, s, i, j, f, d, t, k, l, m);
        return (byte) -100;
    }
    public static byte sB(boolean z, byte b, char c, short s, int i, long j, float f, double d, String t, int k, byte l, double m) {
        right(z, b, c, s, i, j, f, d, t, k, l, m);
        return (byte) -100;
    }
    public char vC(boolean z, byte b, char c, short s, int i, long j, float f, double d, String t, int k, byte l, double m) {
        right(z, b, c, s, i, j, f, d, t, k, l, m);
        return (char) 0xfffd;
    }
    public static char sC(boolean z, byte b, char c, short s, int i, long j, float f, double d, String t, int k, byte l, double m) {
        right(z, b, c, s, i, j, f, d, t, k, l, m);
        return (char) 0xfffd;
    }
    public short vS(boolean z, byte b, char c, short s, int i, long j, float f, double d, String t, int k, byte l, double m) {
        right(z, b, c, s, i, j, f, d, t, k, l, m);
        return (short) -30000;
    }
    public static short sS(boolean z, byte b, char c, short s, int i, long j, float f, double d, String t, int k, byte l, double m) {
        right(z, b, c, s, i, j, f, d, t, k, l, m);
        return (short) -30000;
    }
    public int vI(boolean z, byte b, char c, short s, int i, long j, float f, double d, String t, int k, byte l, double m) {
        right(z, b, c, s, i, j, f, d, t, k, l, m);
        return i + k;
    }
    public static int sI(boolean z, byte b, char c, short s, int i, long j, float f, double d, String t, int k, byte l, double m) {
        right(z, b, c, s, i, j, f, d, t, k, l, m);
        return i + k;
    }
    public long vJ(boolean z, byte b, char c, short s, int i, long j, float f, double d, String t, int k, byte l, double m) {
        right(z, b, c, s, i, j, f, d, t, k, l, m);
        return j * 3;
    }
    public static long sJ(boolean z, byte b, char c, short s, int i, long j, float f, double d, String t, int k, byte l, double m) {
        right(z, b, c, s, i, j, f, d, t, k, l, m);
        return j * 3;
    }
    public float vF(boolean z, byte b, char c, short s, int i, long j, float f, double d, String t, int k, byte l, double m) {
        right(z, b, c, s, i, j, f, d, t, k, l, m);
        return f * 100;
    }
    public static float sF(boolean z, byte b, char c, short s, int i, long j, float f, double d, String t, int k, byte l, double m) {
        right(z, b, c, s, i, j, f, d, t, k, l, m);
        return f * 100;
    }
    public double vD(boolean z, byte b, char c, short s, int i, long j, float f, double d, String t, int k, byte l, double m) {
        right(z, b, c, s, i, j, f, d, t, k, l, m);
        return m + d;
    }
    public static double sD(boolean z, byte b, char c, short s, int i, long j, float f, double d, String t, int k, byte l, double m) {
        right(z, b, c, s, i, j, f, d, t, k, l, m);
        return m + d;
    }
    public String vL(boolean z, byte b, char c, short s, int i, long j, float f, double d, String t, int k, byte l, double m) {
        right(z, b, c, s, i, j, f, d, t, k, l, m);
        return Main.all(z, b, c, s, i, j, f, d, t, k, l, m);
    }
    public static String sL(boolean z, byte b, char c, short s, int i, long j, float f, double d, String t, int k, byte l, double m) {
        right(z, b, c, s, i, j, f, d, t, k, l, m);
        return Main.all(z, b, c, s, i, j, f, d, t, k, l, m);
    }
    public void vV(boolean z, byte b, char c, short s, int i, long j, float f, double d, String t, int k, byte l, double m) {
        Main.note(z, b, c, s, i, j, f, d, t, k, l, m);
    }
}
