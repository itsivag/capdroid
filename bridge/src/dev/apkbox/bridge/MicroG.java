package dev.apkbox.bridge;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.List;

/**
 * Google's client library uses Play services only if they carry Google's signature. microG replaces Play services and
 * names the signature to show in its manifest. As in LineageOS, only packages that microG's developers signed get it.
 */
final class MicroG {
    private static final List<String> apps = Arrays.asList("com.google.android.gms", "com.android.vending");
    private static final String developers = "9bd06727e62796c0130eb6dab39b73157451582cbd138e86c468acc395d14165"; // SHA-256

    private static final String KEYBOARD = "com.google.android.inputmethod.latin";

    /**
     * Whether this is a request of the keyboard to microG, which does not run. The engine has Gboard in every app, also on the home screen, and
     * it asks for Play services by itself. That alone does not start them, or they would run all the time: for Gboard it is as if there were none.
     * `args` are those of the call, one of which is the name of who calls.
     */
    static boolean sleeps(String app, Object[] args) {
        return apps.contains(app) && Arrays.asList(args).contains(KEYBOARD) && !KEYBOARD.equals(Hidden.self()) && Bridge.bus.to(app) == null;
    }

    static boolean wants(PackageInfo info) {
        if (!apps.contains(info.packageName)) return false;
        Signature[] real = info.signatures != null ? info.signatures : info.signingInfo != null ? info.signingInfo.getApkContentsSigners() : null;
        if (real == null || real.length != 1) return false; // the caller did not ask for signatures
        try {
            StringBuilder hex = new StringBuilder();
            for (byte each : MessageDigest.getInstance("SHA-256").digest(real[0].toByteArray())) hex.append(String.format("%02x", each));
            return hex.toString().equals(developers);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    static void sign(PackageInfo info, ApplicationInfo manifest) {
        String shown = manifest == null || manifest.metaData == null ? null : manifest.metaData.getString("fake-signature");
        if (shown == null) return;
        Signature signature = new Signature(shown);
        if (info.signatures != null) info.signatures = new Signature[] {signature};
        if (info.signingInfo != null) info.signingInfo = new SigningInfo(info.signingInfo.getSchemeVersion(), Arrays.asList(signature), null, null);
    }
}
