package dev.apkbox.bridge;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.content.res.XmlResourceParser;
import android.os.Bundle;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.Parcelable;
import android.os.RemoteException;
import android.util.Base64;
import android.util.TypedValue;
import android.util.Xml;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.RemoteViews;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Android's widget service. It lives in the home screen's process, the only host; other apps ask it over their link.
 * The widgets that exist are in widgets.json next to the bus folder. What they show is not kept, as on Android:
 * providers are asked for it when the phone starts.
 */
final class Widgets {
    private static final String TYPE = "com.android.internal.appwidget.IAppWidgetService", SLICE = "android.content.pm.ParceledListSlice";
    private static final String TEST = System.getenv("APKBOX_WIDGET_PERIOD");     // tests do not wait for the half hour that Android takes at least

    /** One widget, or an ID that has no provider yet. */
    private static final class Widget {
        int id, host;
        ComponentName provider;
        Bundle options = new Bundle();
        RemoteViews views;
    }

    /** This process may not know yet which app it is: see Bridge.start. So nothing here depends on that. */
    static void install() {
        Hooks.service("appwidget", TYPE, (method, args) -> {
            if (!HomeScreen.here()) return forward(method, args);
            ready();
            return service(Hidden.self(), method.getName(), args);
        });
        feature(true);
    }

    /** The app has its name now. The home screen may have asked for widgets already. */
    static void ready() {
        if (HomeScreen.here()) {
            synchronized (all) {
                if (!opened) {
                    feature(true);
                    open();
                }
                opened = true;
            }
        } else feature(has(PackageManager.FEATURE_APP_WIDGETS));    // Android's list may have come after install()
    }
    private static boolean opened;

    /** Android has an answer of its own about its features, from before this. AppWidgetHost gives up without this one. */
    private static void feature(boolean there) {
        Class<?> type = Hidden.type("android.content.pm.SystemFeaturesCache");
        Object cache = Hidden.get(type, "sInstance", null);
        int at = (Integer) Hidden.call(PackageManager.class, "maybeGetSdkFeatureIndex", null, new Class<?>[] {String.class}, PackageManager.FEATURE_APP_WIDGETS);
        if (cache != null && at >= 0) ((int[]) Hidden.get(type, "mSdkFeatureVersions", cache))[at] = there ? 0 : Integer.MIN_VALUE;
    }

    /** A phone has widgets if it has a home screen that shows them. */
    static boolean has(String feature) { return PackageManager.FEATURE_APP_WIDGETS.equals(feature) && (HomeScreen.here() || HomeScreen.link() != null); }

    static Object addTo(Object features) {
        if (!has(PackageManager.FEATURE_APP_WIDGETS)) return features;
        List<Object> all = new ArrayList<>((List<?>) Hidden.run(features, "getList"));
        android.content.pm.FeatureInfo info = new android.content.pm.FeatureInfo();
        info.name = PackageManager.FEATURE_APP_WIDGETS;
        all.add(info);
        return Shortcuts.slice(all);
    }

    // Other apps

    private static Object forward(Method method, Object[] args) throws Throwable {
        String what = method.getName();
        switch (what) {
            case "isRequestPinAppWidgetSupported": return Pins.supported();
            case "requestPinAppWidget": return pin((ComponentName) args[1], (Bundle) args[2], (IntentSender) args[3]);
            case "getAppWidgetIds": case "getAppWidgetInfo": case "getAppWidgetOptions": case "getAppWidgetViews": case "getInstalledProvidersForProfile": case "updateAppWidgetIds":
            case "updateAppWidgetProvider": case "partiallyUpdateAppWidgetIds": case "notifyAppWidgetViewDataChanged": case "updateAppWidgetOptions": case "updateAppWidgetProviderInfo":
            case "isFirstConfigActivityPending": case "setWidgetPreview": case "getWidgetPreview": case "removeWidgetPreview": break;
            default: return null;   // for hosts, and an app cannot be one here: apksim's own answer
        }
        Link home = HomeScreen.link();
        if (home == null) return null;
        Object answer = Hooks.ask(home, HomeScreen.WIDGETS, data -> {
            data.writeString(what);
            write(data, args);
        }, reply -> reply.readValue(Widgets.class.getClassLoader()));
        if (what.startsWith("getInstalled")) {  // only those that this app may know of
            List<Object> seen = new ArrayList<>((List<?>) Hidden.run(answer, "getList"));
            seen.removeIf(each -> {
                String app = ((AppWidgetProviderInfo) each).provider.getPackageName();
                return !app.equals(Hidden.self()) && !Apps.sees(app);
            });
            return Shortcuts.slice(seen);
        }
        return answer == null && !method.getReturnType().isPrimitive() ? Bars.DONE : answer;
    }

    /** With each pending intent goes what is needed to make it again, because its app will not run all the time. */
    private static void write(Parcel data, Object[] args) {
        List<PendingIntent> found = new ArrayList<>();
        Class<?> type = Hidden.type("android.app.PendingIntent$OnMarshaledListener");
        Object listener = Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, values) -> {
            if (method.getName().equals("onMarshaled")) found.add((PendingIntent) values[0]);
            return null;
        });
        Hidden.call(PendingIntent.class, "setOnMarshaledListener", null, new Class<?>[] {type}, listener);
        try {
            data.writeArray(args);
        } finally {
            Hidden.call(PendingIntent.class, "setOnMarshaledListener", null, new Class<?>[] {type}, (Object) null);
        }
        data.writeInt(found.size());
        for (PendingIntent each : found) {
            data.writeStrongBinder(((IInterface) Hidden.call(PendingIntent.class, "getTarget", each, new Class<?>[0])).asBinder());
            Parcel parcel = Parcel.obtain();
            Later.write(parcel, each);
            data.writeByteArray(parcel.marshall());
            parcel.recycle();
        }
    }

    private static boolean pin(ComponentName provider, Bundle extras, IntentSender result) {
        AppWidgetProviderInfo info = provider == null || !provider.getPackageName().equals(Hidden.self()) ? null : info(provider);
        if (info == null) throw new IllegalArgumentException("No widget with provider " + provider + " in this app");
        if (!Pins.supported()) return false;
        Pins.inFront();
        Hidden.run(info, "updateDimensions", Hidden.app().getResources().getDisplayMetrics());
        CharSequence about = info.loadDescription(Hidden.app());
        PinSheet.show(info.loadLabel(Hidden.app().getPackageManager()), about == null ? "" : about.toString(), activity -> {
            View view;
            RemoteViews shown = extras == null ? null : extras.getParcelable(AppWidgetManager.EXTRA_APPWIDGET_PREVIEW, RemoteViews.class);
            if (shown == null && info.previewLayout != 0) shown = new RemoteViews(Hidden.self(), info.previewLayout);
            int most = activity.getResources().getDisplayMetrics().widthPixels - Math.round(100 * activity.getResources().getDisplayMetrics().density);
            if (shown != null) {
                view = shown.apply(activity, new FrameLayout(activity));
                view.setLayoutParams(new FrameLayout.LayoutParams(Math.min(most, info.minWidth), info.minHeight));
            } else {
                ImageView image = new ImageView(activity);
                image.setImageDrawable(info.previewImage != 0 ? info.loadPreviewImage(activity, 0) : info.loadIcon(activity, 0));
                image.setAdjustViewBounds(true);
                image.setMaxHeight(Math.round(180 * activity.getResources().getDisplayMetrics().density));
                view = image;
            }
            view.setOutlineProvider(new android.view.ViewOutlineProvider() {
                @Override public void getOutline(View of, android.graphics.Outline outline) { outline.setRoundRect(0, 0, of.getWidth(), of.getHeight(), 16 * activity.getResources().getDisplayMetrics().density); }
            });
            view.setClipToOutline(true);
            return view;
        }, () -> {
            Link home = HomeScreen.link();
            if (home == null) return false;
            int id;
            try {
                id = Hooks.ask(home, HomeScreen.PIN_WIDGET, data -> {
                    data.writeTypedObject(provider, 0);
                    data.writeTypedObject(extras, 0);
                }, Parcel::readInt);
            } catch (RemoteException e) {
                return false;
            }
            if (id == 0) return false;
            Bundle more = new Bundle();
            more.putInt(AppWidgetManager.EXTRA_APPWIDGET_ID, id);
            Pins.send(result, more);
            return true;
        });
        return true;
    }

    /** The home screen sends a pending intent whose app has ended since: this makes it again. */
    static int again(Parcel data) {
        Parcel parcel = Parcel.obtain();
        byte[] bytes = data.createByteArray();
        parcel.unmarshall(bytes, 0, bytes.length);
        parcel.setDataPosition(0);
        PendingIntent intent = Later.read(parcel);
        parcel.recycle();
        int code = data.readInt();
        Intent fill = data.readTypedObject(Intent.CREATOR);
        String type = data.readString();
        if (intent == null) return Pending.CANCELED;
        return Pending.send(Hidden.call(PendingIntent.class, "getTarget", intent, new Class<?>[0]), code, fill, type, null, null, null, -1, 0, 0, null);
    }

    // Providers

    static AppWidgetProviderInfo info(ComponentName provider) {
        for (AppWidgetProviderInfo each : providers(provider.getPackageName())) if (each.provider.equals(provider)) return each;
        return null;
    }

    /** All widgets that apps offer, or those of one app. */
    private static List<AppWidgetProviderInfo> providers(String app) {
        List<AppWidgetProviderInfo> out = new ArrayList<>();
        Intent update = new Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).setPackage(app);
        for (ResolveInfo each : Apps.query(true, Apps.RECEIVER, update, null, Apps.MATCH | PackageManager.GET_META_DATA)) {
            try {
                AppWidgetProviderInfo info = parse(each);
                if (info != null) out.add(info);
            } catch (Exception e) {     // a mistake in one app is not to hide the others
                Bridge.log("cannot use the widget " + each.activityInfo.name, e);
            }
        }
        return out;
    }

    private static int dimension(TypedArray from, int i, int otherwise) {
        TypedValue value = from.peekValue(i);
        return value == null ? otherwise : value.data;  // the caller's AppWidgetManager works out the pixels
    }

    private static AppWidgetProviderInfo parse(ResolveInfo found) throws Exception {
        ActivityInfo of = found.activityInfo;
        PackageManager packages = Desk.app().getPackageManager();
        try (XmlResourceParser xml = of.loadXmlMetaData(packages, AppWidgetManager.META_DATA_APPWIDGET_PROVIDER)) {
            if (xml == null) return null;
            for (int type; (type = xml.next()) != XmlResourceParser.START_TAG; ) if (type == XmlResourceParser.END_DOCUMENT) return null;
            if (!"appwidget-provider".equals(xml.getName())) return null;
            Resources resources = packages.getResourcesForApplication(of.applicationInfo);
            AppWidgetProviderInfo info = new AppWidgetProviderInfo();
            TypedArray a = resources.obtainAttributes(Xml.asAttributeSet(xml), (int[]) Hidden.get(Hidden.type("com.android.internal.R$styleable"), "AppWidgetProviderInfo", null));
            info.provider = new ComponentName(of.packageName, of.name);
            Hidden.set(AppWidgetProviderInfo.class, "providerInfo", info, of);
            info.label = String.valueOf(of.loadLabel(packages));
            info.icon = found.getIconResource();
            info.descriptionRes = a.getResourceId(0, 0);
            info.minWidth = dimension(a, 1, 0);
            info.minHeight = dimension(a, 2, 0);
            info.updatePeriodMillis = a.getInt(3, 0);
            info.initialLayout = a.getResourceId(4, 0);
            String configure = a.getString(5);
            if (configure != null) info.configure = new ComponentName(of.packageName, configure.startsWith(".") ? of.packageName + configure : configure);
            info.previewImage = a.getResourceId(6, 0);
            info.autoAdvanceViewId = a.getResourceId(7, View.NO_ID);
            info.resizeMode = a.getInt(8, 0);
            info.minResizeWidth = dimension(a, 9, info.minWidth);
            info.minResizeHeight = dimension(a, 10, info.minHeight);
            info.initialKeyguardLayout = a.getResourceId(11, 0);
            info.widgetCategory = a.getInt(12, AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN);
            info.widgetFeatures = a.getInt(13, 0);
            info.previewLayout = a.getResourceId(14, 0);
            info.maxResizeWidth = dimension(a, 15, 0);
            info.maxResizeHeight = dimension(a, 16, 0);
            info.targetCellWidth = a.getInt(17, 0);
            info.targetCellHeight = a.getInt(18, 0);
            a.recycle();
            return info;
        }
    }

    // The service, in the home screen's process

    private static final Map<Integer, Widget> all = new TreeMap<>();
    private static final Map<Integer, Object> hosts = new ConcurrentHashMap<>();     // IAppWidgetHost for each host's ID
    private static final Map<String, RemoteViews> previews = new ConcurrentHashMap<>();
    private static final Map<String, ExecutorService> post = new ConcurrentHashMap<>();
    private static int next = 1;

    /** What another app asks. */
    static Object answer(String app, Parcel data) {
        ready();
        String what = data.readString();
        Object[] args = data.readArray(Widgets.class.getClassLoader());
        for (int n = data.readInt(); n > 0; n--) {
            IBinder sender = data.readStrongBinder();
            byte[] again = data.createByteArray();
            if (sender instanceof Remote) ((Remote) sender).again = again;
        }
        Object answer = service(app, what, args);
        return answer == Bars.DONE ? null : answer;
    }

    private static boolean home(String app) { return app.equals(HomeScreen.APP); }

    /** The widget with this ID, if the app may touch it: the home screen may, and the app that provides it. */
    private static Widget of(String app, int id) {
        Widget it = all.get(id);
        return it != null && (home(app) || it.provider != null && it.provider.getPackageName().equals(app)) ? it : null;
    }

    private static Object service(String app, String what, Object[] args) {
        if (!home(app)) switch (what) {
            case "allocateAppWidgetId": case "bindAppWidgetId": case "deleteAppWidgetId": case "deleteHost": case "deleteAllHosts": case "startListening": case "stopListening":
                throw new SecurityException(app + " is not the home screen");
        }
        switch (what) {
            case "startListening": return listen(args[0], (Integer) args[2], (int[]) args[3]);
            case "stopListening": hosts.remove((Integer) args[1]); return Bars.DONE;
            case "allocateAppWidgetId":
                synchronized (all) {
                    Widget it = new Widget();
                    it.id = next++;
                    it.host = (Integer) args[1];
                    all.put(it.id, it);
                    save();
                    return it.id;
                }
            case "bindAppWidgetId": return bind((Integer) args[1], (ComponentName) args[3], (Bundle) args[4]);
            case "deleteAppWidgetId": delete((Integer) args[1]); return Bars.DONE;
            case "deleteHost": for (int id : ids(null)) if (all.get(id).host == (Integer) args[1]) delete(id); return Bars.DONE;
            case "deleteAllHosts": for (int id : ids(null)) delete(id); return Bars.DONE;
            case "getAppWidgetIdsForHost":
                synchronized (all) { return all.values().stream().filter(it -> it.host == (Integer) args[1]).mapToInt(it -> it.id).toArray(); }
            case "getAppWidgetIds": {
                ComponentName provider = (ComponentName) args[0];
                return home(app) || provider.getPackageName().equals(app) ? ids(provider) : new int[0];
            }
            case "getAppWidgetInfo": {
                Widget it = widget(app, (Integer) args[1]);
                AppWidgetProviderInfo info = it == null || it.provider == null ? null : info(it.provider);
                return info == null ? Bars.DONE : info;
            }
            case "getAppWidgetOptions":
                synchronized (all) {
                    Widget it = of(app, (Integer) args[1]);
                    return it == null ? Bundle.EMPTY : new Bundle(it.options);
                }
            case "getAppWidgetViews":
                synchronized (all) {
                    Widget it = of(app, (Integer) args[1]);
                    return it == null || it.views == null ? Bars.DONE : new RemoteViews(it.views);
                }
            case "getInstalledProvidersForProfile": {
                List<AppWidgetProviderInfo> found = providers((String) args[2]);
                found.removeIf(each -> (each.widgetCategory & (Integer) args[0]) == 0);
                return Shortcuts.slice(found);
            }
            case "updateAppWidgetIds": show(app, (int[]) args[1], (RemoteViews) args[2], false); return Bars.DONE;
            case "partiallyUpdateAppWidgetIds": show(app, (int[]) args[1], (RemoteViews) args[2], true); return Bars.DONE;
            case "updateAppWidgetProvider": show(app, ids((ComponentName) args[0]), (RemoteViews) args[1], false); return Bars.DONE;
            case "notifyAppWidgetViewDataChanged":
                for (int id : (int[]) args[1]) {
                    Widget it = widget(app, id);
                    if (it != null) tell(it, "viewDataChanged", id, args[2]);
                }
                return Bars.DONE;
            case "updateAppWidgetOptions": {
                Widget it = widget(app, (Integer) args[1]);
                if (it == null || it.provider == null) return Bars.DONE;
                Bundle now;
                synchronized (all) {
                    it.options.putAll((Bundle) args[2]);
                    now = new Bundle(it.options);
                    save();
                }
                send(it.provider, new Intent(AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, it.id)
                        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_OPTIONS, now));
                return Bars.DONE;
            }
            case "setWidgetPreview": previews.put(((ComponentName) args[0]).flattenToString() + (Integer) args[1], (RemoteViews) args[2]); return true;
            case "removeWidgetPreview": previews.remove(((ComponentName) args[0]).flattenToString() + (Integer) args[1]); return Bars.DONE;
            case "getWidgetPreview": {
                RemoteViews found = previews.get(((ComponentName) args[1]).flattenToString() + (Integer) args[3]);
                return found == null ? Bars.DONE : found;
            }
            case "hasBindAppWidgetPermission": return home(app);
            case "isBoundWidgetPackage": return Arrays.stream(ids(null)).anyMatch(id -> widget((String) args[0], id) != null);
            case "isFirstConfigActivityPending": case "isRequestPinAppWidgetSupported": case "requestPinAppWidget": case "bindRemoteViewsService": return false;
            case "getMaxBitmapMemory": return null;
            default: return Bars.DONE;
        }
    }

    private static Widget widget(String app, int id) { synchronized (all) { return of(app, id); } }

    private static int[] ids(ComponentName provider) {
        synchronized (all) { return all.values().stream().filter(it -> provider == null || provider.equals(it.provider)).mapToInt(it -> it.id).toArray(); }
    }

    private static Object listen(Object host, int hostId, int[] known) {
        hosts.put(hostId, host);
        List<Object> news = new ArrayList<>();
        Class<?> type = Hidden.type("android.appwidget.PendingHostUpdate");
        synchronized (all) {
            for (int id : known) {
                Widget it = all.get(id);
                news.add(it == null ? Hidden.call(type, "appWidgetRemoved", null, new Class<?>[] {int.class}, id)
                        : Hidden.call(type, "updateAppWidget", null, new Class<?>[] {int.class, RemoteViews.class}, id, it.views == null ? null : new RemoteViews(it.views)));
            }
        }
        return Shortcuts.slice(news);
    }

    private static boolean bind(int id, ComponentName provider, Bundle options) {
        AppWidgetProviderInfo info = info(provider);
        Widget it = widget(HomeScreen.APP, id);
        if (info == null || it == null || it.provider != null) return false;
        synchronized (all) {
            it.provider = provider;
            if (options != null) it.options = new Bundle(options);
            save();
        }
        if (ids(provider).length == 1) send(provider, new Intent(AppWidgetManager.ACTION_APPWIDGET_ENABLED));
        update(provider, id);
        schedule(provider, info.updatePeriodMillis);
        return true;
    }

    private static void delete(int id) {
        Widget it;
        synchronized (all) {
            it = all.remove(id);
            if (it == null) return;
            save();
        }
        if (it.provider == null) return;
        send(it.provider, new Intent(AppWidgetManager.ACTION_APPWIDGET_DELETED).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id));
        if (ids(it.provider).length == 0) send(it.provider, new Intent(AppWidgetManager.ACTION_APPWIDGET_DISABLED));
    }

    private static void show(String app, int[] ids, RemoteViews views, boolean partly) {
        for (int id : ids == null ? new int[0] : ids) {
            Widget it;
            synchronized (all) {
                it = of(app, id);
                if (it == null) continue;
                if (!partly || it.views == null) it.views = views;
                else {
                    it.views = new RemoteViews(it.views);
                    Hidden.run(it.views, "mergeRemoteViews", views);
                }
            }
            tell(it, "updateAppWidget", id, views == null ? null : new RemoteViews(views));
        }
    }

    private static void tell(Widget it, String what, Object... args) {
        Object host = hosts.get(it.host);
        if (host != null) Hidden.run(host, what, args);
    }

    // Broadcasts to providers

    private static void update(ComponentName provider, int... ids) {
        send(provider, new Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids));
    }

    /** In order for each app, which starts if it is closed. */
    private static void send(ComponentName provider, Intent intent) {
        intent.setComponent(provider);
        post.computeIfAbsent(provider.getPackageName(), app -> Executors.newSingleThreadExecutor(work -> daemon(work))).execute(() -> {
            for (int tries = 20; ; tries--) {
                Apps.App app = Apps.get(provider.getPackageName());
                try {
                    if (app == null) throw new RemoteException("not installed");
                    Phone.ask(app, HomeScreen.NEWS, data -> intent.writeToParcel(data, 0), reply -> null);
                    return;
                } catch (RemoteException | RuntimeException e) {
                    if (tries == 0 || !waiting) {
                        Bridge.log("a widget did not hear " + intent.getAction(), e);
                        return;
                    }
                }
                try {
                    Thread.sleep(1000);     // the phone is only starting
                } catch (InterruptedException e) {
                    return;
                }
            }
        });
    }
    private static volatile boolean waiting = true;

    private static Thread daemon(Runnable work) {
        Thread thread = new Thread(work, "apkbox-widgets");
        thread.setDaemon(true);
        return thread;
    }

    private static final java.util.concurrent.ScheduledExecutorService clock = Executors.newSingleThreadScheduledExecutor(Widgets::daemon);
    private static final Map<ComponentName, Long> scheduled = new ConcurrentHashMap<>();

    private static void schedule(ComponentName provider, int period) {
        if (period <= 0 || scheduled.putIfAbsent(provider, 0L) != null) return;
        long time = TEST != null ? Long.parseLong(TEST) : Math.max(30 * 60_000, period);
        clock.scheduleWithFixedDelay(() -> {
            int[] ids = ids(provider);
            if (ids.length > 0) update(provider, ids);
        }, time, time, TimeUnit.MILLISECONDS);
    }

    /** Android makes every process drop what it has loaded of an app that was replaced: its old file is gone. */
    private static void forget(String app) {
        synchronized (Hidden.get(Hidden.thread, "mResourcesManager", Hidden.process())) {
            for (String each : new String[] {"mPackages", "mResourcePackages"}) ((Map<?, ?>) Hidden.get(Hidden.thread, each, Hidden.process())).remove(app);
        }
    }

    /** An app came, changed or went. */
    static void news(String what, String app) {
        if (!HomeScreen.here() || what.equals("removing") || what.equals("myself")) return;
        ready();
        clock.execute(() -> {
            forget(app);
            for (int id : ids(null)) {
                Widget it = widget(app, id);
                if (it == null) continue;
                AppWidgetProviderInfo info = what.equals("removed") ? null : info(it.provider);
                if (info == null) {     // gone with its app, or with an update of it
                    synchronized (all) {
                        all.remove(id);
                        save();
                    }
                    tell(it, "appWidgetRemoved", id);
                } else {
                    synchronized (all) { it.views = null; }
                    tell(it, "providerChanged", id, info);
                    update(it.provider, id);
                    schedule(it.provider, info.updatePeriodMillis);
                }
            }
            for (Object host : hosts.values()) Hidden.run(host, "providersChanged");
        });
    }

    // The file

    private static File file() { return new File(Bridge.bus.file("").getAbsoluteFile().getParentFile(), "widgets.json"); }

    private static void open() {
        if (!file().exists()) { waiting = false; return; }
        try {
            JSONObject from = new JSONObject(new String(Files.readAllBytes(file().toPath()), StandardCharsets.UTF_8));
            next = from.getInt("next");
            JSONArray list = from.getJSONArray("widgets");
            for (int i = 0; i < list.length(); i++) {
                JSONObject one = list.getJSONObject(i);
                Widget it = new Widget();
                it.id = one.getInt("id");
                it.host = one.getInt("host");
                it.provider = one.has("provider") ? ComponentName.unflattenFromString(one.getString("provider")) : null;
                if (one.has("options")) it.options = bundle(one.getString("options"));
                all.put(it.id, it);
            }
        } catch (IOException | JSONException | RuntimeException e) {
            Bridge.log("widgets.json is damaged", e);
        }
        clock.schedule(() -> { waiting = false; }, 30, TimeUnit.SECONDS);
        clock.execute(() -> {   // Android asks for all of them when it starts
            all.values().stream().map(it -> it.provider).filter(java.util.Objects::nonNull).distinct().forEach(provider -> {
                send(provider, new Intent(AppWidgetManager.ACTION_APPWIDGET_ENABLED));
                update(provider, ids(provider));
                AppWidgetProviderInfo info = info(provider);
                if (info != null) schedule(provider, info.updatePeriodMillis);
            });
        });
    }

    private static void save() {
        try {
            JSONArray list = new JSONArray();
            for (Widget it : all.values()) {
                list.put(new JSONObject().put("id", it.id).put("host", it.host).putOpt("provider", it.provider == null ? null : it.provider.flattenToString()).putOpt("options", text(it.options)));
            }
            Notes.replace(file(), new JSONObject().put("next", next).put("widgets", list).toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException | JSONException e) {
            Bridge.log("cannot keep the widgets", e);
        }
    }

    private static String text(Bundle of) {
        Parcel parcel = Parcel.obtain();
        try {
            parcel.writeBundle(of);
            return Hidden.hasBinders(parcel, 0, parcel.dataSize()) ? null : Base64.encodeToString(parcel.marshall(), Base64.NO_WRAP);
        } finally {
            parcel.recycle();
        }
    }

    private static Bundle bundle(String of) {
        byte[] bytes = Base64.decode(of, 0);
        Parcel parcel = Parcel.obtain();
        try {
            parcel.unmarshall(bytes, 0, bytes.length);
            parcel.setDataPosition(0);
            return new Bundle(parcel.readBundle(Widgets.class.getClassLoader()));
        } finally {
            parcel.recycle();
        }
    }

    // Taps

    /** The home screen sends a pending intent of a widget: not on its main thread, since the app may have to start first. */
    static int tap(Remote sender, int code, Intent fill, String type, Object finished) {
        Thread thread = daemon(() -> {
            String app = sender.link.peer;
            try {
                if (sender.isBinderAlive()) {
                    Phone.tapped(app);
                    if (Pending.sendTo(sender, code, fill, type, finished) != Pending.CANCELED) return;
                }
                if (sender.again == null) return;
                Phone.reach(Apps.get(app));
                Phone.tapped(app);
                Phone.ask(Apps.get(app), HomeScreen.AGAIN, data -> {
                    data.writeByteArray(sender.again);
                    data.writeInt(code);
                    data.writeTypedObject(fill, 0);
                    data.writeString(type);
                }, Parcel::readInt);
            } catch (RemoteException | RuntimeException e) {
                Bridge.log("a tap on a widget of " + app + " did nothing", e);
            }
        });
        thread.start();
        return 0;
    }
}
