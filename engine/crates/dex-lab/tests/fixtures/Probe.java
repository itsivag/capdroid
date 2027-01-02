/** Owned, dependency-free test methods; compiled to a real DEX by D8. */
public final class Probe {
    public static int answer() { return 42; }
    public static int compute(int a, int b) { return (a + b) * 3 - 7; }
    public static int choose(int a) { return a < 0 ? -a : a + 5; }
    public static int divide(int a, int b) { return a / b; }
    public static int notSupported(String value) { return value.length(); }
}
