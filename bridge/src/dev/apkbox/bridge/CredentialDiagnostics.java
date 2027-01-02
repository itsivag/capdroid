package dev.apkbox.bridge;

import android.credentials.Credential;
import android.credentials.CredentialOption;
import android.os.Bundle;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Privacy-preserving consistency checks, not cryptographic verification.
 * Only match/mismatch/presence statuses leave this method; never log a JWT,
 * its claims, account identifiers, OAuth client IDs, nonces, or signatures.
 * These diagnostics must not modify the credential or the result. */
final class CredentialDiagnostics {
    private static final String PREFIX = "com.google.android.libraries.identity.googleid.";

    private static String requestValue(Bundle data, String name) {
        String value = data.getString(PREFIX + "BUNDLE_KEY_" + name);
        return value == null ? data.getString(PREFIX + "siwg.BUNDLE_KEY_" + name) : value;
    }

    static String describe(Credential credential, List<CredentialOption> options) {
        try {
            String jwt = credential.getData().getString(PREFIX + "BUNDLE_KEY_ID_TOKEN");
            if (jwt == null || jwt.isEmpty()) return "id-token=missing";
            String[] parts = jwt.split("\\.", -1);
            if (parts.length != 3 || parts[2].isEmpty() || parts[1].length() > 65536) return "id-token=not-signed-jwt-shaped";
            JSONObject header = object(parts[0]);
            JSONObject claims = object(parts[1]);
            String issuer = claims.optString("iss", "");
            boolean googleIssuer = issuer.equals("https://accounts.google.com") || issuer.equals("accounts.google.com");
            long now = System.currentTimeMillis() / 1000L, expires = claims.optLong("exp", -1);
            String expiry = expires < 0 ? "missing" : expires <= now ? "expired" : "current";
            boolean subject = !claims.optString("sub", "").isEmpty();
            boolean signingAlgorithm = !header.optString("alg", "none").equalsIgnoreCase("none");
            boolean audienceRequested = false, audienceMatched = false;
            boolean nonceRequested = false, nonceMatched = false;
            for (CredentialOption option : options) {
                if (!credential.getType().equals(option.getType())) continue;
                Bundle data = option.getCredentialRetrievalData();
                String client = requestValue(data, "SERVER_CLIENT_ID");
                String nonce = requestValue(data, "NONCE");
                if (client != null && !client.isEmpty()) {
                    audienceRequested = true;
                    audienceMatched |= audience(claims, client);
                }
                if (nonce != null && !nonce.isEmpty()) {
                    nonceRequested = true;
                    nonceMatched |= nonce.equals(claims.optString("nonce", ""));
                }
            }
            return "id-token=jwt-shaped issuer=" + (googleIssuer ? "google" : "unexpected")
                    + " signing-algorithm=" + (signingAlgorithm ? "present" : "missing")
                    + " subject=" + (subject ? "present" : "missing")
                    + " expiry=" + expiry
                    + " audience=" + (audienceRequested ? audienceMatched ? "matches-request" : "mismatch" : "not-specified")
                    + " nonce=" + (nonceRequested ? nonceMatched ? "matches-request" : claims.has("nonce") ? "mismatch" : "missing" : "not-requested");
        } catch (Exception e) {
            // Exception messages can contain claim values or fragments of the token.
            return "id-token=diagnostic-unavailable";
        }
    }

    private static JSONObject object(String value) throws Exception {
        if (value.length() > 65536) throw new IllegalArgumentException();
        return new JSONObject(new String(Base64.decode(value, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING), StandardCharsets.UTF_8));
    }

    private static boolean audience(JSONObject claims, String expected) {
        Object audience = claims.opt("aud");
        if (expected.equals(audience)) return true;
        if (audience instanceof JSONArray) {
            JSONArray values = (JSONArray) audience;
            for (int i = 0; i < values.length(); i++) if (expected.equals(values.optString(i))) return true;
        }
        return false;
    }
}
