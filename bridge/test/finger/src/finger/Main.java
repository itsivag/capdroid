package finger;

import static android.hardware.biometrics.BiometricManager.Authenticators.*;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Intent;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.hardware.fingerprint.FingerprintManager;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Log;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.function.Consumer;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** One button for each thing to try. What comes back goes to the log. */
public class Main extends Activity {
    interface Try { void run() throws Exception; }
    private LinearLayout list;
    private CancellationSignal cancel;
    private int pauses;

    static void say(String what) { Log.i("FINGER", ": " + what); }

    private void on(String name, Try what) {
        Button it = new Button(this);
        it.setText(name);
        it.setAllCaps(false);
        it.setOnClickListener(view -> {
            try {
                what.run();
            } catch (Exception e) {
                say(name + " threw " + e);
            }
        });
        list.addView(it);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        ScrollView all = new ScrollView(this);
        all.setFitsSystemWindows(true);
        all.addView(list);
        setContentView(all);
        on("t-state", this::state);
        on("t-strong", () -> ask(BIOMETRIC_STRONG, null));
        on("t-either", () -> ask(BIOMETRIC_WEAK | DEVICE_CREDENTIAL, null));
        on("t-lock", () -> ask(DEVICE_CREDENTIAL, null));
        on("t-signal", () -> { ask(BIOMETRIC_STRONG, null); list.postDelayed(() -> cancel.cancel(), 700); });
        on("t-at-once", () -> { ask(BIOMETRIC_STRONG, null); cancel.cancel(); });
        on("t-twice", () -> { ask(BIOMETRIC_STRONG, null); ask(BIOMETRIC_STRONG, null); });
        on("t-old", this::old);
        on("t-confirm", () -> startActivityForResult(getSystemService(KeyguardManager.class).createConfirmDeviceCredentialIntent("Who is it", "Show it"), 7));
        on("t-cipher", this::cipher);
        on("t-sign", this::sign);
        on("t-time", this::time);
        on("t-free", this::free);
        on("t-x", () -> startActivity(new Intent().setClassName(this, "finger.X")));
        say("ready");
    }

    @Override protected void onPause() { super.onPause(); pauses++; }

    @Override protected void onActivityResult(int request, int result, Intent data) { say("result " + request + " " + result); }

    private void state() {
        BiometricManager it = getSystemService(BiometricManager.class);
        KeyguardManager lock = getSystemService(KeyguardManager.class);
        FingerprintManager old = getSystemService(FingerprintManager.class);
        say("can " + it.canAuthenticate(BIOMETRIC_STRONG) + " " + it.canAuthenticate(BIOMETRIC_WEAK) + " " + it.canAuthenticate(DEVICE_CREDENTIAL) + " " + it.canAuthenticate(BIOMETRIC_STRONG | DEVICE_CREDENTIAL)
                + ", old " + old.isHardwareDetected() + " " + old.hasEnrolledFingerprints() + ", secure " + lock.isDeviceSecure() + " " + lock.isKeyguardSecure() + ", locked " + lock.isDeviceLocked() + " " + lock.isKeyguardLocked()
                + ", feature " + getPackageManager().hasSystemFeature("android.hardware.fingerprint") + " " + getPackageManager().hasSystemFeature("android.software.secure_lock_screen")
                + ", intent " + (lock.createConfirmDeviceCredentialIntent("a", "b") != null) + ", pauses " + pauses);
        try {
            say("invalid " + it.canAuthenticate(0xfff));
        } catch (SecurityException e) {
            say("invalid SecurityException");
        }
    }

    private void ask(int with, BiometricPrompt.CryptoObject crypto) { ask(with, crypto, result -> {}); }

    private void ask(int with, BiometricPrompt.CryptoObject crypto, Consumer<BiometricPrompt.CryptoObject> then) {
        cancel = new CancellationSignal();
        BiometricPrompt.Builder it = new BiometricPrompt.Builder(this).setTitle("Log in").setSubtitle("With your finger").setDescription("To see your notes").setAllowedAuthenticators(with);
        if ((with & DEVICE_CREDENTIAL) == 0) it.setNegativeButton("Use password", getMainExecutor(), (dialog, which) -> say("negative"));
        BiometricPrompt.AuthenticationCallback back = new BiometricPrompt.AuthenticationCallback() {
            @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                say("passed " + result.getAuthenticationType() + " " + (result.getCryptoObject() == crypto));
                then.accept(result.getCryptoObject());
            }
            @Override public void onAuthenticationError(int code, CharSequence words) { say("error " + code + " " + words); }
            @Override public void onAuthenticationFailed() { say("failed"); }
        };
        if (crypto == null) it.build().authenticate(cancel, getMainExecutor(), back);
        else it.build().authenticate(crypto, cancel, getMainExecutor(), back);
    }

    @SuppressWarnings("deprecation") private void old() {
        cancel = new CancellationSignal();
        getSystemService(FingerprintManager.class).authenticate(null, cancel, 0, new FingerprintManager.AuthenticationCallback() {
            @Override public void onAuthenticationSucceeded(FingerprintManager.AuthenticationResult result) { say("old passed"); }
            @Override public void onAuthenticationError(int code, CharSequence words) { say("old error " + code + " " + words); }
        }, null);
    }

    // Keys

    private static KeyGenParameterSpec.Builder key(String name, int purposes, int seconds) {
        return new KeyGenParameterSpec.Builder(name, purposes).setUserAuthenticationRequired(true).setUserAuthenticationParameters(seconds, seconds == 0 ? KeyProperties.AUTH_BIOMETRIC_STRONG : KeyProperties.AUTH_BIOMETRIC_STRONG | KeyProperties.AUTH_DEVICE_CREDENTIAL)
                .setBlockModes("GCM").setEncryptionPaddings("NoPadding").setDigests("SHA-256");
    }

    private static SecretKey secret(KeyGenParameterSpec spec) throws Exception {
        KeyGenerator it = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        it.init(spec);
        it.generateKey();
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        return (SecretKey) store.getKey(spec.getKeystoreAlias(), null);
    }

    private static String cause(Throwable e) { return e.getClass().getSimpleName() + (e.getCause() == null ? "" : " by " + e.getCause().getClass().getSimpleName()); }

    private void cipher() throws Exception {
        SecretKey key = secret(key("each", KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT, 0).build());
        Cipher out = Cipher.getInstance("AES/GCM/NoPadding");
        out.init(Cipher.ENCRYPT_MODE, key);
        try {
            out.doFinal(new byte[4]);
            say("cipher works without the user");
        } catch (Exception e) {
            say("cipher before: " + cause(e));
        }
        out.init(Cipher.ENCRYPT_MODE, key);
        Cipher other = Cipher.getInstance("AES/GCM/NoPadding");     // open at the same time, but not what the user is asked for
        other.init(Cipher.ENCRYPT_MODE, key);
        ask(BIOMETRIC_STRONG, new BiometricPrompt.CryptoObject(out), crypto -> {
            try {
                try {
                    other.doFinal(new byte[4]);
                    say("another cipher works too");
                } catch (Exception e) {
                    say("cipher other: " + cause(e));
                }
                byte[] hidden = crypto.getCipher().doFinal("secret".getBytes());
                say("cipher after: " + hidden.length);
                try {
                    crypto.getCipher().init(Cipher.ENCRYPT_MODE, key);
                    crypto.getCipher().doFinal(new byte[4]);
                    say("cipher works twice");
                } catch (Exception e) {
                    say("cipher again: " + cause(e));
                }
                Cipher in = Cipher.getInstance("AES/GCM/NoPadding");
                in.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, java.util.Arrays.copyOf(out.getIV(), 12)));
                say("cipher opened: " + (in.getIV() != null));
            } catch (Exception e) {
                say("cipher failed: " + cause(e));
            }
        });
    }

    private void sign() throws Exception {
        KeyPairGenerator it = KeyPairGenerator.getInstance("EC", "AndroidKeyStore");
        it.initialize(key("pair", KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY, 0).build());
        java.security.KeyPair pair = it.generateKeyPair();
        Signature sign = Signature.getInstance("SHA256withECDSA");
        sign.initSign((PrivateKey) pair.getPrivate());
        try {
            sign.update(new byte[3]);   // Android may keep these few until the end
            sign.sign();
            say("sign works without the user");
        } catch (Exception e) {
            say("sign before: " + cause(e));
        }
        sign.initSign(pair.getPrivate());
        ask(BIOMETRIC_STRONG, new BiometricPrompt.CryptoObject(sign), crypto -> {
            try {
                crypto.getSignature().update(new byte[3]);
                byte[] done = crypto.getSignature().sign();
                Signature check = Signature.getInstance("SHA256withECDSA");
                check.initVerify(pair.getPublic());
                check.update(new byte[3]);
                say("sign after: " + check.verify(done));
            } catch (Exception e) {
                say("sign failed: " + cause(e));
            }
        });
    }

    private SecretKey timed;

    private void time() throws Exception {
        if (timed == null) timed = secret(key("timed", KeyProperties.PURPOSE_ENCRYPT, 3).build());
        try {
            Cipher it = Cipher.getInstance("AES/GCM/NoPadding");
            it.init(Cipher.ENCRYPT_MODE, timed);
            say("time: " + it.doFinal(new byte[4]).length);
        } catch (Exception e) {
            say("time: " + cause(e));
        }
    }

    /** Keys that do not need the user work as always. */
    private void free() throws Exception {
        SecretKey key = secret(new KeyGenParameterSpec.Builder("free", KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT).setBlockModes("GCM", "CBC").setEncryptionPaddings("NoPadding", "PKCS7Padding").build());
        String all = "";
        for (String way : new String[] {"AES/GCM/NoPadding", "AES/CBC/PKCS7Padding"}) {
            Cipher it = Cipher.getInstance(way);
            it.init(Cipher.ENCRYPT_MODE, key);
            byte[] first = it.update(new byte[40]), hidden = it.doFinal(new byte[5]);
            byte[] whole = new byte[(first == null ? 0 : first.length) + hidden.length];
            if (first != null) System.arraycopy(first, 0, whole, 0, first.length);
            System.arraycopy(hidden, 0, whole, whole.length - hidden.length, hidden.length);
            Cipher back = Cipher.getInstance(way);
            back.init(Cipher.DECRYPT_MODE, key, it.getParameters());
            all += back.doFinal(whole).length + " ";
        }
        KeyGenerator mac = KeyGenerator.getInstance("HmacSHA256", "AndroidKeyStore");
        mac.init(new KeyGenParameterSpec.Builder("mac", KeyProperties.PURPOSE_SIGN).build());
        Mac it = Mac.getInstance("HmacSHA256");
        it.init(mac.generateKey());
        it.update(new byte[9]);
        KeyPairGenerator rsa = KeyPairGenerator.getInstance("RSA", "AndroidKeyStore");
        rsa.initialize(new KeyGenParameterSpec.Builder("rsa", KeyProperties.PURPOSE_DECRYPT | KeyProperties.PURPOSE_ENCRYPT).setDigests("SHA-256", "SHA-1").setEncryptionPaddings("PKCS1Padding").build());
        java.security.KeyPair pair = rsa.generateKeyPair();
        Cipher out = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        out.init(Cipher.ENCRYPT_MODE, pair.getPublic());
        byte[] hidden = out.doFinal(new byte[7]);
        Cipher in = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        in.init(Cipher.DECRYPT_MODE, pair.getPrivate());
        say("free " + all + it.doFinal().length + " " + in.doFinal(hidden).length);
    }
}
