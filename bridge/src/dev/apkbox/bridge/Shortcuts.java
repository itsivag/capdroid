package dev.apkbox.bridge;

import android.app.Person;
import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentSender;
import android.content.LocusId;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ShortcutInfo;
import android.content.res.Resources;
import android.content.res.XmlResourceParser;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.PersistableBundle;
import android.os.RemoteException;
import android.text.TextUtils;
import android.util.ArraySet;
import android.util.Base64;
import android.util.Log;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.reflect.Method;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

/**
 * Android's ShortcutService, which apksim answers without keeping anything. Every app has a book of its shortcuts next to
 * its data, so that they go with it. The app writes it, and so does the home screen, for what it pins and to show the
 * shortcuts in the manifest of an app that never ran; the rules are Android's.
 */
final class Shortcuts {
    private static final int MOST = 15;     // for each activity, as on most phones
    private static final int DYNAMIC = 1, PINNED = 2, ICON_RES = 4, ICON_FILE = 8, MANIFEST = 32, DISABLED = 64, IMMUTABLE = 256, ADAPTIVE = 512,
            LONG_LIVED = 8192, CACHED = 1610629120;
    private static final int BY_APP = 1, APP_CHANGED = 2;   // why a shortcut is disabled
    private static final int FOR_CREATOR = 9;               // what a copy for the app leaves out
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";

    static void install() { Hooks.service("shortcut", "android.content.pm.IShortcutService", Shortcuts::handle); }

    // What apps ask

    private static Object handle(Method method, Object[] args) {
        String name = method.getName(), app = Hidden.self();
        if (args == null || args.length == 0 || !(args[0] instanceof String)) return null;
        if (!app.equals(args[0])) throw new SecurityException("Calling package name mismatch");
        switch (name) {
            case "setDynamicShortcuts": change(book -> { book.set(list(args[1])); return true; }); return true;
            case "addDynamicShortcuts": change(book -> { book.add(list(args[1])); return true; }); return true;
            case "updateShortcuts": change(book -> { book.update(list(args[1])); return true; }); return true;
            case "pushDynamicShortcut": change(book -> { book.push((ShortcutInfo) args[1]); return true; }); return Bars.DONE;
            case "removeDynamicShortcuts": change(book -> { book.remove(ids(args[1]), false); return true; }); return Bars.DONE;
            case "removeLongLivedShortcuts": change(book -> { book.remove(ids(args[1]), true); return true; }); return Bars.DONE;
            case "removeAllDynamicShortcuts": change(book -> { book.clear(); return true; }); return Bars.DONE;
            case "disableShortcuts": change(book -> { book.disable(ids(args[1]), (CharSequence) args[2], (Integer) args[3]); return true; }); return Bars.DONE;
            case "enableShortcuts": change(book -> { book.enable(ids(args[1])); return true; }); return Bars.DONE;
            case "reportShortcutUsed": return Bars.DONE;     // Android orders suggestions by it, and there are none
            case "getMaxShortcutCountPerActivity": return MOST;
            case "getIconMaxDimensions": return (int) largest(Desk.app().getResources());
            case "getShortcuts": {
                int match = (Integer) args[1];  // manifest 1, dynamic 2, pinned 4, cached 8
                int flags = ((match & 1) != 0 ? MANIFEST : 0) | ((match & 2) != 0 ? DYNAMIC : 0) | ((match & 4) != 0 ? PINNED : 0) | ((match & 8) != 0 ? CACHED : 0);
                return slice(find(app, each -> (each.flags() & flags) != 0, FOR_CREATOR));
            }
            case "isRequestPinItemSupported": return (Integer) args[2] == 1 && Pins.supported();   // 1: shortcuts, 2: widgets, which ask another service
            case "requestPinShortcut": return Pins.shortcut((ShortcutInfo) args[1], (IntentSender) args[2]);
            default: return null;
        }
    }

    /** How wide and high an icon may be, in pixels. Android allows 96 dp, too. */
    private static float largest(Resources of) { return 96 * of.getDisplayMetrics().density; }

    private static void change(Function<Book, Object> work) {
        with(Hidden.self(), work);
        HomeScreen.changed(Hidden.self());
    }

    @SuppressWarnings("unchecked") private static List<ShortcutInfo> list(Object slice) { return new ArrayList<>((List<ShortcutInfo>) Hidden.run(slice, "getList")); }
    @SuppressWarnings("unchecked") private static List<String> ids(Object of) { return (List<String>) of; }
    static Object slice(List<?> all) { return Hidden.make(Hidden.type("android.content.pm.ParceledListSlice"), all); }

    /** What ShortcutInfo knows, but has hidden. */
    static final class Entry {
        ShortcutInfo it;
        Entry(ShortcutInfo it) { this.it = it; }
        int flags() { return (Integer) Hidden.run(it, "getFlags"); }
        boolean has(int flag) { return (flags() & flag) != 0; }
        void add(int flags) { Hidden.run(it, "addFlags", flags); }
        void clear(int flags) { Hidden.run(it, "clearFlags", flags); }
        void rank(int rank) { Hidden.run(it, "setRank", rank); }
        void touch() { Hidden.run(it, "updateTimestamp"); }
        boolean floating() { return has(PINNED | CACHED) && !has(DYNAMIC | MANIFEST); }
        int implicit() { return (Integer) Hidden.run(it, "getImplicitRank"); }
        boolean moved() { return (Boolean) Hidden.run(it, "isRankChanged"); }
        Object field(String name) { return Hidden.get(ShortcutInfo.class, name, it); }
        void field(String name, Object value) { Hidden.set(ShortcutInfo.class, name, it, value); }
    }

    static List<ShortcutInfo> find(String app, Predicate<Entry> which, int without) {
        return with(app, book -> {
            List<ShortcutInfo> out = new ArrayList<>();
            for (Entry each : book.all.values()) if (which.test(each)) out.add(book.copy(each, without));
            return out;
        });
    }

    /** The file of a shortcut's icon, or null. */
    static File icon(String app, String id) {
        return with(app, book -> {
            Entry it = book.all.get(id);
            return it == null || !it.has(ICON_FILE) || it.field("mBitmapPath") == null ? null : new File(book.folder, (String) it.field("mBitmapPath"));
        });
    }

    /** The home screen says which ones it keeps. */
    static void pin(String app, Collection<String> ids) {
        with(app, book -> {
            for (Entry each : new ArrayList<>(book.all.values())) {
                if (ids.contains(each.it.getId())) each.add(PINNED);
                else if (each.has(PINNED)) { each.clear(PINNED); book.dropOrphans(); }
            }
            return null;
        });
    }

    /** The user has agreed to pin this one of our own, which may be new. */
    static void pinned(ShortcutInfo wanted) {
        with(Hidden.self(), book -> {
            Entry it = book.all.get(wanted.getId());
            if (it == null) {
                it = book.prepare(wanted, false, true);
                it.clear(DYNAMIC);
                book.all.put(wanted.getId(), it);
            }
            it.add(PINNED);
            return null;
        });
    }

    /** The home screen had no place for it. */
    static void unpinned(String id) {
        with(Hidden.self(), book -> {
            if (book.all.containsKey(id)) book.all.get(id).clear(PINNED);
            book.dropOrphans();
            return null;
        });
    }

    /** Checks a shortcut that the app wants to pin, and returns what the user will see of it. */
    static ShortcutInfo wanted(ShortcutInfo shortcut) {
        return with(Hidden.self(), book -> {
            Entry known = book.all.get(shortcut.getId());
            if (known != null) {
                if (!known.it.isEnabled()) throw new IllegalArgumentException("Shortcut ID=" + shortcut.getId() + " already exists but disabled.");
                return book.copy(known, 0);
            }
            if (shortcut.getActivity() == null) Hidden.run(shortcut, "setActivity", book.main());
            book.check(shortcut, false, true);
            ShortcutInfo it = (ShortcutInfo) Hidden.run(shortcut, "clone", 0);
            Hidden.run(it, "resolveResourceStrings", book.resources());
            return it;
        });
    }

    /** A tap on a shortcut, in the app that it belongs to: its intents, the last one on top, as this app's own doing. */
    static void open(String id) {
        ShortcutInfo[] it = new ShortcutInfo[1];
        for (ShortcutInfo each : find(Hidden.self(), each -> each.it.getId().equals(id), 0)) it[0] = each;
        if (it[0] == null || !it[0].isEnabled()) throw new IllegalArgumentException("no shortcut " + id);
        Intent[] intents = it[0].getIntents();
        if (intents == null || intents.length == 0) throw new IllegalArgumentException("nothing to start for " + id);
        intents[0].addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        for (int i = 0; i < intents.length; i++) {
            if (i > 0) intents[i].setFlags(intents[i].getFlags() & ~Intent.FLAG_ACTIVITY_CLEAR_TASK);   // or it would end those before it
            int how = Activities.start(Hidden.self(), intents[i], intents[i].getType(), null, null, -1, null);
            if (how < 0) throw new IllegalStateException("nothing takes " + intents[i]);
        }
    }

    // The books

    private static final Map<String, Resources> resources = new HashMap<>();

    private static File apk(String app) {
        if (app.equals(Hidden.self())) return new File(Hidden.info().sourceDir);
        String path = Apps.apk(app);
        if (path == null) throw new IllegalArgumentException("no app " + app);
        return new File(path);
    }

    /** user_de/0/PACKAGE/.shortcuts in the app's sandbox, next to its data for the time before the phone is unlocked. */
    private static File folder(String app) {
        File data = apk(app);
        while (data != null && !data.getName().equals("app")) data = data.getParentFile();
        if (data == null) throw new IllegalStateException("no data folder for " + app);
        return new File(data.getParentFile(), "user_de/0/" + app + "/.shortcuts");
    }

    /** Works on an app's book while no other process does, and keeps what has changed. */
    static synchronized <T> T with(String app, Function<Book, T> work) {
        File folder = folder(app);
        folder.mkdirs();
        try (RandomAccessFile file = new RandomAccessFile(new File(folder, "lock"), "rw"); FileLock lock = file.getChannel().lock()) {
            Book book = new Book(app, folder);
            String before = book.read();
            T answer = work.apply(book);
            String now = book.write();
            if (!now.equals(before)) {
                Notes.replace(new File(folder, "book.json"), now.getBytes(StandardCharsets.UTF_8));
                book.sweep();
            }
            return answer;
        } catch (IOException | JSONException e) {
            throw new IllegalStateException("cannot use the shortcuts of " + app, e);
        }
    }

    private static final class Book {
        final String app;
        final File folder;
        final Map<String, Entry> all = new LinkedHashMap<>();
        private String of = "";     // the APK whose manifest was read
        private List<ActivityInfo> mains;

        Book(String app, File folder) { this.app = app; this.folder = folder; }

        // Reading and writing

        String read() throws JSONException {
            String text = Bus.read(new File(folder, "book.json"));
            if (!text.isEmpty()) {
                try {
                    JSONObject json = new JSONObject(text);
                    of = json.getString("of");
                    JSONArray list = json.getJSONArray("shortcuts");
                    for (int i = 0; i < list.length(); i++) {
                        ShortcutInfo it = info(list.getJSONObject(i));
                        all.put(it.getId(), new Entry(it));
                    }
                } catch (JSONException | RuntimeException e) {
                    Bridge.log("the shortcuts of " + app + " are damaged", e);
                    all.clear();
                    of = "";
                }
            }
            File apk = apk(app);
            String stamp = apk.getPath() + " " + apk.lastModified() + " " + apk.length();
            if (!stamp.equals(of)) {
                rescan();
                of = stamp;
            }
            return text;
        }

        String write() throws JSONException {
            JSONArray list = new JSONArray();
            for (Entry each : all.values()) list.put(json(each));
            return new JSONObject().put("of", of).put("shortcuts", list).toString();
        }

        /** Pictures that no shortcut has any more. */
        void sweep() {
            Set<Object> used = new HashSet<>();
            for (Entry each : all.values()) used.add(each.field("mBitmapPath"));
            File[] files = folder.listFiles((in, name) -> name.endsWith(".png"));
            for (File each : files == null ? new File[0] : files) if (!used.contains(each.getName())) each.delete();
        }

        private ShortcutInfo info(JSONObject o) throws JSONException {
            JSONArray intents = o.optJSONArray("intents");
            Intent[] all = new Intent[intents == null ? 0 : intents.length()];
            for (int i = 0; i < all.length; i++) {
                JSONObject each = intents.getJSONObject(i);
                try {
                    all[i] = Intent.parseUri(each.getString("uri"), 0);
                } catch (java.net.URISyntaxException e) {
                    throw new JSONException(e.getMessage());
                }
                PersistableBundle extras = bundle(each.optString("extras"));
                if (extras != null) all[i].putExtras(new android.os.Bundle(extras));
            }
            Set<String> categories = strings(o.optJSONArray("categories"));
            JSONArray people = o.optJSONArray("persons");
            Person[] persons = people == null ? null : new Person[people.length()];
            for (int i = 0; people != null && i < persons.length; i++) persons[i] = (Person) Hidden.run(Person.class, "fromPersistableBundle", bundle(people.getString(i)));
            String activity = o.optString("activity"), locus = o.optString("locus");
            ShortcutInfo it = (ShortcutInfo) Hidden.make(ShortcutInfo.class, 0, o.getString("id"), app, activity.isEmpty() ? null : ComponentName.unflattenFromString(activity), null,
                    text(o, "title"), o.optInt("titleId"), text(o, "titleName"), text(o, "text"), o.optInt("textId"), text(o, "textName"),
                    text(o, "message"), o.optInt("messageId"), text(o, "messageName"), categories, all, o.optInt("rank"), bundle(o.optString("extras")), o.optLong("changed"),
                    o.getInt("flags"), o.optInt("iconId"), text(o, "iconName"), text(o, "file"), text(o, "iconUri"), o.optInt("why"), persons,
                    locus.isEmpty() ? null : new LocusId(locus), text(o, "theme"), capabilities(o.optJSONObject("capabilities")));
            Hidden.set(ShortcutInfo.class, "mExcludedSurfaces", it, o.optInt("excluded"));
            return it;
        }

        private JSONObject json(Entry each) throws JSONException {
            JSONObject o = new JSONObject().put("id", each.it.getId()).put("flags", each.flags()).put("rank", each.it.getRank()).put("changed", each.it.getLastChangedTimestamp());
            if (each.it.getActivity() != null) o.put("activity", each.it.getActivity().flattenToString());
            for (String[] field : new String[][] {{"title", "mTitle"}, {"titleName", "mTitleResName"}, {"text", "mText"}, {"textName", "mTextResName"}, {"message", "mDisabledMessage"},
                    {"messageName", "mDisabledMessageResName"}, {"iconName", "mIconResName"}, {"file", "mBitmapPath"}, {"iconUri", "mIconUri"}, {"theme", "mStartingThemeResName"}}) {
                Object value = each.field(field[1]);
                if (value != null) o.put(field[0], value.toString());
            }
            for (String[] field : new String[][] {{"titleId", "mTitleResId"}, {"textId", "mTextResId"}, {"messageId", "mDisabledMessageResId"}, {"iconId", "mIconResId"}, {"why", "mDisabledReason"}, {"excluded", "mExcludedSurfaces"}}) {
                if (!each.field(field[1]).equals(0)) o.put(field[0], each.field(field[1]));
            }
            Intent[] intents = (Intent[]) Hidden.run(each.it, "getIntentsNoExtras");
            PersistableBundle[] extras = (PersistableBundle[]) Hidden.run(each.it, "getIntentPersistableExtrases");
            JSONArray list = new JSONArray();
            for (int i = 0; intents != null && i < intents.length; i++) list.put(new JSONObject().put("uri", intents[i].toUri(0)).put("extras", string(extras == null ? null : extras[i])));
            if (list.length() > 0) o.put("intents", list);
            if (each.it.getCategories() != null) o.put("categories", new JSONArray(each.it.getCategories()));
            if (each.it.getExtras() != null) o.put("extras", string(each.it.getExtras()));
            if (each.it.getLocusId() != null) o.put("locus", each.it.getLocusId().getId());
            Person[] persons = (Person[]) each.field("mPersons");
            if (persons != null) {
                JSONArray people = new JSONArray();
                for (Person one : persons) people.put(string((PersistableBundle) Hidden.run(one, "toPersistableBundle")));
                o.put("persons", people);
            }
            if (each.field("mCapabilityBindings") != null) o.put("capabilities", new JSONObject((Map<?, ?>) each.field("mCapabilityBindings")));
            return o;
        }

        private static String text(JSONObject o, String name) { return o.isNull(name) ? null : o.optString(name); }

        private static Set<String> strings(JSONArray of) throws JSONException {
            if (of == null) return null;
            Set<String> out = new ArraySet<>();
            for (int i = 0; i < of.length(); i++) out.add(of.getString(i));
            return out;
        }

        private static Map<String, Map<String, List<String>>> capabilities(JSONObject o) throws JSONException {
            if (o == null) return null;
            Map<String, Map<String, List<String>>> out = new android.util.ArrayMap<>();
            for (String name : (Iterable<String>) o::keys) {
                Map<String, List<String>> values = new android.util.ArrayMap<>();
                JSONObject each = o.getJSONObject(name);
                for (String key : (Iterable<String>) each::keys) values.put(key, new ArrayList<>(strings(each.getJSONArray(key))));
                out.put(name, values);
            }
            return out;
        }

        private static String string(PersistableBundle of) {
            if (of == null) return "";
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try {
                of.writeToStream(out);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
        }

        private static PersistableBundle bundle(String of) throws JSONException {
            if (of.isEmpty()) return null;
            try {
                return PersistableBundle.readFromStream(new ByteArrayInputStream(Base64.decode(of, 0)));
            } catch (IOException e) {
                throw new JSONException("" + e);
            }
        }

        // The app

        Resources resources() {
            if (app.equals(Hidden.self()) && Hidden.app() != null) return Hidden.app().getResources();
            try {
                return manager().getResourcesForApplication((ApplicationInfo) Hidden.run(Apps.view(true), "applicationInfo", app, 0L));
            } catch (PackageManager.NameNotFoundException e) {
                throw new IllegalStateException(e);
            }
        }

        private static PackageManager manager() { return Desk.app().getPackageManager(); }

        /** The activities that a launcher shows. */
        List<ActivityInfo> mains() {
            if (mains != null) return mains;
            mains = new ArrayList<>();
            Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(app);
            for (ResolveInfo each : Apps.query(true, Apps.ACTIVITY, main, null, PackageManager.GET_META_DATA)) mains.add(each.activityInfo);
            return mains;
        }

        ComponentName main() { return mains().isEmpty() ? null : Activities.name(mains().get(0)); }

        /** A copy with the words in the language of now. */
        ShortcutInfo copy(Entry of, int without) {
            ShortcutInfo it = (ShortcutInfo) Hidden.run(of.it, "clone", without);
            if ((Boolean) Hidden.run(it, "hasStringResources")) Hidden.run(it, "resolveResourceStrings", resources());
            Hidden.run(it, "setReturnedByServer");
            return it;
        }

        // The manifest

        /** The app is new or was updated: its manifest has other shortcuts now, and its resources other numbers. */
        private void rescan() {
            Set<String> gone = new HashSet<>();
            for (Entry each : all.values()) if (each.has(MANIFEST)) gone.add(each.it.getId());
            Set<String> seen = new HashSet<>();
            for (ActivityInfo main : mains()) {
                int n = 0;
                for (Entry each : declared(main)) {
                    String id = each.it.getId();
                    if (!seen.add(id)) continue;
                    Entry old = all.get(id);
                    if (old != null && !old.has(IMMUTABLE)) {
                        Log.w("apkbox-bridge", "Shortcut with ID=" + id + " exists but is not from AndroidManifest.xml, not updating.");
                        continue;
                    }
                    boolean kept = old != null && old.has(PINNED);
                    if (kept) each.add(PINNED);
                    if (each.has(DISABLED) && !kept) continue;
                    if (++n > MOST) break;
                    gone.remove(id);
                    each.rank(n - 1);
                    all.put(id, each);
                }
            }
            for (Entry each : new ArrayList<>(all.values())) {
                if (gone.contains(each.it.getId())) {
                    drop(each, true, APP_CHANGED);
                } else if (!each.has(IMMUTABLE)) {
                    if ((Boolean) Hidden.run(each.it, "hasAnyResources")) Hidden.run(each.it, "lookupAndFillInResourceIds", resources());
                    if (each.has(DYNAMIC) && mains().stream().noneMatch(main -> Activities.name(main).equals(each.it.getActivity()))) drop(each, true, APP_CHANGED);
                }
            }
            order();
        }

        /** The shortcuts that an activity's meta-data names, in their order. */
        private List<Entry> declared(ActivityInfo main) {
            List<Entry> out = new ArrayList<>();
            if (main.metaData == null || !main.metaData.containsKey("android.app.shortcuts")) return out;
            Resources from = resources();
            try (XmlResourceParser in = from.getXml(main.metaData.getInt("android.app.shortcuts"))) {
                String id = null;
                int icon = 0, title = 0, text = 0, message = 0;
                boolean enabled = true;
                List<Intent> intents = new ArrayList<>();
                Set<String> categories = new ArraySet<>();
                for (int what; (what = in.next()) != XmlPullParser.END_DOCUMENT; ) {
                    String tag = in.getName();
                    if (what == XmlPullParser.START_TAG && in.getDepth() == 2 && tag.equals("shortcut")) {
                        id = in.getAttributeValue(ANDROID, "shortcutId");
                        icon = in.getAttributeResourceValue(ANDROID, "icon", 0);
                        title = in.getAttributeResourceValue(ANDROID, "shortcutShortLabel", 0);
                        text = in.getAttributeResourceValue(ANDROID, "shortcutLongLabel", 0);
                        message = in.getAttributeResourceValue(ANDROID, "shortcutDisabledMessage", 0);
                        int bool = in.getAttributeResourceValue(ANDROID, "enabled", 0);
                        enabled = bool != 0 ? from.getBoolean(bool) : in.getAttributeBooleanValue(ANDROID, "enabled", true);
                        intents.clear();
                        categories = new ArraySet<>();
                    } else if (what == XmlPullParser.START_TAG && in.getDepth() == 3 && id != null && tag.equals("intent")) {
                        Intent intent = Intent.parseIntent(from, in, in);
                        if (TextUtils.isEmpty(intent.getAction())) { id = null; Log.w("apkbox-bridge", "a shortcut of " + app + " has an intent without an action"); }
                        else intents.add(intent);
                    } else if (what == XmlPullParser.START_TAG && in.getDepth() == 3 && id != null && tag.equals("categories")) {
                        String name = in.getAttributeValue(ANDROID, "name");
                        if (!TextUtils.isEmpty(name)) categories.add(name);
                    } else if (what == XmlPullParser.END_TAG && in.getDepth() == 2 && tag.equals("shortcut")) {
                        if (TextUtils.isEmpty(id) || title == 0 || enabled && intents.isEmpty()) {
                            Log.w("apkbox-bridge", "a shortcut of " + app + " needs an ID, a short label from its resources, and an intent: " + id);
                            continue;
                        }
                        if (!enabled) { intents.clear(); intents.add(new Intent(Intent.ACTION_VIEW)); }
                        // As on Android, the first intent begins a new task, with the home screen behind it.
                        intents.get(0).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK | Intent.FLAG_ACTIVITY_TASK_ON_HOME);
                        ShortcutInfo it = (ShortcutInfo) Hidden.make(ShortcutInfo.class, 0, id, app, Activities.name(main), null, null, title, null, null, text, null, null, message, null,
                                categories.isEmpty() ? null : categories, intents.toArray(new Intent[0]), 0, null, System.currentTimeMillis(),
                                MANIFEST | IMMUTABLE | (enabled ? 0 : DISABLED) | (icon != 0 ? ICON_RES : 0), icon, null, null, null, enabled ? 0 : BY_APP, null, null, null, null);
                        Hidden.run(it, "lookupAndFillInResourceNames", from);
                        out.add(new Entry(it));
                        id = null;
                    }
                }
            } catch (XmlPullParserException | IOException | RuntimeException e) {
                Bridge.log("cannot read the shortcuts in the manifest of " + app, e);
            }
            return out;
        }

        // Android's rules

        private void refuseManifest(Collection<String> ids) {
            for (String id : ids) if (all.containsKey(id) && all.get(id).has(IMMUTABLE)) throw new IllegalArgumentException("Manifest shortcut ID=" + id + " may not be manipulated via APIs");
        }

        private List<String> names(List<ShortcutInfo> of) {
            List<String> out = new ArrayList<>();
            for (ShortcutInfo each : of) out.add(each.getId());
            return out;
        }

        private void activities(List<ShortcutInfo> of) {
            for (ShortcutInfo each : of) if (each.getActivity() == null) Hidden.run(each, "setActivity", main());
        }

        /** Throws if an activity would have too many. */
        private void count(List<ShortcutInfo> coming, boolean set, boolean update) {
            Map<ComponentName, Integer> counts = new HashMap<>();
            for (Entry each : all.values()) if (each.has(MANIFEST) || each.has(DYNAMIC) && !set) counts.merge(each.it.getActivity(), 1, Integer::sum);
            for (ShortcutInfo each : coming) {
                if (each.getActivity() == null) {
                    if (!update) throw new IllegalStateException("Cannot publish shortcut: target activity is not set");
                    continue;
                }
                Entry old = all.get(each.getId());
                if (old == null && update || old != null && old.floating() && update) continue;
                if (old != null && !set && !old.floating()) counts.merge(old.it.getActivity(), -1, Integer::sum);
                counts.merge(each.getActivity(), 1, Integer::sum);
            }
            for (int n : counts.values()) if (n > MOST) throw new IllegalArgumentException("Max number of dynamic shortcuts exceeded");
        }

        void check(ShortcutInfo it, boolean update, boolean pin) {
            if (!app.equals(it.getPackage())) throw new SecurityException("Shortcut package name mismatch");
            ComponentName activity = it.getActivity();
            if (activity != null) {
                if (!activity.getPackageName().equals(app)) throw new IllegalStateException("Cannot publish shortcut: activity " + activity + " does not belong to package " + app);
                if (mains().stream().noneMatch(main -> Activities.name(main).equals(activity))) throw new IllegalStateException("Cannot publish shortcut: activity " + activity + " is not main activity");
            }
            if (!update) {
                Hidden.run(it, "enforceMandatoryFields", pin);
                if (!pin && activity == null) throw new IllegalStateException("Cannot publish shortcut: target activity is not set");
            }
            Icon icon = (Icon) Hidden.run(it, "getIcon");
            if (icon != null) {
                Hidden.run(ShortcutInfo.class, "validateIcon", icon);
                if (icon.getType() == Icon.TYPE_RESOURCE && !app.equals(icon.getResPackage())) throw new IllegalArgumentException("Icon resource must reside in shortcut owner package");
            }
        }

        /** Ours of what the app has given: checked, with its icon in a file. */
        Entry prepare(ShortcutInfo from, boolean update, boolean pin) {
            check(from, update, pin);
            Entry it = new Entry((ShortcutInfo) Hidden.run(from, "clone", 0));
            Hidden.run(it.it, "replaceFlags", it.flags() & LONG_LIVED);
            if (it.field("mIcon") != null) icon(it);
            Hidden.run(it.it, "lookupAndFillInResourceNames", resources());
            return it;
        }

        /** An icon from the resources stays a number; a picture becomes a file, no larger than launchers need. */
        private void icon(Entry it) {
            Icon icon = (Icon) it.field("mIcon");
            it.clear(ICON_RES | ICON_FILE | ADAPTIVE);
            it.field("mIconResId", 0);
            it.field("mIconResName", null);
            it.field("mBitmapPath", null);
            it.field("mIcon", null);
            if (icon.getType() == Icon.TYPE_RESOURCE) {
                it.field("mIconResId", icon.getResId());
                it.add(ICON_RES);
                return;
            }
            boolean adaptive = icon.getType() == Icon.TYPE_ADAPTIVE_BITMAP || icon.getType() == Icon.TYPE_URI_ADAPTIVE_BITMAP;
            Bitmap picture = icon.getType() == Icon.TYPE_BITMAP || icon.getType() == Icon.TYPE_ADAPTIVE_BITMAP ? (Bitmap) Hidden.run(icon, "getBitmap") : null;
            Drawable drawable = picture != null ? null : icon.loadDrawable(Desk.app());
            if (adaptive && drawable instanceof AdaptiveIconDrawable) drawable = ((AdaptiveIconDrawable) drawable).getForeground();
            int w = picture != null ? picture.getWidth() : drawable == null ? 0 : drawable.getIntrinsicWidth(), h = picture != null ? picture.getHeight() : drawable == null ? 0 : drawable.getIntrinsicHeight();
            if (w <= 0 || h <= 0) {
                Log.w("apkbox-bridge", "the icon of shortcut " + it.it.getId() + " cannot be read");
                return;
            }
            float most = largest(resources()) * (adaptive ? 1 + 2 * AdaptiveIconDrawable.getExtraInsetFraction() : 1), scale = Math.min(1, most / Math.max(w, h));
            Bitmap small = Bitmap.createBitmap(Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)), Bitmap.Config.ARGB_8888);
            if (drawable == null) drawable = new android.graphics.drawable.BitmapDrawable(resources(), picture.getConfig() == Bitmap.Config.HARDWARE ? picture.copy(Bitmap.Config.ARGB_8888, false) : picture);
            drawable.setBounds(0, 0, small.getWidth(), small.getHeight());
            drawable.draw(new Canvas(small));
            String name = java.util.UUID.randomUUID() + ".png";
            try (java.io.OutputStream out = Files.newOutputStream(new File(folder, name).toPath())) {
                small.compress(Bitmap.CompressFormat.PNG, 100, out);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            it.field("mBitmapPath", name);
            it.add(ICON_FILE | (adaptive ? ADAPTIVE : 0));
        }

        /** The order in which the app gives them decides between equal ranks. */
        private void begin(List<ShortcutInfo> coming) {
            refuseManifest(names(coming));
            for (Entry each : all.values()) Hidden.run(each.it, "clearImplicitRankAndRankChangedFlag");
            int n = 0;
            for (ShortcutInfo each : coming) Hidden.run(each, "setImplicitRank", n++);
        }

        void set(List<ShortcutInfo> coming) {
            begin(coming);
            activities(coming);
            count(coming, true, false);
            List<Entry> ready = new ArrayList<>();
            for (ShortcutInfo each : coming) ready.add(prepare(each, false, false));
            clear();
            for (Entry each : ready) dynamic(each);
            order();
        }

        void add(List<ShortcutInfo> coming) {
            begin(coming);
            activities(coming);
            count(coming, false, false);
            List<Entry> ready = new ArrayList<>();
            for (ShortcutInfo each : coming) ready.add(prepare(each, false, false));
            for (Entry each : ready) {
                Hidden.run(each.it, "setRankChanged");
                dynamic(each);
            }
            order();
        }

        /** Like adding one at the top, but the last one makes room for it. */
        void push(ShortcutInfo coming) {
            begin(Collections.singletonList(coming));
            activities(Collections.singletonList(coming));
            if (!(Boolean) Hidden.run(coming, "hasRank")) Hidden.run(coming, "setRank", 0);
            Entry it = prepare(coming, false, false), old = all.get(coming.getId());
            if (old == null || !old.has(DYNAMIC)) {
                List<Entry> there = of(coming.getActivity());
                if (there.size() >= MOST) {
                    Entry last = there.get(there.size() - 1);
                    if (last.has(MANIFEST)) throw new IllegalArgumentException("Max number of dynamic shortcuts exceeded");
                    drop(last, false, 0);
                }
            }
            Hidden.run(it.it, "setRankChanged");
            dynamic(it);
            order();
        }

        void update(List<ShortcutInfo> coming) {
            begin(coming);
            count(coming, false, true);
            for (ShortcutInfo each : coming) {
                Entry it = prepare(each, true, false), old = all.get(each.getId());
                if (old == null) continue;
                if ((Boolean) Hidden.run(each, "hasRank")) {
                    Hidden.run(old.it, "setRankChanged");
                    Hidden.run(old.it, "setImplicitRank", it.implicit());
                }
                int icon = it.flags() & (ICON_RES | ICON_FILE | ADAPTIVE);
                Hidden.run(old.it, "copyNonNullFieldsFrom", it.it);
                if (icon != 0) {    // the picture is in a file by now, which Android's method does not look at
                    old.clear(ICON_RES | ICON_FILE | ADAPTIVE);
                    old.add(icon);
                    for (String field : new String[] {"mIconResId", "mIconResName", "mBitmapPath"}) old.field(field, it.field(field));
                }
                if (it.has(LONG_LIVED)) old.add(LONG_LIVED);
                old.touch();
            }
            order();
        }

        void remove(List<String> ids, boolean cached) {
            refuseManifest(ids);
            for (String id : ids) {
                Entry it = all.get(id);
                if (it == null) continue;
                if (cached) it.clear(CACHED);
                if (it.it.isEnabled()) drop(it, false, 0);
            }
            order();
        }

        void clear() {
            for (Entry each : all.values()) {
                if (!each.has(DYNAMIC)) continue;
                each.clear(DYNAMIC);
                each.rank(0);
                each.touch();
            }
            dropOrphans();
        }

        void disable(List<String> ids, CharSequence message, int resource) {
            refuseManifest(ids);
            for (String id : ids) {
                Entry it = all.get(id);
                if (it == null || !it.it.isEnabled()) continue;
                if (!drop(it, true, BY_APP)) continue;
                it.field("mDisabledMessage", message == null ? null : message.toString());
                it.field("mDisabledMessageResId", resource);
                it.field("mDisabledMessageResName", null);
                if (resource != 0) Hidden.run(it.it, "lookupAndFillInResourceNames", resources());
            }
            order();
        }

        void enable(List<String> ids) {
            refuseManifest(ids);
            for (String id : ids) {
                Entry it = all.get(id);
                if (it == null || it.it.isEnabled()) continue;
                it.clear(DISABLED);
                Hidden.run(it.it, "setDisabledReason", 0);
                it.touch();
            }
        }

        private void dynamic(Entry it) {
            it.add(DYNAMIC);
            Entry old = all.get(it.it.getId());
            if (old != null) it.add(old.flags() & (PINNED | CACHED));
            it.touch();
            all.put(it.it.getId(), it);
        }

        /** Takes a shortcut away, unless the user has pinned it. Returns whether it is still there. */
        private boolean drop(Entry it, boolean disable, int why) {
            if (!it.has(PINNED | CACHED)) {
                all.remove(it.it.getId());
                return false;
            }
            it.rank(0);
            it.clear(DYNAMIC | MANIFEST);
            if (disable) {
                it.add(DISABLED);
                Hidden.run(it.it, "setDisabledReason", why);
            }
            it.touch();
            return true;
        }

        void dropOrphans() { all.values().removeIf(each -> !each.has(PINNED | CACHED | DYNAMIC | MANIFEST)); }

        private List<Entry> of(ComponentName activity) {
            List<Entry> out = new ArrayList<>();
            for (Entry each : all.values()) if (each.has(DYNAMIC | MANIFEST) && activity.equals(each.it.getActivity())) out.add(each);
            out.sort(Comparator.comparingInt((Entry each) -> each.it.getRank()).thenComparing(each -> !each.moved()).thenComparingInt(Entry::implicit).thenComparing(each -> each.it.getId()));
            return out;
        }

        /** The dynamic ones of each activity are numbered 0, 1, 2, … */
        private void order() {
            for (Entry each : all.values()) if (each.floating()) each.rank(0);
            for (ActivityInfo main : mains()) {
                int n = 0;
                for (Entry each : of(Activities.name(main))) if (!each.has(MANIFEST)) each.rank(n++);
            }
            for (Entry each : all.values()) Hidden.run(each.it, "clearImplicitRankAndRankChangedFlag");
        }
    }
}
