package dev.apkbox.bridge;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

// Host JVM test. Compile with GoogleIdLaunch.java, run dev.apkbox.bridge.GoogleIdLaunchTest.
public final class GoogleIdLaunchTest {
    static final String GMS = "com.google.android.gms";
    static final String ACTIVITY = "org.microg.gms.auth.credentials.provider.SignInProxyActivity";
    static final String ID = "com.google.android.libraries.identity.googleid.";
    static final String BASE = ID + "BUNDLE_KEY_", SIWG = ID + "siwg.BUNDLE_KEY_";
    static void check(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) throw new AssertionError("Unexpected proxy extra");
    }
    public static void main(String[] args) {
        Map<String, String> extras = new HashMap<>();
        extras.put(SIWG + "ACCOUNT_NAME", "selected");
        extras.put(SIWG + "CALLER_PACKAGE", "");
        Map<String, String> query = Map.of(BASE + "SERVER_CLIENT_ID", "candidate");
        Map<String, String> first = Map.of(BASE + "SERVER_CLIENT_ID", "first", BASE + "NONCE", "challenge",
                SIWG + "CALLER_PACKAGE", "untrusted");
        GoogleIdLaunch.apply(GMS, ACTIVITY, "app.one", first::get, query::get, extras::put);
        check("app.one", extras.get(SIWG + "CALLER_PACKAGE"));
        check("first", extras.get(SIWG + "SERVER_CLIENT_ID"));
        check("challenge", extras.get(SIWG + "NONCE"));

        Map<String, String> second = Map.of(BASE + "GOOGLE_ID_TOKEN_SUBTYPE", ID + "TYPE_GOOGLE_ID_TOKEN_SIWG_CREDENTIAL",
                SIWG + "SERVER_CLIENT_ID", "second", BASE + "SERVER_CLIENT_ID", "wrong");
        GoogleIdLaunch.apply(GMS, ACTIVITY, "app.two", second::get, query::get, extras::put);
        check("app.two", extras.get(SIWG + "CALLER_PACKAGE"));
        check("second", extras.get(SIWG + "SERVER_CLIENT_ID"));
        check(null, extras.get(SIWG + "NONCE"));
        check("selected", extras.get(SIWG + "ACCOUNT_NAME"));

        GoogleIdLaunch.apply(GMS, ACTIVITY, "app.three", k -> null, query::get, extras::put);
        check("candidate", extras.get(SIWG + "SERVER_CLIENT_ID"));
        GoogleIdLaunch.apply(GMS, ACTIVITY, "app.four", k -> null, k -> null, extras::put);
        check(null, extras.get(SIWG + "SERVER_CLIENT_ID"));
        extras.clear();
        GoogleIdLaunch.apply("unrelated", ACTIVITY, "app", first::get, query::get, extras::put);
        GoogleIdLaunch.apply(GMS, "other.Activity", "app", first::get, query::get, extras::put);
        check(0, extras.size());
    }
}
