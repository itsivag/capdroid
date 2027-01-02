package atonce;

import android.app.Activity;
import android.content.pm.ShortcutManager;
import android.credentials.*;
import android.location.Geocoder;
import android.media.MediaRoute2Info;
import android.media.MediaRouter;
import android.media.MediaRouter2;
import android.os.*;
import android.os.health.SystemHealthManager;
import android.os.strictmode.CredentialProtectedWhileLockedViolation;
import android.util.Log;
import android.view.HapticFeedbackConstants;
import android.view.autofill.AutofillManager;
import android.view.textclassifier.*;
import android.view.translation.*;
import android.widget.EditText;
import java.util.concurrent.*;

/** Everything here must answer within half a second. */
public class Main extends Activity {
    interface Ask { Object ask() throws Exception; }

    private void check(String what, Object expected, Ask ask) {
        long from = SystemClock.elapsedRealtime();
        Object got;
        try {
            got = ask.ask();
        } catch (Throwable e) {
            got = e.getClass().getSimpleName();
        }
        long took = SystemClock.elapsedRealtime() - from;
        boolean good = String.valueOf(got).equals(String.valueOf(expected)) && took < 500;
        Log.i("ATONCE", ": " + (good ? "pass " + what : "FAIL " + what + " | expected " + expected + " | got " + got + " after " + took + " ms"));
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        EditText field = new EditText(this);
        setContentView(field);
        field.postDelayed(() -> {
            main(field);
            new Thread(this::worker).start();
        }, 300);
    }

    private void main(EditText field) {
        AutofillManager fill = getSystemService(AutofillManager.class);
        check("autofill supported", false, fill::isAutofillSupported);
        check("autofill enabled", false, fill::isEnabled);
        check("autofill has this app's service", false, fill::hasEnabledAutofillServices);
        check("autofill user data", null, fill::getUserData);
        check("autofill field classification", false, fill::isFieldClassificationEnabled);
        check("autofill algorithms", 0, () -> fill.getAvailableFieldClassificationAlgorithms().size());
        check("autofill of a field", "", () -> { fill.requestAutofill(field); fill.commit(); fill.cancel(); return field.getText(); });
        Vibrator it = getSystemService(Vibrator.class);
        VibratorManager all = getSystemService(VibratorManager.class);
        check("vibrator", "true false 1", () -> it.hasVibrator() + " " + it.hasAmplitudeControl() + " " + all.getVibratorIds().length);
        check("vibrator by id", "true true", () -> all.getVibrator(all.getVibratorIds()[0]).hasVibrator() + " " + all.getDefaultVibrator().hasVibrator());
        check("vibrator's effects", Vibrator.VIBRATION_EFFECT_SUPPORT_NO + " false", () -> it.areAllEffectsSupported(VibrationEffect.EFFECT_CLICK) + " " + it.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_CLICK));
        check("every way to vibrate", null, () -> {
            it.vibrate(20);
            it.vibrate(new long[] {0, 10, 10, 10}, -1);
            it.vibrate(VibrationEffect.createOneShot(10, 200));
            it.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK));
            it.vibrate(VibrationEffect.startComposition().addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK).compose());
            it.vibrate(VibrationEffect.createWaveform(new long[] {5, 5}, new int[] {0, 100}, 0), VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM));
            all.vibrate(CombinedVibration.createParallel(VibrationEffect.createOneShot(10, -1)));
            field.performHapticFeedback(HapticFeedbackConstants.CONFIRM);
            it.cancel();
            all.cancel();
            return null;
        });
        int icon = (int) (96 * getResources().getDisplayMetrics().density);
        ShortcutManager shortcuts = getSystemService(ShortcutManager.class);
        check("the size of a shortcut's icon", icon + " " + icon, () -> shortcuts.getIconMaxWidth() + " " + shortcuts.getIconMaxHeight());
        check("where sound goes", true, () -> getSystemService(MediaRouter.class).getSelectedRoute(MediaRouter.ROUTE_TYPE_LIVE_AUDIO) != null);   // asks for wireless displays, too
        check("where sound goes, in the newer way", "1 true", () -> {
            java.util.List<MediaRoute2Info> routes = MediaRouter2.getInstance(this).getSystemController().getSelectedRoutes();
            return routes.size() + " " + routes.get(0).isSystemRoute();
        });
    }

    private void worker() {
        check("the storage is unlocked", null, () -> {
            BlockingQueue<Object> heard = new LinkedBlockingQueue<>();
            StrictMode.VmPolicy before = StrictMode.getVmPolicy();
            StrictMode.setVmPolicy(new StrictMode.VmPolicy.Builder().detectCredentialProtectedWhileLocked().penaltyListener(Runnable::run, it -> { if (it instanceof CredentialProtectedWhileLockedViolation) heard.add(it); }).build());
            try {
                new java.io.FileOutputStream(new java.io.File(getExternalFilesDir(null), "kept")).close();
                return heard.poll(200, TimeUnit.MILLISECONDS);
            } finally {
                StrictMode.setVmPolicy(before);
            }
        });
        check("vibrating is told", "false true false", () -> {
            Vibrator it = getSystemService(Vibrator.class);
            BlockingQueue<Boolean> heard = new LinkedBlockingQueue<>();
            Class<?> listener = Class.forName("android.os.Vibrator$OnVibratorStateChangedListener");   // for system apps
            Object ears = java.lang.reflect.Proxy.newProxyInstance(Main.class.getClassLoader(), new Class<?>[] {listener}, (self, method, args) ->
                    method.getName().equals("onVibratorStateChanged") ? (Object) (heard.add((Boolean) args[0]) ? null : null) : method.getName().equals("hashCode") ? 1 : self == args[0]);
            Vibrator.class.getMethod("addVibratorStateListener", Executor.class, listener).invoke(it, (Executor) Runnable::run, ears);
            Object first = heard.poll(1, TimeUnit.SECONDS);
            it.vibrate(VibrationEffect.createOneShot(80, -1));
            return first + " " + heard.poll(1, TimeUnit.SECONDS) + " " + heard.poll(1, TimeUnit.SECONDS);
        });
        check("a place's address", 0, () -> new Geocoder(this).getFromLocation(37.4, -122.1, 1).size());
        check("an address's place", 0, () -> new Geocoder(this).getFromLocationName("Main Street", 1).size());
        TextClassifier text = getSystemService(TextClassificationManager.class).getTextClassifier();
        check("what a text is", true, () -> text.classifyText("call 555 1234", 5, 13, LocaleList.getDefault()) != null);
        check("links in a text", 0, () -> text.generateLinks(new TextLinks.Request.Builder("see www.example.com").build()).getLinks().size());
        check("a text's language", 0, () -> text.detectLanguage(new TextLanguage.Request.Builder("hello").build()).getLocaleHypothesisCount());
        check("a selection", "4 7", () -> { TextSelection it = text.suggestSelection("one two", 4, 7, LocaleList.getDefault()); return it.getSelectionStartIndex() + " " + it.getSelectionEndIndex(); });
        TranslationManager languages = getSystemService(TranslationManager.class);
        check("translations", 0, () -> languages.getOnDeviceTranslationCapabilities(TranslationSpec.DATA_FORMAT_TEXT, TranslationSpec.DATA_FORMAT_TEXT).size());
        check("translation settings", null, languages::getOnDeviceTranslationSettingsActivityIntent);
        check("the battery use", false, () -> getSystemService(SystemHealthManager.class).takeMyUidSnapshot().hasMeasurement(android.os.health.UidHealthStats.MEASUREMENT_WIFI_IDLE_MS));
        CredentialManager keys = getSystemService(CredentialManager.class);
        check("a saved password", GetCredentialException.TYPE_NO_CREDENTIAL, () -> {
            CompletableFuture<String> end = new CompletableFuture<>();
            keys.getCredential(this, new GetCredentialRequest.Builder(new Bundle()).addCredentialOption(new CredentialOption.Builder("android.credentials.TYPE_PASSWORD_CREDENTIAL", new Bundle(), new Bundle()).build()).build(), null, Runnable::run,
                    new OutcomeReceiver<GetCredentialResponse, GetCredentialException>() {
                @Override public void onResult(GetCredentialResponse it) { end.complete("" + it); }
                @Override public void onError(GetCredentialException e) { end.complete(e.getType()); }
            });
            return end.get(3, TimeUnit.SECONDS);
        });
        for (boolean restricted : new boolean[] {false, true}) {
            check(restricted ? "Google credential with an unrelated allowed provider" : "Google credential without an installed provider",
                    GetCredentialException.TYPE_NO_CREDENTIAL, () -> {
                CredentialOption.Builder option = new CredentialOption.Builder(
                        "com.google.android.libraries.identity.googleid.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL", new Bundle(), new Bundle());
                if (restricted) option.addAllowedProvider(new android.content.ComponentName("not.a.provider", "not.a.provider.Service"));
                CompletableFuture<String> end = new CompletableFuture<>();
                keys.getCredential(this, new GetCredentialRequest.Builder(new Bundle()).addCredentialOption(option.build()).build(), null,
                        Runnable::run, new OutcomeReceiver<GetCredentialResponse, GetCredentialException>() {
                    @Override public void onResult(GetCredentialResponse it) { end.complete("unexpected credential"); }
                    @Override public void onError(GetCredentialException e) { end.complete(e.getType()); }
                });
                return end.get(3, TimeUnit.SECONDS);
            });
        }
        check("saving a password", CreateCredentialException.TYPE_NO_CREATE_OPTIONS, () -> {
            CompletableFuture<String> end = new CompletableFuture<>();
            keys.createCredential(this, new CreateCredentialRequest.Builder("android.credentials.TYPE_PASSWORD_CREDENTIAL", new Bundle(), new Bundle()).build(), null, Runnable::run,
                    new OutcomeReceiver<CreateCredentialResponse, CreateCredentialException>() {
                @Override public void onResult(CreateCredentialResponse it) { end.complete("" + it); }
                @Override public void onError(CreateCredentialException e) { end.complete(e.getType()); }
            });
            return end.get(3, TimeUnit.SECONDS);
        });
        check("logging out", "done", () -> {
            CompletableFuture<String> end = new CompletableFuture<>();
            keys.clearCredentialState(new ClearCredentialStateRequest(new Bundle()), null, Runnable::run, new OutcomeReceiver<Void, ClearCredentialStateException>() {
                @Override public void onResult(Void it) { end.complete("done"); }
                @Override public void onError(ClearCredentialStateException e) { end.complete(e.getType()); }
            });
            return end.get(3, TimeUnit.SECONDS);
        });
        Log.i("ATONCE", ": done");
        finishAndRemoveTask();
    }
}
