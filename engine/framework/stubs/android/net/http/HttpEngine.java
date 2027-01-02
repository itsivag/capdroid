package android.net.http;

/** Stands in for the Cronet module, which is not built. */
public abstract class HttpEngine {
    public static void preload() {
        throw new UnsupportedOperationException("HttpEngine is not built");
    }
}
