package dev.apkbox.bridge;

import android.app.Activity;
import android.app.Application;
import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcelable;
import android.service.chooser.ChooserResult;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Asks the user which app takes an intent: the share sheet (Intent.createChooser), or "Open with" when several apps
 * would do. This decides what is on offer and what happens then; Sheet draws it. What the user always wants for a kind
 * of link or file is in opens.json next to the bus folder.
 */
final class Chooser {
    static final String KEY = "apkbox.sheet";

    /** One thing to choose: an activity, with the intent that starts it. */
    static final class Choice {
        final ResolveInfo info;
        final Intent intent;
        Choice(ResolveInfo info, Intent intent) { this.info = info; this.intent = intent; }
    }

    String from, type;
    CharSequence title;
    Intent intent;              // what is shared or opened
    boolean share;              // the share sheet, or else "Open with"
    List<Choice> choices = new ArrayList<>();
    Choice marked;              // tapped in "Open with", before one of the buttons
    private List<ResolveInfo> found;
    private final List<IntentSender> tell = new ArrayList<>();  // these hear what the user chose

    // Asking

    static final Map<String, java.util.function.Consumer<Activity>> sheets = new ConcurrentHashMap<>();   // other sheets, by key
    private static final Map<String, Chooser> waiting = new ConcurrentHashMap<>();
    private static boolean watching;

    static int share(String from, Intent chooser, IBinder source, String who, int code) {
        Parcelable target = chooser.getParcelableExtra(Intent.EXTRA_INTENT);
        if (!(target instanceof Intent)) return -91;
        Chooser it = new Chooser();
        it.from = from;
        it.intent = Photos.picker(new Intent((Intent) target));
        Hidden.run(it.intent, "migrateExtraStreamToClipData");
        it.type = it.intent.resolveTypeIfNeeded(Hidden.app().getContentResolver());
        it.title = chooser.getCharSequenceExtra(Intent.EXTRA_TITLE);
        for (String each : new String[] {Intent.EXTRA_CHOSEN_COMPONENT_INTENT_SENDER, Intent.EXTRA_CHOOSER_RESULT_INTENT_SENDER}) {
            if (chooser.getParcelableExtra(each) != null) it.tell.add(chooser.getParcelableExtra(each));
        }
        it.share = true;
        List<Parcelable> without = list(chooser.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS));
        for (Parcelable first : list(chooser.getParcelableArrayExtra(Intent.EXTRA_INITIAL_INTENTS))) {
            Intent own = new Intent((Intent) first);
            List<ResolveInfo> takes = Activities.candidates(from, own, own.getType());
            if (!takes.isEmpty()) it.choices.add(new Choice(takes.get(0), own));
        }
        Bundle more = chooser.getBundleExtra(Intent.EXTRA_REPLACEMENT_EXTRAS);
        List<ResolveInfo> found = Activities.candidates(from, it.intent, it.type);
        if (Activities.isWeb(it.intent) && found.stream().noneMatch(Activities::takesAnyPage)) found.add(Activities.browser());
        if (Picker.takes(it.intent, it.type)) found.add(0, Picker.info());
        for (ResolveInfo each : found) {
            if (without.contains(Activities.name(each.activityInfo))) continue;
            Intent own = new Intent(it.intent);
            Bundle instead = more == null ? null : more.getBundle(each.activityInfo.packageName);
            if (instead != null) own.replaceExtras(instead);
            it.choices.add(new Choice(each, own));
        }
        boolean sends = Intent.ACTION_SEND.equals(it.intent.getAction()) || Intent.ACTION_SEND_MULTIPLE.equals(it.intent.getAction());
        // Android skips the question if there is one answer. The share sheet has "Copy" too, so it always shows here.
        if (!sends && it.choices.size() == 1) return it.start(it.choices.get(0), source, who, code);
        return it.show(source, who, code);
    }

    static int openWith(String from, Intent intent, String type, List<ResolveInfo> found, IBinder source, String who, int code) {
        Chooser it = new Chooser();
        it.from = from;
        it.intent = intent;
        it.type = type;
        it.found = found;
        for (ResolveInfo each : found) it.choices.add(new Choice(each, new Intent(intent)));
        return it.show(source, who, code);
    }

    private static List<Parcelable> list(Parcelable[] of) { return of == null ? Collections.emptyList() : Arrays.asList(of); }

    private int show(IBinder source, String who, int code) {
        String key = Integer.toHexString(System.identityHashCode(this));
        waiting.put(key, this);
        watch();
        return Activities.sheet(from, source, who, code, key);
    }

    /** Draws a sheet in the empty activity that was started for it. */
    static synchronized void watch() {
        if (watching) return;
        watching = true;
        Hidden.app().registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity activity, Bundle state) {
                String key = activity.getClass() == Activity.class ? activity.getIntent().getStringExtra(KEY) : null;
                Chooser it = key == null ? null : waiting.remove(key);
                java.util.function.Consumer<Activity> other = key == null ? null : sheets.remove(key);
                if (other != null) other.accept(activity);
                else if (it != null) new Sheet(activity, it).show();
                else if (key != null) activity.finish();
            }
            @Override public void onActivityStarted(Activity activity) {}
            @Override public void onActivityResumed(Activity activity) {}
            @Override public void onActivityPaused(Activity activity) {}
            @Override public void onActivityStopped(Activity activity) {}
            @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
            @Override public void onActivityDestroyed(Activity activity) {}
        });
    }

    // The answer

    void choose(Activity sheet, Choice choice, boolean always) {
        if (always) remember(Activities.name(choice.info.activityInfo));
        choice.intent.addFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT);
        start(choice, (IBinder) Hidden.run(sheet, "getActivityToken"), null, -1);
        sheet.finish();
    }

    private int start(Choice choice, IBinder source, String who, int code) {
        ComponentName name = Activities.name(choice.info.activityInfo);
        int how = Activities.start(from, choice.intent.setComponent(name), type, source, who, code, null);
        if (how >= 0) tell(ChooserResult.CHOOSER_RESULT_SELECTED_COMPONENT, name);
        return how;
    }

    /** Tells the app what the user did, if it wants to know. */
    void tell(int what, ComponentName app) {
        Intent said = new Intent().putExtra(Intent.EXTRA_CHOOSER_RESULT, (Parcelable) Hidden.make(ChooserResult.class, what, app, false));
        if (app != null) said.putExtra(Intent.EXTRA_CHOSEN_COMPONENT, app);
        for (IntentSender each : tell) {
            try {
                each.sendIntent(Hidden.app(), Activity.RESULT_OK, said, null, null);
            } catch (IntentSender.SendIntentException e) {
                Bridge.log("could not tell the app what was chosen", e);
            }
        }
    }

    // "Always"

    private static java.io.File file() { return new java.io.File(Bridge.bus.file("").getAbsoluteFile().getParentFile(), "opens.json"); }

    private static String kind(Intent intent, String type) {
        Uri data = intent.getData();
        String scheme = data == null ? "" : data.getScheme();
        return intent.getAction() + " " + (type != null ? type : Activities.isWeb(intent) ? scheme + "://" + data.getHost() : scheme);
    }

    private static String names(List<ResolveInfo> found) {
        return found.stream().map(each -> Activities.name(each.activityInfo).flattenToString()).sorted().collect(Collectors.joining(" "));
    }

    private static JSONObject read() throws JSONException {
        String text = Bus.read(file());
        return new JSONObject(text.isEmpty() ? "{}" : text);
    }

    /** What the user always wants, unless there are other apps to choose from since: then Android asks again. */
    static ResolveInfo always(Intent intent, String type, List<ResolveInfo> found) {
        try {
            JSONObject set = read().optJSONObject(kind(intent, type));
            if (set == null || !set.getString("among").equals(names(found))) return null;
            for (ResolveInfo each : found) if (Activities.name(each.activityInfo).flattenToString().equals(set.getString("app"))) return each;
        } catch (JSONException e) {
            Bridge.log("opens.json is damaged", e);
        }
        return null;
    }

    private void remember(ComponentName app) {
        try {
            JSONObject all = read().put(kind(intent, type), new JSONObject().put("app", app.flattenToString()).put("among", names(found)));
            java.io.File part = new java.io.File(file().getPath() + "." + Bridge.bus.uid());
            Files.write(part.toPath(), all.toString(1).getBytes(StandardCharsets.UTF_8));
            Files.move(part.toPath(), file().toPath(), StandardCopyOption.ATOMIC_MOVE);
        } catch (JSONException | IOException e) {
            Bridge.log("could not keep the choice", e);
        }
    }
}
