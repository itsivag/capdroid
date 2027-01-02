package dev.apkbox.bridge;

import java.util.function.BiConsumer;
import java.util.function.Function;

/** microG 0.3.19 reads the proxy extras captured at query time, even after selection.
 * Its UPDATE_CURRENT pending intent can be reused for the same account. */
final class GoogleIdLaunch {
    private static final String ID = "com.google.android.libraries.identity.googleid.";
    private static final String PROXY = ID + "siwg.BUNDLE_KEY_";

    static void apply(String pkg, String activity, String caller, Function<String, String> retrieval,
                      Function<String, String> candidate, BiConsumer<String, String> put) {
        if (!"com.google.android.gms".equals(pkg)
                || !"org.microg.gms.auth.credentials.provider.SignInProxyActivity".equals(activity)) return;
        put.accept(PROXY + "CALLER_PACKAGE", caller);
        // Use only this selection. A missing nonce must clear any previous nonce.
        String client = value(retrieval, "SERVER_CLIENT_ID");
        String nonce = value(retrieval, "NONCE");
        put.accept(PROXY + "SERVER_CLIENT_ID", client != null ? client : value(candidate, "SERVER_CLIENT_ID"));
        put.accept(PROXY + "NONCE", nonce != null ? nonce : value(candidate, "NONCE"));
    }

    private static String value(Function<String, String> get, String key) {
        String standard = ID + "BUNDLE_KEY_";
        boolean button = (ID + "TYPE_GOOGLE_ID_TOKEN_SIWG_CREDENTIAL").equals(get.apply(standard + "GOOGLE_ID_TOKEN_SUBTYPE"));
        String value = get.apply((button ? PROXY : standard) + key);
        return value != null ? value : get.apply((button ? standard : PROXY) + key);
    }
}
