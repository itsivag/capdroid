package dev.apkbox.bridge;

/** AccountManager's matching-signer default, limited to the bundled microG pair.
 * This never overrides an explicit account visibility decision. */
final class CompanionAccess {
    static final String STORE = "com.android.vending";
    static final String PLAY = "oauth2:https://www.googleapis.com/auth/googleplay";

    static boolean paired(String owner, String client, boolean ownerSigned, boolean clientSigned) {
        return "com.google.android.gms".equals(owner) && STORE.equals(client) && ownerSigned && clientSigned;
    }

    static boolean visible(String type, boolean paired, int visibility) {
        // AccountManager.VISIBILITY_UNDEFINED, VISIBLE and USER_MANAGED_VISIBLE.
        return "com.google".equals(type) && paired && (visibility == 0 || visibility == 1 || visibility == 2);
    }

    static boolean tokenAllowed(String type, String scope, boolean paired, int visibility, boolean exists) {
        return exists && PLAY.equals(scope) && visible(type, paired, visibility);
    }
}
