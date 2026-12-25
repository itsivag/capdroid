package dev.apkbox.bridge;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.FeatureInfo;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The fingerprint sensor and the screen lock. As on Android's emulator, a press on a button stands for the finger: Android's
 * prompt (FingerSheet) appears over the app, and nothing but the user's press on it succeeds. The Mac's own Touch ID is not asked.
 * Without the sensor (capdroid fingerprint off) the phone still has its screen lock, so keys and apps that need one go on.
 */
final class Finger {
    static final int STRONG = 0xf, WEAK = 0xff, LOCK = 0x8000, IDENTITY = 1 << 16;          // BiometricManager.Authenticators
    static final int BY_LOCK = 1, BY_FINGER = 2;                                            // how the user passed
    private static final int CANCELED = 5, USER_CANCELED = 10, NO_SENSOR = 12, NOT_ACTIVE = 20;    // BiometricConstants
    private static final int NEGATIVE = 2, MORE = 8, FALLBACK = 20;                         // BiometricPrompt.DISMISSED_REASON_…
    private static final int NONE = 0, FINGERPRINT = 2;                                     // which kind of sensor reports an error
    private static final Object DONE = Bars.DONE;
    static final Handler main = new Handler(Looper.getMainLooper());

    private static boolean installed;
    private static boolean sensor;

    static void install() {
        sensor = !"off".equals(System.getenv("APKBOX_FINGERPRINT"));
        Hooks.service("auth", "android.hardware.biometrics.IAuthService", Finger::auth);
        Hooks.service(Context.FINGERPRINT_SERVICE, "android.hardware.fingerprint.IFingerprintService", Finger::old);
        Hooks.service("trust", "android.app.trust.ITrustManager", (method, args) -> method.getName().equals("isDeviceSecure") ? (Object) true : null);
        installed = true;
        Thread table = new Thread(Finger::tellFeatures, "apkbox-features");
        table.setDaemon(true);
        table.start();
        Keys.install();
    }

    /** The app's own process has a table of Android's features too, which it gets just before it loads the app. */
    private static void tellFeatures() {
        try {
            Class<?> type = Hidden.type("android.content.pm.SystemFeaturesCache");
            while (!(Boolean) Hidden.run(type, "hasInstance")) Thread.sleep(1);
            int[] versions = (int[]) Hidden.get(type, "mSdkFeatureVersions", Hidden.run(type, "getInstance"));
            for (String name : new String[] {PackageManager.FEATURE_SECURE_LOCK_SCREEN, PackageManager.FEATURE_FINGERPRINT}) {
                int at = (Integer) Hidden.run(PackageManager.class, "maybeGetSdkFeatureIndex", name);
                if (at >= 0 && has(name)) versions[at] = 0;
            }
        } catch (LinkageError | RuntimeException | InterruptedException e) { // another version of Android, which asks the package manager
            Bridge.log("the table of features stays as it is", e);
        }
    }

    /** For KeyguardManager.isKeyguardSecure. */
    static Object locks() { return installed ? true : null; }

    static boolean has(String feature) {
        return installed && (feature.equals(PackageManager.FEATURE_SECURE_LOCK_SCREEN) || sensor && feature.equals(PackageManager.FEATURE_FINGERPRINT));
    }

    /** Adds them to the phone's list of features, a ParceledListSlice. */
    static Object addTo(Object features) {
        List<FeatureInfo> all = new ArrayList<>();
        for (Object each : (List<?>) Hidden.run(features, "getList")) all.add((FeatureInfo) each);
        for (String name : new String[] {PackageManager.FEATURE_SECURE_LOCK_SCREEN, PackageManager.FEATURE_FINGERPRINT}) {
            if (!has(name) || all.stream().anyMatch(it -> name.equals(it.name))) continue;
            FeatureInfo feature = new FeatureInfo();
            feature.name = name;
            all.add(feature);
        }
        return Hidden.make(features.getClass(), all);
    }

    // What apps ask

    private static Object auth(Method method, Object[] args) {
        switch (method.getName()) {
            case "canAuthenticate":     // app, user, authenticators, display
                allowed();
                return can(valid((Integer) args[2]));
            case "authenticate":        // token, operation of a key, user, receiver, app, what to show
                allowed();
                return prompt((Long) args[1], args[3], args[5]);
            case "cancelAuthentication":
                cancel((Long) args[2], CANCELED);
                return DONE;
            case "hasEnrolledBiometrics": return sensor;
            case "getLastAuthenticationTime": {
                int of = (Integer) args[1];
                return Keys.last((of & LOCK) != 0, (of & STRONG) == STRONG);
            }
            case "getSensorProperties": return sensors(false);
            case "getButtonLabel": return words(first(args, 2), "app_setting_name");
            case "getSettingName": return words(first(args, 2), "app_setting_name");
            case "getPromptMessage": return words(first(args, 2), "dialog_default_subtitle");
            default: return null;
        }
    }

    private static int first(Object[] args, int at) { return args[at] instanceof Integer ? (Integer) args[at] : 0; }

    private static void allowed() {
        Context app = Hidden.app();
        if (app == null || app.checkSelfPermission("android.permission.USE_FINGERPRINT") == PackageManager.PERMISSION_GRANTED) return;
        app.enforceCallingOrSelfPermission("android.permission.USE_BIOMETRIC", "Must have USE_BIOMETRIC permission");
    }

    private static int valid(int authenticators) {
        int biometric = authenticators & 0x7fff;
        if (authenticators != 0 && ((authenticators & ~(LOCK | IDENTITY | 0x7fff)) != 0 || biometric != STRONG && biometric != WEAK && (biometric != 0 || (authenticators & (LOCK | IDENTITY)) == 0))) {
            throw new SecurityException("Invalid authenticator configuration");
        }
        return authenticators == 0 ? WEAK : authenticators;
    }

    /** 0 if the user can pass one of these, or why not. */
    private static int can(int authenticators) {
        if (sensor && (authenticators & 0x7fff) != 0 || (authenticators & LOCK) != 0) return 0;
        return (authenticators & 0x7fff) == 0 ? NOT_ACTIVE : NO_SENSOR;
    }

    private static CharSequence words(int authenticators, String what) {
        boolean finger = sensor && (authenticators & 0x7fff) != 0, lock = (authenticators & LOCK) != 0;
        return finger || lock ? string((finger ? lock ? "fingerprint_or_screen_lock_" : "fingerprint_" : "screen_lock_") + what) : null;
    }

    /** One of Android's own words, in the phone's language. */
    static String string(String name) {
        int id = android.content.res.Resources.getSystem().getIdentifier(name, "string", "android");
        return id == 0 ? "" : android.content.res.Resources.getSystem().getString(id);
    }

    private static List<Object> sensors(boolean inside) {
        List<Object> all = new ArrayList<>();
        if (!sensor) return all;
        Object it = Hidden.make(Hidden.type("android.hardware.fingerprint.FingerprintSensorPropertiesInternal"), 0, 2, 5, new ArrayList<>(), 1, false); // strong, at most 5 fingers, on the back
        all.add(inside ? it : Hidden.run(Hidden.type("android.hardware.biometrics.SensorProperties"), "from", it));
        return all;
    }

    /** FingerprintManager, which apps used before Android 9. */
    private static Object old(Method method, Object[] args) {
        switch (method.getName()) {
            case "isHardwareDetected":
            case "isHardwareDetectedDeprecated":
            case "hasEnrolledFingerprints":
            case "hasEnrolledFingerprintsDeprecated": return sensor;
            case "getSensorPropertiesInternal": return sensors(true);
            case "getEnrolledFingerprints": {
                List<Object> all = new ArrayList<>();
                if (sensor) all.add(finger());
                return all;
            }
            case "authenticate": {      // token, operation of a key, receiver, options
                allowed();
                Ask it = new Ask();
                it.operation = (Long) args[1];
                it.authenticators = STRONG;
                it.old = args[2];
                it.start(sensor ? 0 : NO_SENSOR);
                return it.id;
            }
            case "cancelAuthentication":
                cancel((Long) args[3], CANCELED);
                return DONE;
            default: return null;
        }
    }

    private static Object finger() { return Hidden.make(Hidden.type("android.hardware.fingerprint.Fingerprint"), "Finger 1", 1, 0L); }

    private static long prompt(long operation, Object receiver, Object info) {
        Ask it = new Ask();
        int wanted = (Integer) Hidden.run(info, "getAuthenticators");
        boolean lock = (Boolean) Hidden.run(info, "isDeviceCredentialAllowed"); // the way before Android 11
        it.authenticators = valid(wanted) | (lock ? LOCK : 0);
        it.operation = operation;
        it.receiver = receiver;
        it.title = text(info, "getTitle");
        it.subtitle = text(info, "getSubtitle");
        it.description = text(info, "getDescription");
        it.negative = text(info, "getNegativeButtonText");
        if (it.title == null && (Boolean) Hidden.run(info, "isUseDefaultTitle")) it.title = string("biometric_dialog_default_title");
        if (it.subtitle == null && (Boolean) Hidden.run(info, "isUseDefaultSubtitle")) it.subtitle = words(it.authenticators, "dialog_default_subtitle");
        Object content = Hidden.run(info, "getContentView");
        if (content != null) {
            if (text(content, "getDescription") != null) it.lines.add(text(content, "getDescription"));
            if (content.getClass().getSimpleName().equals("PromptVerticalListContentView")) {
                for (Object each : (List<?>) Hidden.run(content, "getListItems")) {
                    it.lines.add((each.getClass().getSimpleName().endsWith("BulletedText") ? "• " : "") + text(each, "getText"));
                }
            } else {
                it.more = true;
            }
        }
        try {
            for (Object each : (List<?>) Hidden.run(info, "getFallbackOptions")) it.others.add(text(each, "getText"));
        } catch (AssertionError e) {
            // since Android 17
        }
        it.start(can(it.authenticators));
        return it.id;
    }

    private static CharSequence text(Object of, String what) {
        CharSequence it = (CharSequence) Hidden.run(of, what);
        return it == null || it.length() == 0 ? null : it;
    }

    // One question at a time

    private static long ids;
    private static Ask now;     // the main thread's

    static final class Ask {
        final long id;
        int authenticators;
        long operation;
        CharSequence title, subtitle, description, negative;
        final List<CharSequence> lines = new ArrayList<>(), others = new ArrayList<>();
        boolean more;
        Object receiver, old;                       // who waits: the prompt's, or FingerprintManager's
        java.util.function.IntConsumer then;        // or we ourselves
        private FingerSheet sheet;
        private boolean over;

        Ask() { synchronized (Finger.class) { id = ++ids; } }

        boolean finger() { return sensor && (authenticators & 0x7fff) != 0; }
        boolean lock() { return (authenticators & LOCK) != 0; }

        /** The answers come later, as from another process: the app is not ready for them while it still asks. */
        void start(int error) {
            main.post(() -> {
                if (error != 0) {
                    over = true;
                    error(NONE, error);
                    return;
                }
                if (over) return;
                if (now != null) now.fail(CANCELED);    // the sensor has one user at a time
                if (!visible()) {
                    fail(CANCELED);
                    return;
                }
                now = this;
                try {
                    sheet = new FingerSheet(this);
                    sheet.show();
                } catch (RuntimeException e) {
                    Bridge.log("could not show the fingerprint prompt", e);
                    fail(CANCELED);
                    return;
                }
                watch();
            });
        }

        /** Android takes the prompt away when the app is not to be seen anymore. */
        private void watch() {
            if (over) return;
            if (!visible()) fail(old != null ? CANCELED : USER_CANCELED);
            else main.postDelayed(this::watch, 200);
        }

        /** Whether it was still open, and is no more. */
        private boolean end() {
            if (over) return false;
            over = true;
            if (now == this) now = null;
            if (sheet != null) sheet.close();
            return true;
        }

        void pass(int how) {
            if (!end()) return;
            Keys.passed(how, operation);
            if (receiver != null) Hidden.run(receiver, "onAuthenticationSucceeded", how);
            else if (old != null) Hidden.run(old, "onAuthenticationSucceeded", Finger.finger(), 0, true);
            else then.accept(how);
        }

        void leave() { fail(old != null ? CANCELED : USER_CANCELED); }
        void fail(int error) { if (end()) error(finger() ? FINGERPRINT : NONE, error); }
        void refuse() { dismiss(NEGATIVE); }
        void more() { dismiss(MORE); }
        void other(int index) { dismiss(FALLBACK + index); }

        private void dismiss(int reason) {
            if (receiver == null) fail(USER_CANCELED);
            else if (end()) Hidden.run(receiver, "onDialogDismissed", reason);
        }

        private void error(int from, int error) {
            if (receiver != null) Hidden.run(receiver, "onError", from, error, 0);
            else if (old != null) Hidden.run(old, "onError", error, 0);
            else then.accept(0);
        }
    }

    private static void cancel(long id, int error) {
        main.post(() -> { if (now != null && now.id == id) now.fail(error); });
    }

    /** Whether one sees an activity of this app. */
    private static boolean visible() {
        for (Object each : ((Map<?, ?>) Hidden.get(Hidden.thread, "mActivities", Hidden.process())).values()) {
            if (Hidden.get(each.getClass(), "activity", each) != null && !(Boolean) Hidden.get(each.getClass(), "stopped", each)) return true;
        }
        return false;
    }

    // KeyguardManager.createConfirmDeviceCredentialIntent

    static boolean takes(Intent intent) { return installed && "android.app.action.CONFIRM_DEVICE_CREDENTIAL".equals(intent.getAction()); }

    static int confirm(String from, Intent intent, IBinder source, String who, int code) {
        String key = "lock-" + System.nanoTime();
        Chooser.sheets.put(key, activity -> {
            Ask it = new Ask();
            it.authenticators = WEAK | LOCK;
            it.title = intent.getCharSequenceExtra("android.app.extra.TITLE");
            it.description = intent.getCharSequenceExtra("android.app.extra.DESCRIPTION");
            if (it.title == null || it.title.length() == 0) it.title = string("biometric_dialog_default_title");
            it.then = how -> {
                activity.setResult(how != 0 ? Activity.RESULT_OK : Activity.RESULT_CANCELED);
                activity.finish();
            };
            shown(activity, it);
        });
        Chooser.watch();
        return Activities.sheet(from, source, who, code, key);
    }

    /** The activity is only being created here; it is there a moment later. */
    private static void shown(Activity activity, Ask it) {
        if (activity.isFinishing()) return;
        if (activity.getWindow().getDecorView().isAttachedToWindow()) it.start(0);
        else main.postDelayed(() -> shown(activity, it), 20);
    }
}
