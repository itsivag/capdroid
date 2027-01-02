package dev.apkbox.bridge;

import android.content.res.Resources;
import android.media.MediaRoute2Info;
import android.media.RoutingSessionInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Looper;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Answers at once for services this phone does not have. Android's side in the app hands these a receiver and waits for it, up to
 * 5 seconds for autofill, 15 for the geocoder and 60 for the text classifier, often on the main thread. apksim's empty stand-ins never answer.
 */
final class Answers {
    private static final Object DONE = Bars.DONE;

    static void install() {
        with("autofill", "android.view.autofill.IAutoFillManager", (method, args) -> {
            Object to = receiver(args, "com.android.internal.os.IResultReceiver");
            // No service, nothing enabled, no session (AutofillManager.NO_SESSION), and only a service may set the list.
            return to == null ? null : send(to, method.getName().equals("startSession") ? Integer.MAX_VALUE : method.getName().startsWith("setAugmentedAutofill") ? -1 : 0);
        });
        with("textclassification", "android.service.textclassifier.ITextClassifierService", (method, args) -> {
            Object to = receiver(args, "android.service.textclassifier.ITextClassifierCallback");
            return to == null ? null : tell(to, "onFailure");   // then the app gets Android's empty answer
        });
        with("translation", "android.view.translation.ITranslationManager", (method, args) -> {
            Object to = receiver(args, "com.android.internal.os.IResultReceiver");
            if (to == null) to = receiver(args, "android.os.ResultReceiver");
            return to == null ? null : send(to, 2);             // STATUS_SYNC_CALL_FAIL
        });
        with("location", "android.location.ILocationManager", (method, args) -> method.getName().endsWith("erseGeocode") || method.getName().equals("forwardGeocode")
                ? tell(receiver(args, "android.location.provider.IGeocodeCallback"), "onError", (Object) null) : null);
        with("batterystats", "com.android.internal.app.IBatteryStats", (method, args) -> {
            if (!method.getName().equals("takeUidSnapshotsAsync")) return null;
            Class<?> parceler = Hidden.type("android.os.health.HealthStatsParceler"), keys = Hidden.type("com.android.internal.app.IBatteryStats");
            Object nothing = Hidden.make(Hidden.type("android.os.health.HealthStatsWriter"), Hidden.get(android.os.health.UidHealthStats.class, "CONSTANTS", null)); // nobody measures here
            android.os.Parcelable[] all = (android.os.Parcelable[]) java.lang.reflect.Array.newInstance(parceler, ((int[]) args[0]).length);
            for (int i = 0; i < all.length; i++) all[i] = copy((android.os.Parcelable) Hidden.make(parceler, nothing), parceler);
            Bundle data = new Bundle();
            data.putParcelableArray((String) Hidden.get(keys, "KEY_UID_SNAPSHOTS", null), all);
            Hidden.run(args[1], "send", 0, data);
            return DONE;
        });
        with("credential", "android.credentials.ICredentialManager", Answers::credential);
        with("media_router", "android.media.IMediaRouterService", Answers::route);
        // The user has unlocked the phone. StrictMode asks when an app opens a file.
        with("mount", "android.os.storage.IStorageManager", (method, args) -> method.getName().equals("isCeStorageUnlocked") ? true : null);
        Accounts.install();
        with("vibrator_manager", "android.os.IVibratorManagerService", Answers::vibrator);
    }

    private static void with(String name, String type, Hooks.Handler handler) {
        try {
            Hooks.service(name, type, handler);
        } catch (AssertionError | RuntimeException e) { // a new version of apksim, perhaps
            Bridge.log(name + " may keep apps waiting", e);
        }
    }

    private static Object receiver(Object[] args, String type) {
        if (args != null) for (Object each : args) if (each != null && Hidden.type(type).isInstance(each)) return each;
        return null;
    }

    private static Object send(Object to, int code) { return tell(to, "send", code, null); }

    private static Object tell(Object to, String what, Object... with) {
        Hidden.run(to, what, with);
        return DONE;
    }

    /** As if it had come from another process: only then can one read what is in it. */
    private static android.os.Parcelable copy(android.os.Parcelable of, Class<?> type) {
        android.os.Parcel all = android.os.Parcel.obtain();
        try {
            of.writeToParcel(all, 0);
            all.setDataPosition(0);
            return (android.os.Parcelable) Hidden.make(type, all);
        } finally {
            all.recycle();
        }
    }

    /** Passwords and passkeys: nobody keeps any here. */
    private static Object credential(Method method, Object[] args) {
        String name = method.getName();
        Object to = args == null || args.length < 2 ? null : args[1];
        if (to == null || !(to instanceof IInterface)) return null;
        if (name.equals("clearCredentialState")) return tell(to, "onSuccess");
        if (name.equals("executeGetCredential") && args[0] instanceof android.credentials.GetCredentialRequest && args.length >= 3) {
            Object operation = Credentials.get((android.credentials.GetCredentialRequest) args[0], to, (String) args[2]);
            if (operation != null) return operation;
        }
        boolean create = name.equals("executeCreateCredential");
        if (!create && !name.equals("executeGetCredential") && !name.equals("executePrepareGetCredential") && !name.equals("getCandidateCredentials")) return null;
        return tell(to, "onError", create ? android.credentials.CreateCredentialException.TYPE_NO_CREATE_OPTIONS : android.credentials.GetCredentialException.TYPE_NO_CREDENTIAL,
                create ? "No create options available." : "No credentials available");
    }

    /** Where sound goes: always to the phone's own speaker. MediaRouter2 throws if there is nothing at all. */
    private static Object route(Method method, Object[] args) {
        String speaker = "DEFAULT_ROUTE";   // MediaRoute2Info.ROUTE_ID_DEFAULT
        switch (method.getName()) {
            case "getSystemRoutes": {
                Resources android = Resources.getSystem();
                MediaRoute2Info.Builder it = new MediaRoute2Info.Builder(speaker, android.getText(android.getIdentifier("default_audio_route_name", "string", "android")))
                        .addFeature(MediaRoute2Info.FEATURE_LIVE_AUDIO).addFeature("android.media.route.feature.LOCAL_PLAYBACK").setConnectionState(MediaRoute2Info.CONNECTION_STATE_CONNECTED);
                Hidden.run(it, "setType", MediaRoute2Info.TYPE_BUILTIN_SPEAKER);
                Hidden.run(it, "setSystemRoute", true);
                return new ArrayList<>(List.of(it.build()));
            }
            case "getSystemSessionInfo":
            case "getSystemSessionInfoForPackage": {
                RoutingSessionInfo.Builder it = new RoutingSessionInfo.Builder("SYSTEM_SESSION", "").addSelectedRoute(speaker);
                Hidden.run(it, "setSystemSession", true);
                return it.build();
            }
            default: return null;
        }
    }

    // The vibrator. A Mac has none, but a phone does: some apps ask no further if there is one, and nobody feels the difference.

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Map<IBinder, Object> listeners = new LinkedHashMap<>();
    private static boolean moves;

    private static Object vibrator(Method method, Object[] args) {
        switch (method.getName()) {
            case "getVibratorIds": return new int[] {1};
            case "getVibratorInfo": {
                if ((Integer) args[0] != 1) return null;
                // Neither a chosen strength nor effects of its own, as with the simplest motor.
                Object info = Hidden.make(Hidden.type("android.os.VibratorInfo$Builder"), 1);
                Hidden.run(info, "setSupportedEffects", (Object) new int[0]);
                return Hidden.run(info, "build");
            }
            case "isVibrating": synchronized (listeners) { return moves; }
            case "registerVibratorStateListener":
                synchronized (listeners) {
                    listeners.put(((IInterface) args[1]).asBinder(), args[1]);
                    boolean now = moves;
                    main.post(() -> Hidden.run(args[1], "onVibrating", now));   // later, as from another process
                }
                return true;
            case "unregisterVibratorStateListener": synchronized (listeners) { return listeners.remove(((IInterface) args[1]).asBinder()) != null; }
            case "vibrate": {
                Object what = null;
                for (Object each : args) if (each instanceof android.os.CombinedVibration) what = each;
                if (what == null) return null;
                long time = (Long) Hidden.run(what, "getDuration");  // endless if it repeats, -1 for the motor's own effects
                main.removeCallbacksAndMessages(listeners);
                move(true);
                if (time != Long.MAX_VALUE) main.postDelayed(() -> move(false), listeners, time < 0 ? 20 : time);
                return DONE;
            }
            case "cancelVibrate":
                main.removeCallbacksAndMessages(listeners);
                move(false);
                return DONE;
            default: return null;
        }
    }

    private static void move(boolean now) {
        synchronized (listeners) {
            if (moves == now) return;
            moves = now;
            for (Object each : listeners.values()) Hidden.run(each, "onVibrating", now);
        }
    }
}
